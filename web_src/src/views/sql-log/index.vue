<script setup lang="ts">
import {computed, reactive, ref, shallowRef, watch} from 'vue';
import {ElMessage} from 'element-plus';
import {useAuthStore} from '@/store/auth';
import {
  PageResult,
  SqlExecuteLogView,
  TokenAuditOverviewView,
  exportSqlLogsExcel,
  fetchSqlLogs,
  fetchTokenAuditOverview
} from '@/api/audit';
import {useRoute} from 'vue-router';

const TOKEN_TOP_N = 10;

const authStore = useAuthStore();
const route = useRoute();
const logs = ref<SqlExecuteLogView[]>([]);
const loading = shallowRef(false);
const overviewLoading = shallowRef(false);
const exporting = shallowRef(false);
const total = shallowRef(0);
const page = shallowRef(1);
const size = shallowRef(10);
const tokenOverview = ref<TokenAuditOverviewView | null>(null);
const detailDrawerVisible = shallowRef(false);
const activeLog = ref<SqlExecuteLogView | null>(null);

const searchForm = reactive({
  requestId: '',
  userId: '',
  question: '',
  requestSource: '',
  dateRange: [] as [Date, Date] | []
});

const requestSourceOptions = [
  {label: 'WEB', value: 'WEB'},
  {label: 'API', value: 'API'},
  {label: '数字员工 (DIGITAL_EMPLOYEE)', value: 'DIGITAL_EMPLOYEE'},
  {label: 'UNKNOWN', value: 'UNKNOWN'}
];

/**
 * 判断是否系统管理员。
 *
 * @author 余炘洋
 * @date 2026-01-26
 */
const isSysAdmin = computed(() => authStore.isSysAdmin);

/**
 * 当前选中租户ID。
 *
 * @author 余炘洋
 * @date 2026-01-26
 */
const activeTenantId = computed(() => {
  return isSysAdmin.value ? authStore.activeTenantId : authStore.tenantId;
});

/**
 * 当前租户范围展示文本。
 *
 * @author 余炘洋
 * @date 2026-01-26
 */
const tenantScopeLabel = computed(() => {
  if (isSysAdmin.value) {
    if (!activeTenantId.value) {
      return '全部';
    }
    return authStore.activeTenantName || activeTenantId.value;
  }
  return authStore.tenantName || authStore.tenantId || '当前租户';
});

const modelStats = computed(() => tokenOverview.value?.modelStats || []);
const tenantStats = computed(() => tokenOverview.value?.tenantStats || []);
const trendStats = computed(() => tokenOverview.value?.trend || []);

/**
 * 格式化日期。
 *
 * @param value 日期
 * @return 格式化字符串
 * @author 余炘洋
 * @date 2026-01-26
 */
const formatDateTime = (value: Date): string => {
  const pad = (num: number) => String(num).padStart(2, '0');
  const year = value.getFullYear();
  const month = pad(value.getMonth() + 1);
  const day = pad(value.getDate());
  const hour = pad(value.getHours());
  const minute = pad(value.getMinutes());
  const second = pad(value.getSeconds());
  return `${year}-${month}-${day} ${hour}:${minute}:${second}`;
};

/**
 * 校验并解析正整数用户ID，避免非数字输入拼接 NaN 触发后端 400。
 *
 * @param raw 原始输入
 * @return 正整数、undefined（空）或 null（非法）
 */
const parsePositiveUserId = (raw: string): number | undefined | null => {
  const trimmed = raw.trim();
  if (!trimmed) {
    return undefined;
  }
  if (!/^[1-9]\d*$/.test(trimmed)) {
    return null;
  }
  const parsed = Number(trimmed);
  return Number.isSafeInteger(parsed) && parsed > 0 ? parsed : null;
};

/**
 * 获取查询时间范围。
 *
 * @return 起止时间
 * @author 余炘洋
 * @date 2026-01-26
 */
const resolveTimeRange = () => {
  if (searchForm.dateRange && searchForm.dateRange.length === 2) {
    const [start, end] = searchForm.dateRange as [Date, Date];
    return {
      startTime: formatDateTime(start),
      endTime: formatDateTime(end)
    };
  }
  return {startTime: undefined, endTime: undefined};
};

/**
 * 构建公共查询参数；用户ID非法时返回 null 并提示。
 *
 * @return 查询参数或 null
 * @author 余炘洋
 * @date 2026-02-27
 */
