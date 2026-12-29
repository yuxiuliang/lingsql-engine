<#
.SYNOPSIS
    前后端接口契约核对：前端调用的每个 /api/v1 路径，后端都必须有对应映射。

.DESCRIPTION
    起因：界面层的问题在接口测试里完全看不见（例如路由清单漂移导致刷新变 JSON）。
    这里换一个角度——静态比对「前端引用的接口路径」与「后端控制器映射」，
    找出前端在调、后端却没有的路径。不会发请求，无副作用。

    同时支持单引号、双引号与反引号模板字符串（自动归一 `${...}` 路径变量与尾部查询串拼接）；
    后端同时识别类级 `@RequestMapping`、无参 `@GetMapping/@PostMapping` 以及带路径参数或数组映射的注解。

.EXAMPLE
    pwsh -File scripts/demo/api-contract-check.ps1
#>
[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)

# 1) 后端：类级前缀 + 方法级路径 → 完整路径
$backend = @()
$files = Get-ChildItem (Join-Path $root 'src/main/java') -Recurse -File -Filter '*.java'
foreach ($f in $files) {
    $lines = Get-Content -LiteralPath $f.FullName
    $prefix = ''
    for ($i = 0; $i -lt $lines.Count; $i++) {
        $line = $lines[$i]
        if ($line -match '@RequestMapping\(\s*(?:(?:value|path)\s*=\s*)?"([^"]*)"') {
            $prefix = $Matches[1]
            continue
        }
        if ($line -match '@(Get|Post|Put|Delete|Patch)Mapping\b(.*)') {
            $tail = $Matches[2].Trim()
            # 无参映射（如 @GetMapping / @PostMapping），直接映射到类前缀
            if ($tail -eq '' -or $tail -eq '()') {
                if ($prefix -and $prefix.StartsWith('/api/')) {
                    $full = ($prefix -replace '/+', '/').TrimEnd('/')
                    $backend += $full
                }
                continue
            }
            # 收集跨行注解文本
            $annText = $tail
            $depth = ($annText.ToCharArray() | Where-Object { $_ -eq '(' }).Count - ($annText.ToCharArray() | Where-Object { $_ -eq ')' }).Count
            $j = $i
            while ($depth -gt 0 -and $j + 1 -lt $lines.Count) {
                $j++
                $annText += ' ' + $lines[$j].Trim()
                $depth += ($lines[$j].ToCharArray() | Where-Object { $_ -eq '(' }).Count - ($lines[$j].ToCharArray() | Where-Object { $_ -eq ')' }).Count
            }
            $subs = @()
            if ($annText -match '^\(\s*(?:(?:value|path)\s*=\s*)?\{([^}]*)\}') {
                $subs = @([regex]::Matches($Matches[1], '"([^"]*)"') | ForEach-Object { $_.Groups[1].Value })
            } elseif ($annText -match '^\(\s*(?:(?:value|path)\s*=\s*)?"([^"]*)"') {
                $subs = @($Matches[1])
            } else {
                $subs = @('')
            }
            foreach ($sub in $subs) {
                $full = ("$prefix/$sub" -replace '/+', '/').TrimEnd('/')
                if (-not $full.StartsWith('/')) { $full = "/$full" }
                if ($full.StartsWith('/api/')) {
                    $backend += $full
                }
            }
        }
    }
}
$backend = @($backend | Sort-Object -Unique)

function ConvertTo-Regex {
    param([string]$Path)
    $escaped = [regex]::Escape($Path)
    # .NET [regex]::Escape 仅转义 '{' 为 '\{'，不转义 '}'，因此右花括号不能带反斜杠
    $escaped = $escaped -replace '\\\{[^}]*\}', '[^/]+'
    return "^$escaped/?$"
}

function Normalize-FrontendApiPath {
    param([string]$RawPath)
    $p = ($RawPath -split '\?')[0]
    # 清理模板字符串尾部查询串拼接（如 ${suffix ? `...` : ''} 或 ${query}）
    $p = $p -replace '\$\{[^}]*(?:suffix|query|queryString|qs)[^}]*\}.*$', ''
    # 清理因嵌套反引号截断导致的未闭合 ${...
    $p = $p -replace '\$\{[^}]*$', ''
    # 将路径中的模板变量（如 ${id} / ${encodeURIComponent(tenantId)}）统一归一为 {param}
    $p = $p -replace '\$\{[^}]+\}', '{param}'
    $p = ($p -replace '/+', '/').TrimEnd('/')
    return $p
}

$backendRegexes = @($backend | ForEach-Object { ConvertTo-Regex $_ })

# 2) 前端：提取单引号、双引号与反引号模板字符串中的 /api/v1/... 引用
$rawFrontend = @()
$feFiles = Get-ChildItem (Join-Path $root 'web_src/src') -Recurse -File -Include '*.ts', '*.vue'
foreach ($fe in $feFiles) {
    $content = Get-Content -LiteralPath $fe.FullName -Raw
    if (-not $content) { continue }
    foreach ($pattern in @("'(/api/v1/[^']*)'", '"(/api/v1/[^"]*)"', '`(/api/v1/[^`]*)`')) {
        foreach ($m in [regex]::Matches($content, $pattern)) {
            $normalized = Normalize-FrontendApiPath $m.Groups[1].Value
            if ($normalized -and $normalized -ne '/api/v1') {
                $rawFrontend += $normalized
            }
        }
    }
}
$frontend = @($rawFrontend | Sort-Object -Unique)

Write-Host ''
Write-Host "后端映射 $($backend.Count) 条 / 前端引用 $($frontend.Count) 条" -ForegroundColor Cyan

$missing = @()
foreach ($p in $frontend) {
    $hit = $backendRegexes | Where-Object { $p -match $_ }
    if (-not $hit -and $p -notmatch '\{param\}') {
        $hit = $backend | Where-Object { $_.StartsWith($p + '/') -or $_.StartsWith("$p{") }
    }
    if (-not $hit) { $missing += $p }
}

Write-Host ''
if ($missing.Count -eq 0) {
    Write-Host "全部命中：前端引用的接口后端都有对应映射。" -ForegroundColor Green
    exit 0
}
Write-Host "后端没有对应映射的前端路径（$($missing.Count) 条）：" -ForegroundColor Red
$missing | ForEach-Object { Write-Host "  $_" -ForegroundColor Red }
Write-Host ''
Write-Host '注意：动态拼接的路径可能被误判，请人工确认后再改。' -ForegroundColor Yellow
exit 1
