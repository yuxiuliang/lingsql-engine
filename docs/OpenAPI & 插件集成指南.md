# LingSQL Engine OpenAPI & 插件集成指南

> **当前状态说明（2026-10-31）**：本文同步当前已落地的 HTTP API 契约；第 7–9 章仍保留部分目标 SDK、第三方打包插件和通用 Webhook 事件总线设计供架构评审，不代表对应 SDK、插件安装器或事件总线已经发布。当前正式实现边界以 `README.md` 和 [Agent 插件底座架构](Agent插件底座架构.md) 为准。项目只维护 Java 后端和 TypeScript/Vue 管理端，不提供 Python SDK。

> **版本**: v1.1
> **更新日期**: 2026-10-31
> **文档状态**: 正式发布
> **适用对象**: 前端开发者、第三方集成商、插件开发者、API 用户

---

## 目录

1. [API 概述](#1-api-概述)
2. [认证与授权](#2-认证与授权)
3. [核心 API 接口](#3-核心-api-接口)
4. [管理 API 接口](#4-管理-api-接口)
5. [错误码字典](#5-错误码字典)
6. [请求与响应规范](#6-请求与响应规范)
7. [SDK 开发指南](#7-sdk-开发指南)
8. [插件开发规范](#8-插件开发规范)
9. [Webhook 集成](#9-webhook-集成)
10. [最佳实践](#10-最佳实践)
11. [FAQ](#11-faq)

---

## 1. API 概述

### 1.1 API 架构

```mermaid
graph TB
    subgraph Client["客户端"]
        Web["Web 应用"]
        Mobile["移动端"]
        SDK["SDK/插件"]
        Third["第三方系统"]
    end

    subgraph Gateway["API 网关层"]
        LB["负载均衡<br/>Nginx"]
        Auth["认证中间件<br/>JWT Filter"]
        RateLimit["限流器<br/>RateLimiter"]
    end

    subgraph API["API 服务层"]
        CoreAPI["核心 API<br/>/api/v1/chat"]
        AdminAPI["管理 API<br/>/api/v1/admin"]
        AuthAPI["认证 API<br/>/api/v1/auth"]
    end

    subgraph Service["业务服务层"]
        ChatSvc["对话服务"]
        BillingSvc["计费服务"]
        TenantSvc["租户服务"]
        RbacSvc["权限服务"]
    end

    Client --> Gateway --> API --> Service

    style CoreAPI fill:#4ECDC4
    style AdminAPI fill:#FFE66D
    style AuthAPI fill:#95E1D3
```

### 1.2 API 基本信息

| 项目 | 说明 |
|------|------|
| **Base URL** | `https://api.lingsql.com` |
| **API 版本** | `v1` |
| **协议** | HTTPS (TLS 1.2+) |
| **数据格式** | JSON (UTF-8) |
| **认证方式** | Bearer Token (JWT) |
| **时区** | UTC / Asia/Shanghai |

### 1.3 API 模块概览

| 模块 | 路径前缀 | 说明 | 权限要求 |
|------|----------|------|----------|
| **认证** | `/api/v1/auth` | 登录、登出、刷新 Token | 公开 / 已认证 |
| **对话与记忆** | `/api/v1/chat` | 核心问答、历史记录、长期记忆与候选确认 | 已认证 + API 权限 |
| **元数据** | `/api/v1/admin/metadata` | Schema 管理、AI 建议 | 管理员 |
| **租户管理** | `/api/v1/admin/tenants` | 租户 READY 开户、生命周期治理、通知通道与插件授权 | 系统管理员 |
| **模型与路由** | `/api/v1/admin/model`、`/api/v1/admin/tenant-model-routes` | 模型探测/启停/健康、租户模型显式授权路由 | 系统管理员 |
| **试点就绪** | `/api/v1/admin/tenant-readiness` | 租户首问五项只读门禁检查 | 系统管理员 |
| **人工审批** | `/api/v1/admin/agent-approvals` | 审批节点查询、裁决与受控续跑 | 系统管理员 |
| **知识库管理** | `/api/v1/admin/knowledge-documents` | 租户知识文档 CRUD、发布、归档与索引同步 | 管理员 |
| **记忆治理** | `/api/v1/admin/agent-memories` | 租户程序记忆与用户永久记忆治理、候选审核、导出与清除 | 管理员 |
| **插件治理** | `/api/v1/admin/plugins` | 插件目录查询与租户授权管理 | 系统管理员 |
| **数字员工** | `/api/v1/admin/digital-employees` | 定时问数订阅、执行日志与投递诊断 | 管理员 |
| **组织与菜单** | `/api/v1/admin/org`、`/api/v1/admin/menus` | 组织架构关系治理、菜单规则与发布单 | 管理员 |
| **用户管理** | `/api/v1/admin/users` | 用户 CRUD、重置密码与数据范围发布 | 管理员 |
| **角色管理** | `/api/v1/admin/roles` | 角色 CRUD 与数据范围发布 | 管理员 |
| **权限管理** | `/api/v1/admin/permissions` | 权限目录与租户权限池配置 | 系统管理员 |
| **套餐管理** | `/api/v1/admin/plans` | 商业套餐 CRUD | 系统管理员 |
| **计费管理** | `/api/v1/admin/billing` | 策略、定价覆盖、对账日志、供应商账单、UNKNOWN 裁决与验收回执 | 系统管理员 |
| **审计日志** | `/api/v1/admin/audit` | 操作日志、SQL 日志、Token 看板与 Excel 导出 | 管理员 |
| **运行配置** | `/api/v1/admin/config`、`/api/v1/config` | 数据源/模型/语义/Join 规则与聊天运行时配置 | 管理员 / 已认证 |
| **收益仪表盘** | `/api/v1/admin/dashboard` | 活跃度、准确率趋势与模型成本分析 | 系统管理员 |

### 1.4 控制器清单

系统共包含 **28 个 Web 控制器类**（26 个 `@RestController` + `AdminSpaController` SPA 路由入口 + 抽象 `BaseController`），覆盖认证、问数、记忆、审批、知识库、数字员工、管理后台与运营治理：

```java
// 控制器清单（源自 com.lingsql.web 包）
├── AuthController                  // 认证、强制改密与菜单树
├── ChatController                  // 核心问答与会话历史
├── AgentMemoryController           // 用户长期记忆、候选提炼/确认与导出
├── AgentMemoryAdminController      // 管理端长期记忆治理、审核与清除
├── AgentApprovalAdminController    // 人工审批查询、裁决与受控续跑
├── AgentPluginAdminController      // 插件目录与租户插件授权治理
├── KnowledgeDocumentAdminController // 租户知识库文档管理、发布与归档
├── DigitalEmployeeAdminController  // 数字员工订阅、执行与投递诊断
├── MetadataController              // 元数据字典与 AI 语义建议
├── TenantAdminController           // 租户 READY 开户、生命周期与通知通道
├── TenantReadinessAdminController  // 租户首问五项就绪门禁
├── TenantModelRouteAdminController // 租户模型授权路由
├── UserAdminController             // 用户管理与数据范围发布
├── RoleAdminController             // 角色管理与数据范围发布
├── PermissionAdminController       // 权限目录与租户权限池
├── MenuAdminController             // 菜单治理与发布
├── OrganizationAdminController     // 组织架构与关系执行治理
├── BillingAdminController          // 计费策略、覆盖、对账、供应商账单、UNKNOWN 裁决与验收回执
├── PlanAdminController             // 套餐管理
├── AuditLogController              // 审计日志、SQL 日志、Token 看板与 Excel 导出
├── RuntimeAdminController          // 发布候选运行指纹
├── AdminController                 // 模型探测/启停/健康、Schema 同步与语义缓存刷新
├── AdminConfigController           // 数据源/模型/语义字典/Join 规则配置
├── RuntimeConfigController         // 聊天运行时配置
├── ExperiencePolicyController      // 体验账号策略
├── ProfitDashboardController       // 收益与成本仪表盘
├── AdminSpaController              // 管理端 SPA 路由转发入口
└── BaseController                  // 基础控制器（安全租户解析）
```

---

## 2. 认证与授权

### 2.1 认证流程

```mermaid
sequenceDiagram
    participant Client as 客户端
    participant API as API 网关
    participant Auth as 认证服务
    participant Token as Token 服务
    participant Redis as Redis 缓存

    Client->>API: POST /api/v1/auth/login
    API->>Auth: 验证用户名密码
    alt 密码状态为 ACTIVE
        Auth->>Token: 生成完整 Access Token + Refresh Token
        Token-->>Auth: 返回 Token 对
        Auth-->>API: authFlow=AUTHENTICATED
    else 密码状态为 CHANGE_REQUIRED
        Auth->>Token: 生成 10 分钟 PASSWORD_CHANGE_ONLY Token
        Token-->>Auth: 返回无 Refresh Token 的受限 Token
        Auth-->>API: authFlow=PASSWORD_CHANGE_REQUIRED
        API-->>Client: 仅允许 PUT /api/v1/auth/password 或退出
    end
    Token->>Redis: 存储 Token 元数据
    API-->>Client: LoginResponse

    Note over Client,Redis: 后续请求

    Client->>API: GET /api/v1/chat/history<br/>Authorization: Bearer {accessToken}
    API->>Token: 验证 Token
    Token->>Redis: 检查 Token 状态
    Redis-->>Token: Token 有效
    Token-->>API: 用户会话信息
    API-->>Client: 业务响应
```

### 2.2 登录接口

**请求**：

```http
POST /api/v1/auth/login
Content-Type: application/json

{
  "username": "admin",
  "password": "password123",
  "tenantId": "tenant_001"
}
```

**响应**：

```json
{
  "code": 200,
  "message": "success",
  "data": {
    "token": "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9...",
    "authFlow": "AUTHENTICATED",
    "expiresIn": 7200,
    "refreshExpiresIn": 604800
  }
}
```

后台新建用户、新开户租户管理员或被管理员重置密码的账号会返回 `authFlow=PASSWORD_CHANGE_REQUIRED`。此时 `roles` 为空、`permissions` 仅包含 `AUTH:PASSWORD:CHANGE`、`refreshToken` 为空且 `refreshExpiresIn=0`；服务端拒绝该 Token 访问除改密和退出之外的业务 API。部署时通过环境变量初始化的超级管理员使用运维最终密码，显式处于 `ACTIVE`，不进入该客户一次性密码流程。

### 2.3 首次登录强制改密

```http
PUT /api/v1/auth/password
Authorization: Bearer {passwordChangeOnlyToken}
Content-Type: application/json

{
  "currentPassword": "一次性初始密码",
  "newPassword": "新的强密码"
}
```

服务端重新校验当前密码，要求新密码为 8–32 位且同时包含字母和数字，并禁止与当前密码相同。成功后旧 Access/Refresh Token 全部失效，响应返回 `authFlow=AUTHENTICATED` 的完整登录会话；客户端随后才能读取菜单或调用业务 API。密码字段不得写入日志、审计详情或插件事件。

### 2.4 Token 刷新

**请求**：

```http
POST /api/v1/auth/refresh
X-Refresh-Token: {refreshToken}
```

**响应**：

```json
{
  "code": 200,
  "message": "success",
  "data": {
    "token": "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9...",
    "authFlow": "AUTHENTICATED",
    "expiresIn": 7200,
    "refreshExpiresIn": 604800
  }
}
```

Refresh Token 绑定签发时的 `credentialVersion`，且只允许密码状态为 `ACTIVE` 的账号刷新。密码被重置、完成首次改密或凭据版本不一致时，刷新失败并撤销该账号的 Refresh Token。升级前签发且不含 `credentialVersion` 的旧 Refresh Token 一律拒绝，不得按版本 `1` 猜测兼容。

### 2.5 获取当前用户信息

**请求**：

```http
GET /api/v1/auth/me
Authorization: Bearer {accessToken}
```

**响应**：

```json
{
  "code": 200,
  "message": "success",
  "data": {
    "userId": 12345,
    "tenantId": "tenant_001",
    "username": "admin",
    "nickname": "管理员",
    "experience": false,
    "roles": ["ADMIN", "USER"],
    "permissions": ["API:CHAT:ASK", "API:CHAT:HISTORY:READ"],
    "dataScope": "ALL"
  }
}
```

### 2.6 退出登录

**请求**：

```http
POST /api/v1/auth/logout
Authorization: Bearer {accessToken}
X-Refresh-Token: {refreshToken}
```

**响应**：

```json
{
  "code": 200,
  "message": "success",
  "data": "已退出登录"
}
```

### 2.7 请求头规范

| Header | 必填 | 说明 |
|--------|------|------|
| `Authorization` | 是* | Bearer Token，格式：`Bearer {accessToken}` |
| `X-Tenant-Id` | 否 | 租户标识（多租户场景需要） |
| `X-Refresh-Token` | 否 | 刷新 Token（仅 refresh/logout 需要） |
| `Content-Type` | 是 | 请求内容类型：`application/json` |
| `Accept` | 否 | 响应内容类型：`application/json` |
| `X-Request-Id` | 否 | 请求追踪 ID（用于日志关联） |

> *注：公开接口（如 `/login`）不需要 Authorization

### 2.8 权限标识

系统采用 **RBAC 权限模型**，权限标识格式为 `模块:资源:操作`：

```java
// 权限标识示例（源自 @PreAuthorize 注解）
"API:CHAT:ASK"           // 问答权限
"API:CHAT:HISTORY:READ"  // 历史记录读取
"API:CHAT:HISTORY:WRITE" // 历史记录写入
"ADMIN:TENANT:READ"      // 租户读取
"ADMIN:TENANT:WRITE"     // 租户写入
"ADMIN:TENANT:DELETE"    // 租户删除
"ADMIN:BILLING:READ"     // 计费配置读取
"ADMIN:BILLING:WRITE"    // 计费配置写入
"ADMIN:METADATA:READ"    // 元数据读取
"ADMIN:METADATA:WRITE"   // 元数据写入
"ADMIN:METADATA:AI"      // AI 语义解析
```

---

## 3. 核心 API 接口

### 3.1 问答接口

#### 3.1.1 发起问答

**接口说明**：核心 Text-to-SQL 问答接口

**请求**（源自 `ChatRequest.java`）：

```http
POST /api/v1/chat/ask
Authorization: Bearer {accessToken}
X-Tenant-Id: tenant_001
Content-Type: application/json

{
  "question": "查询本月销售额超过10万的产品",
  "conversationId": "conv_abc123",
  "approvalRequired": false
}
```

- `question`：必填，非空字符串，受 `lingsql.chat.max-question-length` 限制（默认 2000 字符）。
- `conversationId`：可选，多轮会话标识（最长 64 字符）；为空时由服务端生成。
- `approvalRequired`：可选布尔值；为 `true` 时只创建人工审批节点并返回 `runStatus="AWAITING_APPROVAL"`，审批通过前不调用模型、不执行 SQL。

**响应**（源自 `ChatResult.java` 与 `ChatTraceStep.java`）：

```json
{
  "code": 200,
  "message": "success",
  "requestId": "req_xyz789",
  "data": {
    "answer": "本月销售额超过 10 万元的产品共有 2 个，分别是产品A（150,000）和产品B（120,000）。",
    "data": [
      {"product_name": "产品A", "total_sales": 150000},
      {"product_name": "产品B", "total_sales": 120000}
    ],
    "sql": "SELECT product_name, SUM(amount) AS total_sales FROM orders WHERE tenant_id = 'tenant_001' GROUP BY product_name HAVING total_sales > 100000 LIMIT 100",
    "historyId": 1001,
    "conversationId": "conv_abc123",
    "executionId": "exec_01JXYZ",
    "runStatus": "COMPLETED",
    "failureCode": null,
    "chartOption": {
      "title": {"text": "查询本月销售额超过10万的产品"},
      "xAxis": {"type": "category", "data": ["产品A", "产品B"]},
      "yAxis": {"type": "value"},
      "series": [{"name": "total_sales", "type": "bar", "data": [150000, 120000]}]
    },
    "trace": [
      {
        "type": "ACTION",
        "title": "生成候选 SQL",
        "content": "SQL 架构师已完成首轮 SQL 生成",
        "status": "SUCCESS",
        "attempt": 1,
        "role": "SQL_ARCHITECT",
        "durationMs": 420
      },
      {
        "type": "FINAL",
        "title": "生成业务答复",
        "content": "业务分析师已完成结果汇总",
        "status": "SUCCESS",
        "attempt": 1,
        "role": "BUSINESS_ANALYST",
        "durationMs": 310
      }
    ]
  }
}
```

> `chartOption` 仅在租户于插件治理页显式授权 `chart_mapper` 且结果满足绘图条件时返回，否则为 `null`；`trace` 仅包含公开角色、轮次、阶段与耗时，不暴露原始模型 CoT、完整 Prompt 或底层数据库异常。

#### 3.1.2 查询历史记录列表

**请求**：

```http
GET /api/v1/chat/history?page=1&size=10&keyword=销售
Authorization: Bearer {accessToken}
```

**参数**：

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `page` | int | 否 | 页码，默认 1 |
| `size` | int | 否 | 每页条数，默认 10 |
| `keyword` | string | 否 | 关键词搜索 |

**响应**（统一分页结构 `PageResult<ChatHistoryView>`）：

```json
{
  "code": 200,
  "message": "success",
  "data": {
    "list": [
      {
        "id": 1001,
        "conversationId": "conv_abc123",
        "question": "查询本月销售额",
        "answer": "本月总销售额为...",
        "sql": "SELECT SUM(amount) FROM orders LIMIT 100",
        "createTime": "2026-10-31T10:30:00"
      }
    ],
    "total": 100,
    "page": 1,
    "size": 10
  }
}
```

#### 3.1.3 查询历史记录详情

**请求**：

```http
GET /api/v1/chat/history/{id}
Authorization: Bearer {accessToken}
```

**响应**（`ChatHistoryDetailView`）：

```json
{
  "code": 200,
  "message": "success",
  "data": {
    "id": 1001,
    "conversationId": "conv_abc123",
    "question": "查询本月销售额",
    "answer": "本月总销售额为...",
    "sql": "SELECT SUM(amount) FROM orders LIMIT 100",
    "data": [{"total_sales": 270000}],
    "trace": [],
    "createTime": "2026-10-31T10:30:00",
    "messages": [
      {"role": "user", "content": "查询本月销售额", "createTime": "2026-10-31T10:30:00"},
      {"role": "assistant", "content": "本月总销售额为...", "sql": "...", "data": [], "trace": [], "createTime": "2026-10-31T10:30:01"}
    ]
  }
}
```

#### 3.1.4 重命名历史记录

**请求**：

```http
PUT /api/v1/chat/history/{id}
Authorization: Bearer {accessToken}
Content-Type: application/json

{
  "question": "月度销售统计"
}
```

**响应**：

```json
{
  "code": 200,
  "message": "success",
  "data": {
    "id": 1001,
    "question": "月度销售统计",
    "createTime": "2026-01-29T10:30:00Z"
  }
}
```

#### 3.1.5 删除历史记录

**请求**：

```http
DELETE /api/v1/chat/history/{id}
Authorization: Bearer {accessToken}
```

**响应**：

```json
{
  "code": 200,
  "message": "success",
  "data": "历史记录已删除"
}
```

### 3.2 长期记忆

长期记忆分为租户级程序记忆（`PROCEDURAL`）与用户级永久记忆（`PERMANENT`）。写入只接受用户确认或管理端批准，写入前统一执行 Prompt 注入与敏感信息过滤；同层同文自动去重，纠正会生成新版本并使旧事实失效，撤销幂等。SQL 生成会在提示词中按租户/用户过滤后注入生效记忆，并标注层级、来源与时间。

#### 3.2.1 查询我的永久记忆

```http
GET /api/v1/chat/memories
Authorization: Bearer {accessToken}
```

**响应**：

```json
{
  "code": 200,
  "message": "success",
  "data": [
    {
      "id": 3001,
      "tier": "PERMANENT",
      "tierLabel": "永久记忆",
      "factText": "销售额口径为不含税金额",
      "sourceType": "USER_CONFIRMED",
      "sourceLabel": "用户确认",
      "status": "ACTIVE",
      "statusLabel": "生效",
      "confidence": 90,
      "version": 1,
      "expiresAt": "2027-10-18T10:30:00Z"
    }
  ]
}
```

#### 3.2.2 写入我的永久记忆

```http
POST /api/v1/chat/memories
Authorization: Bearer {accessToken}
Content-Type: application/json

{
  "factText": "销售额口径为不含税金额",
  "retentionDays": 365
}
```

`retentionDays` 可省略：用户永久记忆默认 365 天，租户程序记忆默认 730 天，允许范围 1–3650 天。重复写入同一事实返回既有记忆，不产生新版本。

#### 3.2.3 纠正我的永久记忆

```http
PUT /api/v1/chat/memories/{id}
Authorization: Bearer {accessToken}
Content-Type: application/json

{
  "factText": "销售额口径为含税金额"
}
```

旧事实转为 `SUPERSEDED`，新版本 `version` 加一并通过 `supersedesId` 指向旧记录。

#### 3.2.4 撤销我的永久记忆

```http
DELETE /api/v1/chat/memories/{id}
Authorization: Bearer {accessToken}
```

#### 3.2.5 我的记忆候选提取、审核与隐私导出

```http
GET  /api/v1/chat/memories/candidates
POST /api/v1/chat/memories/candidates/extract
POST /api/v1/chat/memories/candidates/{id}/approve
POST /api/v1/chat/memories/candidates/{id}/reject
GET  /api/v1/chat/memories/export
```

`POST /api/v1/chat/memories/candidates/extract` 支持可选入参 `{ "conversationId": "...", "sourceRef": "...", "maxCandidates": 5 }`；候选以 `CANDIDATE` 状态落库且默认不生效，需经用户确认（`approve`）或管理端批准后另建生效记录。

#### 3.2.6 管理端长期记忆治理

治理接口需要 `ADMIN:MEMORY:READ` / `ADMIN:MEMORY:WRITE` 权限，租户管理员只能操作本租户，系统管理员可跨租户；全部操作进入审计。

```http
GET    /api/v1/admin/agent-memories?tenantId={tenantId}&userId={userId}&tier=PERMANENT&status=ACTIVE
POST   /api/v1/admin/agent-memories
PUT    /api/v1/admin/agent-memories/{id}?tenantId={tenantId}
DELETE /api/v1/admin/agent-memories/{id}?tenantId={tenantId}
GET    /api/v1/admin/agent-memories/candidates?tenantId={tenantId}&userId={userId}
POST   /api/v1/admin/agent-memories/candidates/{id}/approve?tenantId={tenantId}
POST   /api/v1/admin/agent-memories/candidates/{id}/reject?tenantId={tenantId}
DELETE /api/v1/admin/agent-memories/{id}/purge?tenantId={tenantId}
GET    /api/v1/admin/agent-memories/export?tenantId={tenantId}&userId={userId}
```

写入程序记忆时 `tier` 使用 `PROCEDURAL` 且不能携带 `userId`；代用户写入永久记忆时 `tier` 使用 `PERMANENT` 并必须携带 `userId`。`/{id}/purge` 为彻底物理清除接口（不可恢复）。

---

## 4. 管理 API 接口

### 4.1 租户管理

#### 4.1.1 查询租户列表

```http
GET /api/v1/admin/tenants
Authorization: Bearer {accessToken}
```

**响应**：

```json
{
  "code": 200,
  "message": "success",
  "data": [
    {
      "id": 1,
      "tenantId": "tenant_001",
      "tenantName": "示例租户",
      "status": 1,
      "serviceLevel": "PRO",
      "tenantType": "STANDARD",
      "quotaBalance": 1000000,
      "expireTime": "2027-01-29T23:59:59Z",
      "contactName": "张三",
      "contactEmail": "zhangsan@example.com"
    }
  ]
}
```

#### 4.1.2 创建租户

```http
POST /api/v1/admin/tenants
Authorization: Bearer {accessToken}
Content-Type: application/json

{
  "tenantId": "tenant_new",
  "tenantName": "新租户",
  "adminAccount": {
    "username": "tenant_admin",
    "password": "ChangeMe2026",
    "nickname": "租户管理员"
  },
  "planName": "标准版",
  "dataSource": {
    "jdbcUrl": "jdbc:mysql://db.example.com:3306/sales",
    "username": "lingsql_readonly",
    "password": "ChangeMe2026",
    "driverClass": "com.mysql.cj.jdbc.Driver",
    "isolationMode": "PHYSICAL",
    "logicColumn": "tenant_id",
    "whiteListTables": "orders,customers",
    "whiteListColumns": "id,amount,customer_id",
    "sensitiveColumns": "phone,email"
  },
  "contactName": "李四",
  "contactEmail": "lisi@example.com"
}
```

该接口只执行 READY 开户。`adminAccount`、已启用且初始余额为正的 `planName`、MySQL 只读 `dataSource`、表白名单和字段白名单均为必填；服务端在控制库写入前验证连接与 `SHOW GRANTS`，再在同一事务内创建租户、基础权限、首个管理员、套餐余额事实和数据源配置。任一步失败都会回滚，不会留下无法登录或无法计费的空租户。密码只用于写入，响应和成功审计详情仅保存脱敏开户回执，不回显密码、JDBC 地址或数据库账号。

#### 4.1.3 更新租户

```http
PUT /api/v1/admin/tenants/{id}
Authorization: Bearer {accessToken}
Content-Type: application/json

{
  "tenantName": "更新后的名称",
  "serviceLevel": "PRO",
  "quotaBalance": 500000
}
```

#### 4.1.4 删除租户

```http
DELETE /api/v1/admin/tenants/{id}
Authorization: Bearer {accessToken}
```

### 4.2 计费管理

#### 4.2.1 查询计费策略列表

```http
GET /api/v1/admin/billing/policies
Authorization: Bearer {accessToken}
```

**响应**：

```json
{
  "code": 200,
  "message": "success",
  "data": [
    {
      "id": 1,
      "versionCode": "V2026.01.29",
      "status": 1,
      "effectiveTime": "2026-01-29T00:00:00Z",
      "modelUnitCost": "{\"GPT-4\": 10, \"QWEN-PLUS\": 2}",
      "serviceLevelLimit": "{\"FREE\": {\"dailyCallLimit\": 100}}",
      "description": "2026年1月定价策略"
    }
  ]
}
```

#### 4.2.2 创建计费策略

```http
POST /api/v1/admin/billing/policies
Authorization: Bearer {accessToken}
Content-Type: application/json

{
  "versionCode": "V2026.02.01",
  "effectiveTime": "2026-02-01T00:00:00Z",
  "modelUnitCost": {
    "GPT-4": 10,
    "GPT-4O": 8,
    "QWEN-PLUS": 2
  },
  "serviceLevelLimit": {
    "FREE": { "dailyCallLimit": 100, "dailyTokenLimit": 0 },
    "BASIC": { "dailyCallLimit": 500, "dailyTokenLimit": 0 },
    "PRO": { "dailyCallLimit": 2000, "dailyTokenLimit": 0 }
  },
  "description": "2026年2月定价策略"
}
```

#### 4.2.3 激活计费策略

```http
POST /api/v1/admin/billing/policies/{id}/activate
Authorization: Bearer {accessToken}
```

#### 4.2.4 查询租户个性化定价

```http
GET /api/v1/admin/billing/overrides/{tenantId}
Authorization: Bearer {accessToken}
```

#### 4.2.5 设置租户个性化定价

```http
PUT /api/v1/admin/billing/overrides/{tenantId}
Authorization: Bearer {accessToken}
Content-Type: application/json

{
  "priceMultiplier": 0.8,
  "remark": "年付客户8折优惠"
}
```

#### 4.2.6 裁决 UNKNOWN 物理模型调用

```http
PUT /api/v1/admin/billing/invocations/{invocationId}/resolve
Authorization: Bearer {accessToken}
Content-Type: application/json

{
  "evidenceHash": "外部证据文件的64位SHA-256摘要",
  "providerRequestId": "供应商请求ID",
  "resolutionType": "CONFIRMED_USAGE",
  "actualTokens": 128
}
```

该接口仅允许系统管理员使用。`CONFIRMED_USAGE` 必须提供不超过预留上限的非负 `actualTokens`，系统在同一 MySQL 事务中结算实际费用、退回差额并写入不可变裁决记录；`CONFIRMED_NOT_BILLED` 不得携带 `actualTokens`，系统将全额退回预留并取消调用。相同证据的重复请求幂等返回，不同证据或结论会被拒绝。接口只接受证据摘要，不接收或保存供应商账单正文。

仓库的确定性全栈工作流会运行 `scripts/ops/integration/unknown_billing_resolution_acceptance.sh`：OpenAI 协议桩对两个专用 CI 问题返回有效内容但故意省略 `usage`，从真实问数入口形成两条 `USAGE_MISSING/UNKNOWN`，再分别验证 `CONFIRMED_USAGE`、`CONFIRMED_NOT_BILLED`、相同证据幂等、不同证据冲突以及计费验收回执的 MySQL 余额守恒。该脚本只允许用于隔离的确定性集成环境；其模拟供应商请求 ID 和证据摘要不得作为真实供应商账单或人工裁决依据。

#### 4.2.7 生成 MySQL 计费验收回执

先在试点流量开始前冻结余额和账本水位：

```http
POST /api/v1/admin/billing/acceptance/sessions
Content-Type: application/json

{"tenantId":"tenant-pilot"}
```

完成试点请求后，提交从问数响应中取得的精确 `requestId` 集合：

```http
POST /api/v1/admin/billing/acceptance/sessions/{sessionId}/close
Content-Type: application/json

{"requestIds":["request-001","request-002","request-003"]}
```

 两个接口均要求系统管理员及 `ADMIN:BILLING:WRITE` 权限。关闭操作会锁定 MySQL 租户余额事实行，并拒绝以下情况：目标请求在起始水位前已有账本、区间内出现非本批请求、存在非 `APPLIED` 或缺少 `apply_time` 的账本事件、物理调用未进入 `SETTLED/CANCELLED`、逐调用事件不守恒，或 `balanceBefore - balanceAfter` 不等于完整区间净扣款。通过后返回并持久化包含起止水位、精确请求摘要、余额前后值、本批/区间净扣款、非本批事件数、调用终态统计及 `receiptHash` 的不可变回执。相同请求集合重复关闭会返回原回执，不同集合会被拒绝。

#### 4.2.8 查询请求级账本与实际模型身份

```http
GET /api/v1/admin/billing/ledger/evidence?tenantId=tenant-pilot&requestIds=request-001,request-002
Authorization: Bearer {accessToken}
```

响应在每个 `requests[]` 中返回 `identifiedInvocationCount` 和 `modelIdentities[]`。每个物理调用摘要包含 `invocationId`、阶段、路由尝试序号、实际 `modelConfigId`、供应商、模型名、调用时 `modelVersion`、选择时 `routeFingerprint`、资金状态及 `identityComplete`。批量根节点同时返回 `identifiedInvocationCount` 和去重后的 `routeFingerprints`，40 题验收可将其与候选运行指纹中的 `modelRouteFingerprint` 比对。只有身份证据数量等于物理调用数量且每条均完整，请求证据才会标记为完整。

`V20260815_09` 之前产生的历史调用不会依据当前模型配置做不可信回填，新增字段保持 `null` 且 `identityComplete=false`；升级后新调用若缺少配置 ID、模型版本或合法 SHA-256 路由指纹，会在出站前失败关闭。

#### 4.2.9 供应商账单、UNKNOWN 工作台、对账日志与商用就绪

均仅允许平台系统管理员访问（读接口要求 `ADMIN:BILLING:READ`，写接口要求 `ADMIN:BILLING:WRITE`）：

```http
POST /api/v1/admin/billing/vendor-bills/import
GET  /api/v1/admin/billing/vendor-bills?tenantId=&providerName=&matchState=&externalBillId=&page=1&size=10
GET  /api/v1/admin/billing/invocations/unknown?tenantId=&providerName=&page=1&size=10
GET  /api/v1/admin/billing/reconcile/logs?tenantId=&requestId=&status=&startTime=&endTime=&page=1&size=10
PUT  /api/v1/admin/billing/reconcile/logs/{id}/resolve
GET  /api/v1/admin/billing/readiness/snapshot?windowHours=24
```

- `vendor-bills/import` 接收 `{ "csv": "..." }`，按 `(providerName, externalBillId)` 幂等去重、自动匹配物理调用并仅向审计日志写入 CSV 摘要与计数。
- `invocations/unknown` 分页返回待裁决的 `UNKNOWN` 物理调用，供管理端结合供应商账单证据摘要后调用 `PUT /api/v1/admin/billing/invocations/{invocationId}/resolve`。

#### 4.2.10 配置租户模型授权路由

物理模型配置不是全租户默认可用资源。系统管理员必须为每个业务租户显式替换完整授权集合：

```http
PUT /api/v1/admin/tenant-model-routes/tenant-pilot
Authorization: Bearer {systemAdminToken}
Content-Type: application/json

[
  {"modelConfigId": 7, "priority": 1, "weight": 100},
  {"modelConfigId": 9, "priority": 2, "weight": 100}
]
```

仅允许授权已启用且最近真实探测状态为 `HEALTHY` 的模型；模型 ID 不得重复，优先级范围为 1–100，权重范围为 1–1000，单租户最多 16 个。接口采用完整替换语义，成功后主模型和备用模型都只能从同一次冻结的租户路由计划中选择。没有授权、授权模型被禁用或健康探测失效时，模型调用失败关闭，不会回退到系统全局模型池。

```http
GET /api/v1/admin/tenant-model-routes/tenant-pilot
Authorization: Bearer {systemAdminToken}
```

读写接口分别要求 `ADMIN:MODEL:READ`、`ADMIN:MODEL:WRITE` 以及系统管理员身份。返回视图不包含模型地址或 API Key。仍被任一租户路由引用的物理模型禁止删除。

候选运行指纹必须明确指定被验收的模型租户：

```http
GET /api/v1/admin/runtime/fingerprint?modelTenantId=tenant-pilot
Authorization: Bearer {systemAdminToken}
```

返回的 `activeModels` 和 `modelRouteFingerprint` 只描述该租户的授权路由；40 题证据中的每次物理调用指纹必须与其一致。响应同时返回非敏感的 `slot` 与 `releaseId`，发布流程必须使用切流前冻结的期望值从公网地址复核这两个字段，不能用部署机当前状态替代运行实例自报身份。

#### 4.2.11 查询租户首问就绪状态

READY 开户回执只证明登录、计费和数据源前置事实已经提交，不能作为可以开始真实问数的依据。系统管理员应在 Schema 同步和模型授权完成后查询统一门禁：

```http
GET /api/v1/admin/tenant-readiness/tenant-pilot/first-question
Authorization: Bearer {systemAdminToken}
```

该接口要求 `ADMIN:TENANT:READ` 和系统管理员身份，返回 `ready`、`status`、完整 `checks[]` 以及 `failureReasons[]`。检查项采用稳定编码：

| 检查码 | 通过条件 |
| :--- | :--- |
| `TENANT_ACTIVE` | 租户存在、未删除、已启用且生命周期允许访问核心能力 |
| `TENANT_ADMIN_LOGIN` | 至少一个启用、未锁定且绑定有效 `TENANT_ADMIN` 角色的账号；该角色授权与租户权限池必须同时包含 `MENU:CHAT`、`CONFIG:CHAT:READ`、`API:CHAT:ASK` |
| `BILLING_AVAILABLE` | 当前套餐存在且启用，租户可用余额大于 0 |
| `DATASOURCE_SCHEMA_READY` | 数据源已启用；持久同步收据存在同步时间、实际表数与白名单表数均大于 0、实际表数不少于白名单表数，且规范化白名单 SHA-256 非空 |
| `MODEL_ROUTE_READY` | 至少一个租户授权模型同时处于启用状态，且最近真实探测为 `HEALTHY` 并未超过配置的探测有效期（生产默认 24 小时） |

只有 `status=READY_TO_ASK` 且 `ready=true` 时才能开始租户管理员三问或 40 题验收。该接口只读取现有事实，不会自动启用租户、补余额、同步 Schema 或修改模型授权。

`POST /api/v1/admin/sync-schema/{tenantId}` 返回 `{tenantId, tableCount, whitelistTableCount, whitelistDigest, syncedAt}`。同步开始即使旧收据失效；白名单为空、任一表未命中、实际表数为 0、Redis 缓存失败或同步期间数据源配置变化时请求失败，且不会发布可被 readiness 接受的部分收据。

### 4.3 元数据管理

#### 4.3.1 获取 Schema 列表

```http
GET /api/v1/admin/metadata/schema?tenantId=tenant_001
Authorization: Bearer {accessToken}
```

**响应**：

```json
{
  "code": 200,
  "message": "success",
  "data": [
    {
      "tableName": "orders",
      "tableComment": "订单表",
      "columns": [
        {
          "columnName": "id",
          "dataType": "BIGINT",
          "comment": "主键ID",
          "nullable": false,
          "primaryKey": true
        },
        {
          "columnName": "order_no",
          "dataType": "VARCHAR(64)",
          "comment": "订单编号",
          "nullable": false
        }
      ]
    }
  ]
}
```

#### 4.3.2 获取表详情

```http
GET /api/v1/admin/metadata/table?tenantId=tenant_001&tableName=orders
Authorization: Bearer {accessToken}
```

#### 4.3.3 更新字段业务注释

```http
POST /api/v1/admin/metadata/field
Authorization: Bearer {accessToken}
Content-Type: application/json

{
  "tenantId": "tenant_001",
  "tableName": "orders",
  "columnName": "status",
  "businessComment": "订单状态：1-待支付，2-已支付，3-已发货，4-已完成"
}
```

#### 4.3.4 AI 语义解析

```http
POST /api/v1/admin/metadata/ai-suggest
Authorization: Bearer {accessToken}
Content-Type: application/json

{
  "tenantId": "tenant_001",
  "tableName": "orders",
  "fields": [
    {"name": "status", "comment": "状态码"}
  ]
}
```

**响应**（源自 `AiSuggestResponse.java`）：

```json
{
  "code": 200,
  "message": "success",
  "data": {
    "suggestions": [
      {
        "columnName": "status",
        "comment": "订单状态枚举字段，建议明确各数值对应业务含义"
      }
    ]
  }
}
```

### 4.4 模型即时验证

保存模型配置后，必须通过真实的 OpenAI 兼容 chat 接口验证模型名称、鉴权和响应能力。仅访问 `/v1/models` 不作为可用证据。

```http
POST /api/v1/admin/model/{modelId}/probe
Authorization: Bearer {accessToken}
```

调用账号需要 `ADMIN:MODEL:HEALTH` 权限。验证操作会进入管理审计，失败原因只返回归一化错误码和脱敏说明。

```json
{
  "code": 200,
  "message": "success",
  "data": {
    "modelId": 1,
    "status": "HEALTHY",
    "checkedAt": "2026-08-15T16:30:00",
    "costMs": 428,
    "errorCode": null,
    "message": "模型验证通过"
  }
}
```

健康列表中的 `tested=false` 表示模型从未成功或失败地完成实际调用，前端必须显示“未验证”，不得显示为“正常”。模型新增或修改后会强制停用并进入待验证状态；验证通过后仍需管理员显式启用，不能让未经验证的新配置直接承载客户请求。

验证与真实问数共享同一套 OpenAI 兼容地址规范：配置可填写服务根地址、以 `/v1` 结尾的 API 地址或完整的 `/v1/chat/completions` 地址。只有 HTTP 成功且响应能够解析出非空的 `choices[0].message.content` 才能标记为 `HEALTHY`；HTML 页面、错误 JSON、空响应及供应商私有的非兼容响应均判定为验证失败。

### 4.5 插件治理

插件治理接口仅对系统管理员开放，并分别要求 `ADMIN:PLUGIN:READ` 与 `ADMIN:PLUGIN:WRITE` 权限。响应只暴露稳定元数据，不返回插件实例、类名或内部实现。

```http
GET /api/v1/admin/plugins
Authorization: Bearer {accessToken}
```

返回注册中心中的全部插件元数据；全局目录不带租户上下文，`granted` 恒为 `null`。

```json
{
  "code": 200,
  "message": "success",
  "data": [
    {
      "pluginId": "chart_mapper",
      "version": "1.0.0",
      "access": "ORCHESTRATED",
      "costLevel": "LOW",
      "idempotent": true,
      "grantable": true,
      "granted": null,
      "description": "服务端图表映射"
    }
  ]
}
```

```http
GET /api/v1/admin/tenants/{tenantId}/plugins
Authorization: Bearer {accessToken}
```

租户视图合并该租户的授权记录：`granted=true` 表示已授权；未写入记录的受控业务插件按 `granted=false` 展示，并在统一执行网关层 fail-closed。系统插件（`access=SYSTEM_ONLY`）由受控工作流固定调用，`grantable=false` 且 `granted` 恒为 `null`，不接受租户授权。

```http
PUT /api/v1/admin/tenants/{tenantId}/plugins/{pluginId}
Authorization: Bearer {accessToken}
Content-Type: application/json

{"granted": true}
```

写入必须显式携带 `granted`；插件不存在返回 `NOT_FOUND`，对系统插件授权或缺少 `granted` 返回 `INVALID_PARAM`。授权变更进入管理审计（动作 `TENANT_PLUGIN_GRANT_UPDATE`，资源 `TENANT_PLUGIN_GRANT`）。

管理端 SPA 提供 `/plugin` 插件治理页面（菜单权限 `MENU:ADMIN:PLUGIN`）：上半部分是插件目录，下半部分按租户切换查看授权状态并提供授权开关；系统插件行固定显示“系统插件固定调用”，不接受开关操作。

### 4.6 人工审批管理

仅对平台系统管理员开放，分别要求 `ADMIN:APPROVAL:READ` / `ADMIN:APPROVAL:WRITE` 权限：

```http
GET  /api/v1/admin/agent-approvals?tenantId={tenantId}&status={PENDING|APPROVED|REJECTED}
POST /api/v1/admin/agent-approvals/{id}/decide
POST /api/v1/admin/agent-approvals/{id}/resume
```

- `AgentApprovalView` 返回 `id`、`tenantId`、`executionId`、`stage`、`status`、`approverId`、`comment`、`createdAt`、`decidedAt`，以及脱敏提问摘要 `questionSummary`、已续跑标记 `resumed` 与 `resumedAt`。
- 续跑只能从审批通过（`APPROVED`）的节点发起，同一执行只允许续跑一次，并重新完整经过 `SqlGuardedQueryExecutor` 安全查询链。

### 4.7 知识库文档管理

需要 `ADMIN:KNOWLEDGE:READ` / `ADMIN:KNOWLEDGE:WRITE` 权限（租户管理员仅限本租户，平台系统管理员可指定 `tenantId`），对应管理端 `/knowledge` 页面（菜单权限 `MENU:ADMIN:KNOWLEDGE`）：

```http
GET    /api/v1/admin/knowledge-documents?tenantId={tenantId}&status={DRAFT|PUBLISHED|ARCHIVED}&keyword=&page=1&size=20
POST   /api/v1/admin/knowledge-documents
PUT    /api/v1/admin/knowledge-documents/{id}
POST   /api/v1/admin/knowledge-documents/{id}/publish
POST   /api/v1/admin/knowledge-documents/{id}/archive
DELETE /api/v1/admin/knowledge-documents/{id}
```

- 新建与编辑请求体：`{ "tenantId": "...", "title": "销售口径说明", "content": "...", "source": "财务部制度", "version": "1.0" }`（新建初始状态为 `DRAFT`）。
- 仅 `PUBLISHED` 状态且携带非空版本与来源的文档会进入 `knowledge_retrieve` 检索范围（租户须同时在 `/plugin` 显式授权 `knowledge_retrieve`）；发布时同步触发向量索引构建（若已启用向量库），归档或删除时清理旧向量分块。

### 4.8 数字员工管理

需要 `ADMIN:DIGITAL_EMPLOYEE:READ` / `WRITE` / `RUN` 权限：

```http
GET    /api/v1/admin/digital-employees?tenantId=&keyword=&status=
GET    /api/v1/admin/digital-employees/{id}
POST   /api/v1/admin/digital-employees
PUT    /api/v1/admin/digital-employees/{id}
DELETE /api/v1/admin/digital-employees/{id}
POST   /api/v1/admin/digital-employees/{id}/run
GET    /api/v1/admin/digital-employees/runs?tenantId=&employeeId=&triggerSource=&success=&page=1&size=10
GET    /api/v1/admin/digital-employees/overview?tenantId=&windowHours=24
```

---

## 5. 错误码字典

### 5.1 错误码定义

```java
// 源自 ErrorCode.java
public enum ErrorCode {
    SUCCESS(200, "success"),
    INVALID_PARAM(400, "参数校验失败"),
    UNAUTHORIZED(401, "未登录或登录已过期"),
    FORBIDDEN(403, "无权限访问"),
    NOT_FOUND(404, "资源不存在"),
    METHOD_NOT_SUPPORTED(405, "请求方法不支持"),
    CONFLICT(409, "资源冲突"),
    TOO_MANY_REQUESTS(429, "请求过于频繁"),
    BUSINESS_ERROR(600, "业务处理失败"),
    TENANT_NOT_FOUND(601, "租户不存在"),
    USER_NOT_FOUND(602, "用户不存在"),
    ROLE_NOT_FOUND(603, "角色不存在"),
    MODEL_NOT_FOUND(604, "模型不存在"),
    MODEL_UNAVAILABLE(605, "模型不可用"),
    TENANT_DB_CONFIG_NOT_FOUND(606, "租户数据源配置不存在"),
    ORG_UNIT_NOT_FOUND(607, "组织节点不存在"),
    ORG_UNIT_TYPE_NOT_FOUND(608, "组织类型不存在"),
    ORG_RELATION_NOT_FOUND(609, "组织关系不存在"),
    CONFIG_INVALID(610, "配置错误"),
    ORG_RELATION_EXECUTION_NOT_FOUND(611, "组织关系执行项不存在"),
    MENU_NOT_FOUND(612, "菜单不存在"),
    SECURITY_VIOLATION(620, "安全校验失败"),
    SQL_INVALID(621, "SQL 校验失败"),
    DATA_SCOPE_INVALID(622, "数据权限规则错误"),
    SECURITY_WRITE_BLOCKED(623, "写操作已被安全策略拦截"),
    SECURITY_TENANT_SCOPE_BLOCKED(624, "跨租户访问已被安全策略拦截"),
    SECURITY_ALLOWLIST_BLOCKED(625, "非白名单访问已被安全策略拦截"),
    BILLING_INVALID(630, "计费配置错误"),
    BILLING_BALANCE_INSUFFICIENT(631, "余额不足"),
    BILLING_QUOTA_EXCEEDED(632, "限额触发"),
    BILLING_PLAN_CONFLICT(633, "套餐冲突"),
    AUTH_INVALID(640, "认证失败"),
    TOKEN_INVALID(641, "Token 无效"),
    SYSTEM_ERROR(500, "系统异常，请稍后再试");
}
```

### 5.2 错误码分类表

| 错误码范围 | 分类 | 说明 |
|------------|------|------|
| **200** | 成功 | 请求成功 |
| **400-499** | 客户端错误 | 参数错误、认证失败、权限不足 |
| **500** | 系统错误 | 服务器内部错误 |
| **600-699** | 业务错误 | 业务逻辑处理失败 |

### 5.3 错误码详解

| 错误码 | 名称 | 说明 | 处理建议 |
|--------|------|------|----------|
| **200** | SUCCESS | 请求成功 | - |
| **400** | INVALID_PARAM | 参数校验失败 | 检查请求参数格式和必填项 |
| **401** | UNAUTHORIZED | 未登录或登录已过期 | 重新登录获取新 Token |
| **403** | FORBIDDEN | 无权限访问 | 检查用户权限配置 |
| **404** | NOT_FOUND | 资源不存在 | 检查请求的资源 ID |
| **409** | CONFLICT | 资源冲突 | 检查资源唯一性约束 |
| **429** | TOO_MANY_REQUESTS | 请求过于频繁 | 降低请求频率，稍后重试 |
| **500** | SYSTEM_ERROR | 系统异常 | 联系技术支持 |
| **601** | TENANT_NOT_FOUND | 租户不存在 | 检查租户 ID 是否正确 |
| **602** | USER_NOT_FOUND | 用户不存在 | 检查用户是否已注册 |
| **604** | MODEL_NOT_FOUND | 模型不存在 | 使用有效的模型名称 |
| **605** | MODEL_UNAVAILABLE | 模型不可用 | 稍后重试或切换模型 |
| **620** | SECURITY_VIOLATION | 安全校验失败 | SQL 包含危险操作 |
| **621** | SQL_INVALID | SQL 校验失败 | AI 生成的 SQL 不符合规范 |
| **631** | BILLING_BALANCE_INSUFFICIENT | 余额不足 | 充值或升级套餐 |
| **632** | BILLING_QUOTA_EXCEEDED | 限额触发 | 升级套餐或等待次日重置 |
| **641** | TOKEN_INVALID | Token 无效 | 重新登录 |

### 5.4 错误响应格式

```json
{
  "code": 631,
  "message": "余额不足",
  "data": null,
  "timestamp": "2026-01-29T10:30:00Z",
  "requestId": "req_xyz789",
  "details": {
    "currentBalance": 100,
    "requiredAmount": 500,
    "suggestion": "请升级套餐或充值"
  }
}
```

---

## 6. 请求与响应规范

### 6.1 统一响应格式

```typescript
interface ApiResponse<T> {
  code: number;          // 状态码
  message: string;       // 状态消息
  data: T | null;        // 业务数据
  timestamp?: string;    // 响应时间戳
  requestId?: string;    // 请求追踪ID
}
```

### 6.2 分页响应格式

```typescript
// 源自 PageResult.java
interface PageResult<T> {
  list: T[];             // 数据列表
  total: number;         // 总记录数
  page: number;          // 当前页码
  size: number;          // 每页条数
}
```

### 6.3 请求参数规范

**路径参数**：

```http
GET /api/v1/chat/history/{id}
```

**查询参数**：

```http
GET /api/v1/chat/history?page=1&size=10&keyword=销售
```

**请求体**：

```http
POST /api/v1/chat/ask
Content-Type: application/json

{
  "question": "查询本月销售额"
}
```

### 6.4 日期时间格式

| 场景 | 格式 | 示例 |
|------|------|------|
| ISO 8601 | `yyyy-MM-dd'T'HH:mm:ss'Z'` | `2026-01-29T10:30:00Z` |
| 带时区 | `yyyy-MM-dd'T'HH:mm:ss±HH:mm` | `2026-01-29T18:30:00+08:00` |
| 日期 | `yyyy-MM-dd` | `2026-01-29` |

### 6.5 限流规则

| 套餐 | QPS 限制 | 并发限制 |
|------|----------|----------|
| FREE | 10 | 5 |
| BASIC | 50 | 20 |
| PRO | 200 | 100 |
| ENTERPRISE | 定制 | 定制 |

**限流响应**：

```json
{
  "code": 429,
  "message": "请求过于频繁",
  "data": null,
  "details": {
    "retryAfter": 60,
    "limit": 50,
    "remaining": 0,
    "reset": "2026-01-29T10:31:00Z"
  }
}
```

---

## 7. SDK 开发指南

### 7.1 SDK 架构设计

```mermaid
graph TB
    subgraph SDK["LingSQL SDK"]
        Client["LingSqlClient"]
        Auth["AuthModule"]
        Chat["ChatModule"]
        Admin["AdminModule"]
        Http["HttpClient"]
        Cache["TokenCache"]
    end

    subgraph External["外部依赖"]
        OkHttp["OkHttp / Axios"]
        Jackson["Jackson / Gson"]
    end

    Client --> Auth & Chat & Admin
    Auth --> Http
    Chat --> Http
    Admin --> Http
    Http --> OkHttp
    Http --> Jackson
    Auth --> Cache
```

### 7.2 Java SDK 示例

```java
// 1. 初始化客户端
LingSqlClient client = LingSqlClient.builder()
    .baseUrl("https://api.lingsql.com")
    .connectTimeout(30, TimeUnit.SECONDS)
    .readTimeout(60, TimeUnit.SECONDS)
    .build();

// 2. 登录获取 Token
LoginResponse loginResp = client.auth().login(
    LoginRequest.builder()
        .username("admin")
        .password("password123")
        .tenantId("tenant_001")
        .build()
);

// 3. 设置认证信息
client.setAccessToken(loginResp.getAccessToken());

// 4. 发起问答
ChatResult result = client.chat().ask(
    ChatRequest.builder()
        .question("查询本月销售额超过10万的产品")
        .modelName("QWEN-PLUS")
        .build()
);

System.out.println("SQL: " + result.getSql());
System.out.println("结果: " + result.getResult());

// 5. Token 自动刷新（推荐封装）
client.enableAutoRefresh(loginResp.getRefreshToken());
```

### 7.3 JavaScript/TypeScript SDK 示例

```typescript
// 1. 安装 SDK
// npm install @lingsql/sdk

import { LingSqlClient, ChatRequest } from '@lingsql/sdk';

// 2. 初始化客户端
const client = new LingSqlClient({
  baseUrl: 'https://api.lingsql.com',
  timeout: 30000,
});

// 3. 登录
const loginResp = await client.auth.login({
  username: 'admin',
  password: 'password123',
  tenantId: 'tenant_001',
});

client.setToken(loginResp.accessToken);

// 4. 发起问答
const result = await client.chat.ask({
  question: '查询本月销售额超过10万的产品',
  modelName: 'QWEN-PLUS',
});

console.log('SQL:', result.sql);
console.log('结果:', result.result);

// 5. 自动刷新 Token
client.enableAutoRefresh(loginResp.refreshToken);
```

### 7.4 SDK 核心类设计

```java
/**
 * LingSQL SDK 核心客户端
 */
public class LingSqlClient {
    private final String baseUrl;
    private final HttpClient httpClient;
    private volatile String accessToken;
    private volatile String refreshToken;

    // 模块实例
    private final AuthModule authModule;
    private final ChatModule chatModule;
    private final AdminModule adminModule;

    /**
     * 构建器模式创建客户端
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * 认证模块
     */
    public AuthModule auth() {
        return authModule;
    }

    /**
     * 对话模块
     */
    public ChatModule chat() {
        return chatModule;
    }

    /**
     * 管理模块
     */
    public AdminModule admin() {
        return adminModule;
    }

    /**
     * 启用自动刷新
     */
    public void enableAutoRefresh(String refreshToken) {
        this.refreshToken = refreshToken;
        startRefreshScheduler();
    }

    /**
     * 执行 HTTP 请求（内部方法）
     */
    <T> T execute(Request request, Class<T> responseType) {
        // 添加认证头
        request.addHeader("Authorization", "Bearer " + accessToken);
        // 执行请求
        Response response = httpClient.execute(request);
        // 处理响应
        return parseResponse(response, responseType);
    }
}
```

---

## 8. 插件开发规范

> 本章是目标设计草案，不是当前可安装插件的发布协议。当前仓库已经具备纯 Java、类型安全的受控插件 SPI、注册中心、统一执行网关，以及插件目录只读与租户授权维护 API；受控业务插件未授权时在执行网关层直接拒绝。可信 JAR 加载、MCP 远程插件和第三方发布流程尚未完成，外部开发者暂时不能按本章示例直接打包安装。

### 8.1 插件架构

```mermaid
graph TB
    subgraph Host["宿主系统"]
        PluginManager["插件管理器"]
        PluginRegistry["插件注册表"]
        EventBus["事件总线"]
    end

    subgraph Plugins["插件实例"]
        P1["Excel 导出插件"]
        P2["钉钉通知插件"]
        P3["自定义模型插件"]
    end

    subgraph Lifecycle["生命周期"]
        Init["初始化"]
        Start["启动"]
        Stop["停止"]
        Destroy["销毁"]
    end

    PluginManager --> PluginRegistry
    PluginManager --> EventBus
    PluginRegistry --> Plugins
    EventBus --> Plugins
    Plugins --> Lifecycle
```

### 8.2 插件接口定义

```java
/**
 * LingSQL 插件接口
 */
public interface LingSqlPlugin {

    /**
     * 插件唯一标识
     */
    String getId();

    /**
     * 插件名称
     */
    String getName();

    /**
     * 插件版本
     */
    String getVersion();

    /**
     * 初始化插件
     */
    void init(PluginContext context);

    /**
     * 启动插件
     */
    void start();

    /**
     * 停止插件
     */
    void stop();

    /**
     * 销毁插件
     */
    void destroy();
}

/**
 * 插件上下文
 */
public interface PluginContext {

    /**
     * 获取配置
     */
    String getConfig(String key);

    /**
     * 注册事件监听器
     */
    void registerListener(String event, EventListener listener);

    /**
     * 获取 API 客户端
     */
    LingSqlClient getApiClient();

    /**
     * 获取日志记录器
     */
    Logger getLogger();
}
```

### 8.3 事件扩展点

| 事件名称 | 触发时机 | 参数 |
|----------|----------|------|
| `chat.before.ask` | 问答请求前 | ChatRequest |
| `chat.after.ask` | 问答完成后 | ChatResult |
| `chat.error` | 问答异常时 | Exception |
| `sql.before.execute` | SQL 执行前 | String sql |
| `sql.after.execute` | SQL 执行后 | QueryResult |
| `billing.charge` | 计费扣款时 | BillingEvent |
| `user.login` | 用户登录时 | UserSession |
| `user.logout` | 用户登出时 | UserSession |

### 8.4 插件开发示例：Excel 导出

```java
/**
 * Excel 导出插件
 */
@Plugin(id = "excel-export", name = "Excel 导出插件", version = "1.0.0")
public class ExcelExportPlugin implements LingSqlPlugin {

    private PluginContext context;
    private Logger logger;

    @Override
    public void init(PluginContext context) {
        this.context = context;
        this.logger = context.getLogger();
    }

    @Override
    public void start() {
        // 注册问答完成事件监听
        context.registerListener("chat.after.ask", this::onChatComplete);
        logger.info("Excel 导出插件已启动");
    }

    /**
     * 处理问答完成事件
     */
    private void onChatComplete(Event event) {
        ChatResult result = (ChatResult) event.getData();

        // 检查是否需要导出
        if (!shouldExport(result)) {
            return;
        }

        // 生成 Excel 文件
        byte[] excelBytes = generateExcel(result);

        // 存储或返回文件
        String fileUrl = uploadFile(excelBytes, "query_result.xlsx");

        // 添加到结果扩展属性
        result.setExtension("excelUrl", fileUrl);
    }

    private boolean shouldExport(ChatResult result) {
        return result.getOptions() != null
            && Boolean.TRUE.equals(result.getOptions().get("exportExcel"));
    }

    private byte[] generateExcel(ChatResult result) {
        try (Workbook workbook = new XSSFWorkbook()) {
            Sheet sheet = workbook.createSheet("查询结果");

            // 写入表头
            Row headerRow = sheet.createRow(0);
            List<String> columns = result.getResult().getColumns();
            for (int i = 0; i < columns.size(); i++) {
                headerRow.createCell(i).setCellValue(columns.get(i));
            }

            // 写入数据
            List<List<Object>> rows = result.getResult().getRows();
            for (int i = 0; i < rows.size(); i++) {
                Row dataRow = sheet.createRow(i + 1);
                List<Object> row = rows.get(i);
                for (int j = 0; j < row.size(); j++) {
                    dataRow.createCell(j).setCellValue(String.valueOf(row.get(j)));
                }
            }

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            workbook.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            logger.error("生成 Excel 失败", e);
            return new byte[0];
        }
    }

    @Override
    public void stop() {
        logger.info("Excel 导出插件已停止");
    }

    @Override
    public void destroy() {
        // 清理资源
    }
}
```

### 8.5 插件配置

```yaml
# plugin.yml - 插件描述文件
plugin:
  id: excel-export
  name: Excel 导出插件
  version: 1.0.0
  author: 余炘洋
  description: 将查询结果导出为 Excel 文件
  main: com.lingsql.plugin.ExcelExportPlugin

# 依赖声明
dependencies:
  - org.apache.poi:poi-ooxml:5.2.3

# 配置项
config:
  maxRows:
    type: integer
    default: 10000
    description: 最大导出行数
  fileExpireHours:
    type: integer
    default: 24
    description: 文件过期时间（小时）
```

### 8.6 插件打包与发布

```bash
# 1. 构建插件
mvn clean package

# 2. 插件目录结构
excel-export-plugin-1.0.0/
├── plugin.yml           # 插件描述
├── lib/                 # 依赖库
│   └── poi-ooxml-5.2.3.jar
└── excel-export-1.0.0.jar  # 插件主包

# 3. 安装插件
cp -r excel-export-plugin-1.0.0 /opt/lingsql/plugins/

# 4. 重启服务或热加载
curl -X POST http://localhost:8000/actuator/plugins/reload
```

---

## 9. Webhook 集成

### 9.1 Webhook 概述

```mermaid
sequenceDiagram
    participant LingSQL as LingSQL 系统
    participant Webhook as Webhook 服务
    participant Third as 第三方系统

    LingSQL->>Webhook: 触发事件
    Webhook->>Third: POST /webhook/callback
    Third-->>Webhook: 200 OK
    Webhook-->>LingSQL: 投递成功

    Note over Webhook,Third: 失败时重试（3次，指数退避）
```

### 9.2 Webhook 配置

```json
{
  "webhooks": [
    {
      "id": "wh_001",
      "name": "钉钉通知",
      "url": "https://oapi.dingtalk.com/robot/send?access_token=xxx",
      "events": ["chat.after.ask", "billing.charge"],
      "secret": "SEC_xxx",
      "enabled": true,
      "retryPolicy": {
        "maxRetries": 3,
        "backoffMs": [1000, 5000, 15000]
      }
    }
  ]
}
```

### 9.3 Webhook 请求格式

```http
POST /webhook/callback
Content-Type: application/json
X-LingSQL-Event: chat.after.ask
X-LingSQL-Signature: sha256=xxx
X-LingSQL-Timestamp: 1706518200000

{
  "event": "chat.after.ask",
  "timestamp": "2026-01-29T10:30:00Z",
  "data": {
    "requestId": "req_xyz789",
    "tenantId": "tenant_001",
    "userId": 12345,
    "question": "查询本月销售额",
    "sql": "SELECT SUM(amount) FROM orders...",
    "tokenUsage": 384,
    "costAmount": 768,
    "executionTime": 1234
  }
}
```

### 9.4 签名验证

```java
/**
 * 验证 Webhook 签名
 */
public boolean verifySignature(String payload, String signature, String secret) {
    try {
        Mac mac = Mac.getInstance("HmacSHA256");
        SecretKeySpec keySpec = new SecretKeySpec(secret.getBytes(), "HmacSHA256");
        mac.init(keySpec);
        byte[] hash = mac.doFinal(payload.getBytes());
        String expected = "sha256=" + Hex.encodeHexString(hash);
        return MessageDigest.isEqual(expected.getBytes(), signature.getBytes());
    } catch (Exception e) {
        return false;
    }
}
```

---

## 10. 最佳实践

### 10.1 认证最佳实践

```mermaid
flowchart TD
    A["应用启动"] --> B["登录获取 Token"]
    B --> C["存储 Token"]
    C --> D["发起 API 请求"]
    D --> E{Token 有效？}
    E -->|是| F["执行业务"]
    E -->|否| G{有 Refresh Token？}
    G -->|是| H["刷新 Token"]
    H --> C
    G -->|否| I["重新登录"]
    I --> B
    F --> J["返回结果"]
```

**建议**：

1. **Token 存储**：安全存储 Token，避免明文存储
2. **自动刷新**：在 Token 过期前主动刷新
3. **失败重试**：401 响应时自动刷新并重试
4. **登出清理**：登出时清除本地 Token

### 10.2 错误处理最佳实践

```typescript
// TypeScript 示例
async function callApi<T>(request: () => Promise<T>): Promise<T> {
  try {
    return await request();
  } catch (error) {
    if (error.code === 401) {
      // Token 过期，尝试刷新
      await refreshToken();
      return await request();
    }
    if (error.code === 429) {
      // 限流，等待后重试
      await sleep(error.details.retryAfter * 1000);
      return await request();
    }
    if (error.code >= 500) {
      // 服务端错误，记录日志
      logger.error('服务端错误', error);
    }
    throw error;
  }
}
```

### 10.3 性能优化建议

| 场景 | 优化建议 |
|------|----------|
| **批量查询** | 合并多个查询为一次请求 |
| **结果缓存** | 对相同问题缓存结果 |
| **连接复用** | 使用 HTTP 连接池 |
| **压缩传输** | 启用 Gzip 压缩 |
| **超时设置** | 合理设置超时时间 |

### 10.4 安全建议

1. **HTTPS 强制**：所有 API 调用必须使用 HTTPS
2. **密钥保护**：不在客户端暴露敏感密钥
3. **输入验证**：对用户输入进行验证和转义
4. **权限最小化**：只申请必要的权限
5. **日志脱敏**：日志中不记录敏感信息

---

## 11. FAQ

### Q1: 如何获取 API 访问凭证？

1. 联系管理员创建租户账号
2. 使用 `/api/v1/auth/login` 登录获取 Token
3. 在后续请求中携带 `Authorization: Bearer {token}`

### Q2: Token 过期后如何处理？

- Access Token 默认 24 小时过期（可通过 `LINGSQL_JWT_TTL` 调整；首次登录强制改密受限 Token 默认 10 分钟）
- 使用 Refresh Token 调用 `/api/v1/auth/refresh` 获取新 Token
- Refresh Token 默认 7 天过期，过期后需重新登录

### Q3: 如何处理限流？

- 检查响应头 `X-RateLimit-Remaining`
- 收到 429 响应时，等待 `Retry-After` 指定的时间
- 考虑升级套餐获取更高限额

### Q4: 支持哪些 AI 模型？

| 模型 | 可用套餐 | 特点 |
|------|----------|------|
| GPT-4 | PRO/ENTERPRISE | 最强推理能力 |
| GPT-4O | BASIC+ | 多模态优化 |
| GPT-4O-MINI | 全部 | 轻量快速 |
| QWEN-MAX | BASIC+ | 中文优化 |
| QWEN-PLUS | 全部 | 性价比高 |
| DEEPSEEK-CHAT | 全部 | 经济实惠 |

### Q5: 如何调试 API 请求？

1. 使用 Postman/Insomnia 等工具
2. 添加 `X-Request-Id` 头用于追踪
3. 查看响应中的 `requestId` 字段
4. 联系技术支持时提供 requestId

### Q6: SDK 支持哪些语言？

- 当前未发布官方 SDK。
- Java 25 后端和 TypeScript/Vue 管理端可按已实现的 HTTP API 集成。
- Python、Go 和 .NET SDK 不在当前产品范围内。

### Q7: 如何贡献插件？

1. Fork 官方插件仓库
2. 按照插件开发规范编写
3. 提交 Pull Request
4. 通过代码审核后合并

---

## 附录 A: API 端点速查表

| 方法 | 路径 | 说明 | 权限 |
|------|------|------|------|
| **认证** |
| POST | `/api/v1/auth/login` | 登录 | 公开 |
| PUT | `/api/v1/auth/password` | 完成首次登录强制改密 | `PASSWORD_CHANGE_ONLY` |
| POST | `/api/v1/auth/logout` | 登出 | 已认证 |
| POST | `/api/v1/auth/refresh` | 刷新 Token | 公开 |
| GET | `/api/v1/auth/me` | 获取当前用户 | 已认证 |
| GET | `/api/v1/auth/menus` | 获取菜单树 | 已认证 |
| **对话** |
| POST | `/api/v1/chat/ask` | 发起问答 | API:CHAT:ASK |
| GET | `/api/v1/chat/history` | 历史列表 | API:CHAT:HISTORY:READ |
| GET | `/api/v1/chat/history/{id}` | 历史详情 | API:CHAT:HISTORY:READ |
| PUT | `/api/v1/chat/history/{id}` | 重命名历史 | API:CHAT:HISTORY:WRITE |
| DELETE | `/api/v1/chat/history/{id}` | 删除历史 | API:CHAT:HISTORY:WRITE |
| **租户管理** |
| GET | `/api/v1/admin/tenants` | 租户列表 | ADMIN:TENANT:READ |
| POST | `/api/v1/admin/tenants` | 创建租户 | ADMIN:TENANT:WRITE |
| PUT | `/api/v1/admin/tenants/{id}` | 更新租户 | ADMIN:TENANT:WRITE |
| DELETE | `/api/v1/admin/tenants/{id}` | 删除租户 | ADMIN:TENANT:DELETE |
| **计费管理** |
| GET | `/api/v1/admin/billing/policies` | 策略列表 | ADMIN:BILLING:READ |
| POST | `/api/v1/admin/billing/policies` | 创建策略 | ADMIN:BILLING:WRITE |
| PUT | `/api/v1/admin/billing/policies/{id}` | 更新策略 | ADMIN:BILLING:WRITE |
| POST | `/api/v1/admin/billing/policies/{id}/activate` | 激活策略 | ADMIN:BILLING:WRITE |
| GET | `/api/v1/admin/billing/overrides` | 覆盖列表 | ADMIN:BILLING:READ |
| GET | `/api/v1/admin/billing/overrides/{tenantId}` | 查询覆盖 | ADMIN:BILLING:READ |
| PUT | `/api/v1/admin/billing/overrides/{tenantId}` | 设置覆盖 | ADMIN:BILLING:WRITE |
| POST | `/api/v1/admin/billing/acceptance/sessions` | 冻结计费验收基线 | ADMIN:BILLING:WRITE |
| POST | `/api/v1/admin/billing/acceptance/sessions/{sessionId}/close` | 生成不可变计费验收回执 | ADMIN:BILLING:WRITE |
| **元数据管理** |
| GET | `/api/v1/admin/metadata/schema` | Schema 列表 | ADMIN:METADATA:READ |
| GET | `/api/v1/admin/metadata/table` | 表详情 | ADMIN:METADATA:READ |
| POST | `/api/v1/admin/metadata/field` | 更新字段注释 | ADMIN:METADATA:WRITE |
| PUT | `/api/v1/admin/metadata/isolated` | 更新隔离字段 | ADMIN:METADATA:WRITE |
| POST | `/api/v1/admin/metadata/ai-suggest` | AI 语义解析 | ADMIN:METADATA:AI |
| **长期记忆与候选** |
| GET/POST | `/api/v1/chat/memories` | 查询或写入我的永久记忆 | API:CHAT:MEMORY:READ/WRITE |
| PUT/DELETE | `/api/v1/chat/memories/{id}` | 纠正或撤销我的永久记忆 | API:CHAT:MEMORY:WRITE |
| GET/POST | `/api/v1/chat/memories/candidates`、`/extract` | 查询或从会话提炼我的记忆候选 | API:CHAT:MEMORY:READ/WRITE |
| POST | `/api/v1/chat/memories/candidates/{id}/approve`、`/reject` | 采纳或拒绝我的记忆候选 | API:CHAT:MEMORY:WRITE |
| GET | `/api/v1/chat/memories/export` | 导出我的长期记忆与候选 | API:CHAT:MEMORY:READ |
| GET/POST/PUT/DELETE | `/api/v1/admin/agent-memories`、`/{id}`、`/{id}/purge` | 管理端长期记忆查询、维护、候选审核、导出与清除 | ADMIN:MEMORY:READ/WRITE |
| **人工审批** |
| GET | `/api/v1/admin/agent-approvals` | 查询人工审批节点列表 | ADMIN:APPROVAL:READ + 系统管理员 |
| POST | `/api/v1/admin/agent-approvals/{id}/decide` | 审批通过或驳回 | ADMIN:APPROVAL:WRITE + 系统管理员 |
| POST | `/api/v1/admin/agent-approvals/{id}/resume` | 审批通过后受控续跑 | ADMIN:APPROVAL:WRITE + 系统管理员 |
| **插件与知识库** |
| GET/PUT | `/api/v1/admin/plugins`、`/api/v1/admin/tenants/{tenantId}/plugins/{pluginId}` | 插件目录只读与租户授权开关 | ADMIN:PLUGIN:READ/WRITE + 系统管理员 |
| GET/POST/PUT/DELETE | `/api/v1/admin/knowledge-documents`、`/{id}`、`/{id}/publish`、`/{id}/archive` | 租户知识库文档 CRUD、发布与归档 | ADMIN:KNOWLEDGE:READ/WRITE |
| **数字员工** |
| GET/POST/PUT/DELETE | `/api/v1/admin/digital-employees`、`/{id}`、`/{id}/run`、`/runs`、`/overview` | 数字员工管理、执行、日志与概览 | ADMIN:DIGITAL_EMPLOYEE:READ/WRITE/RUN |
| **计费对账与账单** |
| POST/GET | `/api/v1/admin/billing/vendor-bills/import`、`/vendor-bills` | 供应商账单 CSV 导入与匹配查询 | ADMIN:BILLING:WRITE/READ + 系统管理员 |
| GET/PUT | `/api/v1/admin/billing/invocations/unknown`、`/invocations/{invocationId}/resolve` | UNKNOWN 物理调用工作台与裁决 | ADMIN:BILLING:READ/WRITE + 系统管理员 |
| GET/PUT | `/api/v1/admin/billing/reconcile/logs`、`/reconcile/logs/{id}/resolve` | 计费对账日志查询与标记处理 | ADMIN:BILLING:READ/WRITE + 系统管理员 |
| GET | `/api/v1/admin/billing/readiness/snapshot`、`/ledger/evidence` | 计费商用就绪快照与请求级账本证据 | ADMIN:BILLING:READ + 系统管理员 |
| **发布与验收** |
| GET | `/api/v1/admin/runtime/fingerprint?modelTenantId={tenantId}` | 当前 Git SHA、Flyway、数据快照、槽位、发布 ID 与指定租户授权模型路由指纹 | ADMIN:TENANT:READ + 系统管理员 |
| GET/PUT | `/api/v1/admin/tenant-model-routes/{tenantId}` | 查询或完整替换租户模型授权路由 | ADMIN:MODEL:READ/WRITE + 系统管理员 |
| GET | `/api/v1/admin/tenant-readiness/{tenantId}/first-question` | 汇总租户开始真实问数前的五项只读门禁 | ADMIN:TENANT:READ + 系统管理员 |

---

## 附录 B: HTTP 状态码映射

| HTTP 状态码 | 业务错误码 | 说明 |
|-------------|-----------|------|
| 200 | 200 | 成功 |
| 400 | 400 | 参数错误 |
| 401 | 401, 640, 641 | 认证失败 |
| 403 | 403 | 权限不足 |
| 404 | 404, 601-604 | 资源不存在 |
| 409 | 409, 633 | 资源冲突 |
| 429 | 429 | 限流 |
| 500 | 500 | 系统错误 |
| 200 | 600-632 | 业务错误（HTTP 200，业务失败） |

---

## 文档变更历史

| 版本 | 日期 | 作者 | 变更说明 |
|------|------|------|----------|
| v1.0 | 2026-01-29 | 余炘洋 | 初始版本 |

---

> **技术支持**：如有问题，请联系 support@lingsql.com 或提交 Issue 至 GitHub 仓库。