const buildCommonParams = () => {
  const parsedUserId = parsePositiveUserId(searchForm.userId);
  if (parsedUserId === null) {
    ElMessage.warning('用户ID必须为正整数');
    return null;
  }
  const {startTime, endTime} = resolveTimeRange();
  return {
    tenantId: isSysAdmin.value ? activeTenantId.value || undefined : undefined,
    requestId: searchForm.requestId.trim() || undefined,
    userId: parsedUserId,
    question: searchForm.question.trim() || undefined,
    requestSource: searchForm.requestSource || undefined,
    startTime,
    endTime
  };
};

/**
 * 加载 SQL 日志。
 *
 * @author 余炘洋
 * @date 2026-01-26
 */
const loadLogs = async () => {
  const params = buildCommonParams();
  if (!params) {
    return;
  }
  loading.value = true;
  try {
    const result: PageResult<SqlExecuteLogView> = await fetchSqlLogs({
      ...params,
      page: page.value,
      size: size.value
    });
    logs.value = result.list || [];
    total.value = result.total || 0;
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '加载 SQL 日志失败');
  } finally {
    loading.value = false;
  }
};

/**
 * 加载 Token 审计看板。
 *
 * @author 余炘洋
 * @date 2026-02-27
 */
const loadTokenOverview = async () => {
  const params = buildCommonParams();
  if (!params) {
    return;
  }
  overviewLoading.value = true;
  try {
    tokenOverview.value = await fetchTokenAuditOverview({
      tenantId: params.tenantId,
      userId: params.userId,
      question: params.question,
      requestSource: params.requestSource,
      startTime: params.startTime,
      endTime: params.endTime,
      topN: TOKEN_TOP_N
    });
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '加载 Token 审计总览失败');
  } finally {
    overviewLoading.value = false;
  }
};

/**
 * 加载日志和看板数据。
 *
 * @author 余炘洋
 * @date 2026-02-27
 */
const loadAllData = async () => {
  const parsedUserId = parsePositiveUserId(searchForm.userId);
  if (parsedUserId === null) {
    ElMessage.warning('用户ID必须为正整数');
    return;
  }
  await Promise.all([loadLogs(), loadTokenOverview()]);
};

/**
 * 导出 SQL 日志 Excel。
 *
 * @author 余炘洋
 * @date 2026-04-07
 */
const handleExport = async () => {
  if (!isSysAdmin.value) {
    ElMessage.warning('仅超级管理员可导出');
    return;
  }
  const params = buildCommonParams();
  if (!params) {
    return;
  }
  exporting.value = true;
  try {
    const file = await exportSqlLogsExcel({
      tenantId: params.tenantId,
      userId: params.userId,
      question: params.question,
      requestSource: params.requestSource,
      startTime: params.startTime,
      endTime: params.endTime
    });
    const url = URL.createObjectURL(file.blob);
    const link = document.createElement('a');
    link.href = url;
    link.download = file.filename || `sql-log-export-${Date.now()}.xlsx`;
    link.click();
    URL.revokeObjectURL(url);
    ElMessage.success('导出完成');
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '导出失败');
  } finally {
    exporting.value = false;
  }
};

/**
 * 处理分页大小变化，同时重置页码为第一页。
 *
 * @param val 新大小
 * @author 余炘洋
 * @date 2026-01-26
 */
const handleSizeChange = (val: number) => {
  page.value = 1;
  size.value = val;
  void loadLogs();
};

/**
 * 处理页码变化。
 *
 * @param val 新页码
 * @author 余炘洋
 * @date 2026-01-26
 */
const handlePageChange = (val: number) => {
  page.value = val;
  void loadLogs();
};

/**
 * 执行查询。
 *
 * @author 余炘洋
 * @date 2026-01-26
 */
const handleSearch = () => {
  page.value = 1;
  void loadAllData();
};

/**
 * 重置查询条件。
 */
const handleReset = () => {
  searchForm.requestId = '';
  searchForm.userId = '';
  searchForm.question = '';
  searchForm.requestSource = '';
  searchForm.dateRange = [];
  handleSearch();
};

/**
 * 打开 SQL 执行详情抽屉。
 *
 * @param row 日志记录
 */
const openDetailDrawer = (row: SqlExecuteLogView) => {
  activeLog.value = row;
  detailDrawerVisible.value = true;
};

/**
 * 复制文本至剪贴板。
 *
 * @param text  文本
 * @param label 提示名称
 */
const copyText = async (text: string | undefined, label: string) => {
  if (!text || !text.trim()) {
    return;
  }
  try {
    await navigator.clipboard.writeText(text);
    ElMessage.success(`${label}已复制`);
  } catch {
    ElMessage.warning('当前环境不支持自动复制，请手动选择复制');
  }
};

/**
 * 同步 URL 查询条件。
 *
 * @author 余炘洋
 * @date 2026-01-27
 */
const applyRouteQuestion = () => {
  const question = route.query.question;
  if (typeof question === 'string' && question.trim()) {
    searchForm.question = question.trim();
  }
};

watch(activeTenantId, () => {
  if (isSysAdmin.value) {
    handleSearch();
  }
});

watch(
  () => route.query.question,
  () => {
    applyRouteQuestion();
    handleSearch();
  }
);

/**
 * 格式化数字展示。
 *
 * @param value 数值
 * @return 格式化结果
 * @author 余炘洋
 * @date 2026-02-27
 */
const formatNumber = (value?: number | null): string => {
  if (value == null || Number.isNaN(value)) {
    return '0';
  }
  return Number(value).toLocaleString('zh-CN', {maximumFractionDigits: 2});
};

/**
 * 格式化计费成本（单位：分，100 分 = 1 元）。
 *
 * @param value 成本（分）
 * @return 含元与分的可读文本
 */
const formatCostMinor = (value?: number | null): string => {
  if (value == null || Number.isNaN(value)) {
    return '0 分（¥0.00）';
  }
  const minor = Number(value);
  return `${formatNumber(minor)} 分（¥${(minor / 100).toFixed(2)}）`;
};

/**
 * 格式化百分比。
 *
 * @param value 数值
 * @return 百分比
 * @author 余炘洋
 * @date 2026-02-27
 */
const formatPercent = (value?: number | null): string => {
  if (value == null || Number.isNaN(value)) {
    return '0.00%';
  }
  return `${Number(value).toFixed(2)}%`;
};

applyRouteQuestion();
handleSearch();
</script>

<template>
  <div class="page">
    <div class="page-title">SQL 日志</div>
    <div class="page-desc">检索 SQL 执行日志、排查生成与执行 SQL 明细并查看 Token 成本看板（成本单位：计费分，100 分 = 1 元）。</div>

    <el-card class="card" shadow="never">
      <div class="toolbar">
        <div class="filters">
          <div class="tenant-scope">
            当前范围：
            <el-tag size="small" :type="activeTenantId ? 'success' : 'info'">{{ tenantScopeLabel }}</el-tag>
          </div>
          <el-input
            v-model="searchForm.requestId"
            placeholder="请求链路 ID (requestId)"
            clearable
            style="width: 210px"
            @keyup.enter="handleSearch"
          />
          <el-input
            v-model="searchForm.userId"
            placeholder="用户ID（正整数）"
            clearable
            style="width: 150px"
            @keyup.enter="handleSearch"
          />
          <el-input
            v-model="searchForm.question"
            placeholder="问题关键词"
            clearable
            style="width: 200px"
            @keyup.enter="handleSearch"
          />
          <el-select
            v-model="searchForm.requestSource"
            placeholder="来源"
            style="width: 190px"
            clearable
            @change="handleSearch"
          >
            <el-option
              v-for="item in requestSourceOptions"
              :key="item.value"
              :label="item.label"
              :value="item.value"
            />
          </el-select>
          <el-date-picker
            v-model="searchForm.dateRange"
            type="datetimerange"
            range-separator="至"
            start-placeholder="开始时间"
            end-placeholder="结束时间"
          />
          <el-button type="primary" @click="handleSearch">查询</el-button>
          <el-button @click="handleReset">重置</el-button>
          <el-button @click="loadAllData">刷新</el-button>
        </div>
        <el-button v-if="isSysAdmin" :loading="exporting" @click="handleExport">导出 Excel</el-button>
      </div>

      <div class="overview-wrap" v-loading="overviewLoading">
        <div class="overview-grid">
          <div class="overview-item">
            <div class="overview-label">请求总数</div>
            <div class="overview-value">{{ formatNumber(tokenOverview?.totalCount) }}</div>
          </div>
          <div class="overview-item">
            <div class="overview-label">成功率</div>
            <div class="overview-value">{{ formatPercent(tokenOverview?.successRate) }}</div>
          </div>
          <div class="overview-item">
            <div class="overview-label">Token 总量</div>
            <div class="overview-value">{{ formatNumber(tokenOverview?.totalTokens) }}</div>
          </div>
          <div class="overview-item">
            <div class="overview-label">成本总额（分 / 元）</div>
            <div class="overview-value overview-value--cost">{{ formatCostMinor(tokenOverview?.totalCost) }}</div>
          </div>
          <div class="overview-item">
            <div class="overview-label">平均 Token/请求</div>
            <div class="overview-value">{{ formatNumber(tokenOverview?.avgTokensPerRequest) }}</div>
          </div>
          <div class="overview-item">
            <div class="overview-label">平均成本/请求（分 / 元）</div>
            <div class="overview-value overview-value--cost">{{ formatCostMinor(tokenOverview?.avgCostPerRequest) }}</div>
          </div>
        </div>

        <div class="overview-panel">
          <div class="panel-title">模型 Token 消耗 Top{{ TOKEN_TOP_N }}</div>
          <el-table :data="modelStats" border size="small">
            <el-table-column prop="dimensionKey" label="模型" min-width="140"/>
            <el-table-column prop="totalTokens" label="Token总量" min-width="120">
              <template #default="scope">{{ formatNumber(scope.row.totalTokens) }}</template>
            </el-table-column>
            <el-table-column prop="totalCost" label="成本总额（分）" min-width="160">
              <template #default="scope">{{ formatCostMinor(scope.row.totalCost) }}</template>
            </el-table-column>
            <el-table-column prop="totalCount" label="请求数" min-width="90">
              <template #default="scope">{{ formatNumber(scope.row.totalCount) }}</template>
            </el-table-column>
            <el-table-column prop="successRate" label="成功率" min-width="90">
              <template #default="scope">{{ formatPercent(scope.row.successRate) }}</template>
            </el-table-column>
          </el-table>
        </div>

        <div class="overview-panel">
          <div class="panel-title">Token 日趋势</div>
          <el-table :data="trendStats" border size="small">
            <el-table-column prop="statDate" label="日期" min-width="120"/>
            <el-table-column prop="totalTokens" label="Token总量" min-width="120">
              <template #default="scope">{{ formatNumber(scope.row.totalTokens) }}</template>
            </el-table-column>
            <el-table-column prop="totalCost" label="成本总额（分）" min-width="160">
              <template #default="scope">{{ formatCostMinor(scope.row.totalCost) }}</template>
            </el-table-column>
            <el-table-column prop="totalCount" label="请求数" min-width="90">
              <template #default="scope">{{ formatNumber(scope.row.totalCount) }}</template>
            </el-table-column>
            <el-table-column prop="successRate" label="成功率" min-width="90">
              <template #default="scope">{{ formatPercent(scope.row.successRate) }}</template>
            </el-table-column>
          </el-table>
        </div>

        <div v-if="isSysAdmin" class="overview-panel">
          <div class="panel-title">租户 Token 消耗 Top{{ TOKEN_TOP_N }}</div>
          <el-table :data="tenantStats" border size="small">
            <el-table-column prop="dimensionKey" label="租户" min-width="140"/>
            <el-table-column prop="totalTokens" label="Token总量" min-width="120">
              <template #default="scope">{{ formatNumber(scope.row.totalTokens) }}</template>
            </el-table-column>
            <el-table-column prop="totalCost" label="成本总额（分）" min-width="160">
              <template #default="scope">{{ formatCostMinor(scope.row.totalCost) }}</template>
            </el-table-column>
            <el-table-column prop="totalCount" label="请求数" min-width="90">
              <template #default="scope">{{ formatNumber(scope.row.totalCount) }}</template>
            </el-table-column>
            <el-table-column prop="successRate" label="成功率" min-width="90">
              <template #default="scope">{{ formatPercent(scope.row.successRate) }}</template>
            </el-table-column>
          </el-table>
        </div>
      </div>

      <el-table :data="logs" border v-loading="loading" empty-text="当前条件下暂无 SQL 执行日志">
        <el-table-column prop="createTime" label="时间" min-width="160"/>
        <el-table-column prop="requestId" label="请求ID" min-width="150" show-overflow-tooltip>
          <template #default="scope">{{ scope.row.requestId || '-' }}</template>
        </el-table-column>
        <el-table-column prop="tenantId" label="租户" min-width="120"/>
        <el-table-column prop="userId" label="用户ID" width="90"/>
        <el-table-column prop="requestSource" label="来源" width="130"/>
        <el-table-column prop="success" label="结果" width="110">
          <template #default="scope">
            <div class="status-cell">
              <el-tag :type="scope.row.success === 1 ? 'success' : 'danger'" size="small">
                {{ scope.row.success === 1 ? '成功' : '失败' }}
              </el-tag>
              <el-tag v-if="scope.row.slow" type="warning" size="small">慢查询</el-tag>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="模型" min-width="150" show-overflow-tooltip>
          <template #default="scope">
            {{ scope.row.modelName || '-' }}{{ scope.row.modelVersion ? ` / ${scope.row.modelVersion}` : '' }}
          </template>
        </el-table-column>
        <el-table-column prop="tokenCount" label="Token" width="100"/>
        <el-table-column label="成本（分）" width="140">
          <template #default="scope">{{ formatCostMinor(scope.row.costAmount) }}</template>
        </el-table-column>
        <el-table-column prop="executeCostMs" label="耗时(ms)" width="100"/>
        <el-table-column prop="resultRows" label="行数" width="80"/>
        <el-table-column prop="question" label="问题" min-width="200" show-overflow-tooltip/>
        <el-table-column prop="errorMessage" label="错误信息" min-width="180" show-overflow-tooltip/>
        <el-table-column label="操作" width="110" fixed="right">
          <template #default="scope">
            <el-button link type="primary" @click="openDetailDrawer(scope.row)">SQL 详情</el-button>
          </template>
        </el-table-column>
      </el-table>

      <div class="pagination">
        <el-pagination
          background
          layout="total, sizes, prev, pager, next"
          :total="total"
          :current-page="page"
          :page-size="size"
          :page-sizes="[10, 20, 50]"
          @size-change="handleSizeChange"
          @current-change="handlePageChange"
        />
      </div>
    </el-card>

    <el-drawer
      v-model="detailDrawerVisible"
      title="SQL 执行详情"
      size="680px"
      destroy-on-close
    >
      <template v-if="activeLog">
        <el-descriptions :column="2" border size="small" class="detail-descriptions">
          <el-descriptions-item label="请求 ID" :span="2">
            <div class="inline-copy">
              <span>{{ activeLog.requestId || '-' }}</span>
              <el-button
                v-if="activeLog.requestId"
                link
                type="primary"
                @click="copyText(activeLog.requestId, '请求ID')"
              >
                复制
              </el-button>
            </div>
          </el-descriptions-item>
          <el-descriptions-item label="租户">{{ activeLog.tenantId || '-' }}</el-descriptions-item>
          <el-descriptions-item label="用户 ID">{{ activeLog.userId ?? '-' }}</el-descriptions-item>
          <el-descriptions-item label="请求来源">{{ activeLog.requestSource || '-' }}</el-descriptions-item>
          <el-descriptions-item label="执行时间">{{ activeLog.createTime || '-' }}</el-descriptions-item>
          <el-descriptions-item label="执行状态">
            <div class="status-cell">
              <el-tag size="small" :type="activeLog.success === 1 ? 'success' : 'danger'">
                {{ activeLog.success === 1 ? '成功' : '失败' }}
              </el-tag>
              <el-tag v-if="activeLog.slow" size="small" type="warning">慢查询</el-tag>
            </div>
          </el-descriptions-item>
          <el-descriptions-item label="耗时 / 行数">
            {{ activeLog.executeCostMs ?? 0 }} ms / {{ activeLog.resultRows ?? 0 }} 行
          </el-descriptions-item>
          <el-descriptions-item label="模型信息" :span="2">
            {{ [activeLog.modelProvider, activeLog.modelName, activeLog.modelVersion].filter(Boolean).join(' / ') || '-' }}
          </el-descriptions-item>
          <el-descriptions-item label="Token 消耗">{{ formatNumber(activeLog.tokenCount) }}</el-descriptions-item>
          <el-descriptions-item label="计费成本">{{ formatCostMinor(activeLog.costAmount) }}</el-descriptions-item>
          <el-descriptions-item label="计费版本">{{ activeLog.billingVersion || '-' }}</el-descriptions-item>
          <el-descriptions-item label="用户评分">
            {{ activeLog.rating != null ? `${activeLog.rating} 分` : '-' }}
          </el-descriptions-item>
          <el-descriptions-item v-if="activeLog.comment" label="用户评价" :span="2">
            {{ activeLog.comment }}
          </el-descriptions-item>
        </el-descriptions>

        <div class="detail-section">
          <div class="detail-section-header">
            <span class="detail-section-title">原始问题</span>
          </div>
          <div class="detail-text-box">{{ activeLog.question || '（无）' }}</div>
        </div>

        <div class="detail-section">
          <div class="detail-section-header">
            <span class="detail-section-title">AI 生成 SQL</span>
            <el-button
              link
              type="primary"
              :disabled="!activeLog.aiSql"
              @click="copyText(activeLog.aiSql, 'AI 生成 SQL')"
            >
              复制 SQL
            </el-button>
          </div>
          <pre class="detail-code-box">{{ activeLog.aiSql || '（未生成）' }}</pre>
        </div>

        <div class="detail-section">
          <div class="detail-section-header">
            <span class="detail-section-title">最终执行 SQL（经租户改写与安全审计）</span>
            <el-button
              link
              type="primary"
              :disabled="!activeLog.executedSql"
              @click="copyText(activeLog.executedSql, '执行 SQL')"
            >
              复制 SQL
            </el-button>
          </div>
          <pre class="detail-code-box">{{ activeLog.executedSql || '（未执行）' }}</pre>
        </div>

        <div v-if="activeLog.errorMessage" class="detail-section">
          <div class="detail-section-header">
            <span class="detail-section-title">错误信息</span>
          </div>
          <div class="detail-error-box">{{ activeLog.errorMessage }}</div>
        </div>
      </template>
    </el-drawer>
  </div>
</template>

<style scoped>
.page {
  padding: 24px;
}

.page-title {
  font-size: 20px;
  font-weight: 600;
  margin-bottom: 6px;
}

.page-desc {
  color: #64748b;
  margin-bottom: 16px;
}

.card {
  border-radius: 12px;
}

.toolbar {
  display: flex;
  justify-content: space-between;
  margin-bottom: 16px;
  flex-wrap: wrap;
  gap: 12px;
}

.filters {
  display: flex;
  gap: 12px;
  flex-wrap: wrap;
  align-items: center;
}

.tenant-scope {
  display: flex;
  align-items: center;
  gap: 6px;
  color: #64748b;
}

.overview-wrap {
  margin-bottom: 16px;
}

.overview-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(180px, 1fr));
  gap: 12px;
  margin-bottom: 12px;
}

.overview-item {
  border: 1px solid #e2e8f0;
  border-radius: 10px;
  padding: 12px;
  background: #f8fafc;
}

.overview-label {
  font-size: 12px;
  color: #64748b;
}

.overview-value {
  font-size: 20px;
  font-weight: 600;
  margin-top: 6px;
}

.overview-value--cost {
  font-size: 16px;
}

.overview-panel {
  margin-bottom: 12px;
}

.panel-title {
  font-size: 14px;
  font-weight: 600;
  margin-bottom: 8px;
}

.status-cell {
  display: flex;
  align-items: center;
  gap: 4px;
  flex-wrap: wrap;
}

.pagination {
  margin-top: 16px;
  display: flex;
  justify-content: flex-end;
}

.detail-descriptions {
  margin-bottom: 16px;
}

.inline-copy {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.detail-section {
  margin-bottom: 16px;
}

.detail-section-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 6px;
}

.detail-section-title {
  font-size: 13px;
  font-weight: 600;
  color: #0f172a;
}

.detail-text-box {
  background: #f8fafc;
  border: 1px solid #e2e8f0;
  border-radius: 8px;
  padding: 10px 12px;
  font-size: 13px;
  color: #1e293b;
  white-space: pre-wrap;
  word-break: break-word;
}

.detail-code-box {
  margin: 0;
  background: #0f172a;
  color: #e2e8f0;
  border-radius: 8px;
  padding: 12px;
  font-size: 12px;
  line-height: 1.6;
  white-space: pre-wrap;
  word-break: break-word;
  max-height: 260px;
  overflow-y: auto;
}

.detail-error-box {
  background: #fef2f2;
  border: 1px solid #fecaca;
  color: #b91c1c;
  border-radius: 8px;
  padding: 10px 12px;
  font-size: 13px;
  white-space: pre-wrap;
  word-break: break-word;
}
</style>
