<script setup lang="ts">
import {computed, onMounted, ref, shallowRef, watch} from 'vue';
import {useRouter} from 'vue-router';
import {ElMessage} from 'element-plus';
import {fetchProfitDashboard, ProfitDashboardView} from '@/api/dashboard';
import {useAuthStore} from '@/store/auth';
import {toCustomerFacingError} from '@/utils/customer-facing-error';

const DAY_PRESETS = [
  {label: '近 7 天', value: 7},
  {label: '近 30 天', value: 30},
  {label: '近 90 天', value: 90}
];

const integerFormatter = new Intl.NumberFormat('zh-CN', {
  maximumFractionDigits: 0
});

const yuanFormatter = new Intl.NumberFormat('zh-CN', {
  minimumFractionDigits: 2,
  maximumFractionDigits: 2
});

const router = useRouter();
const authStore = useAuthStore();
const days = shallowRef(30);
const loading = shallowRef(false);
const dashboard = ref<ProfitDashboardView | null>(null);

const effectiveTenantId = computed(() => (authStore.isSysAdmin ? authStore.activeTenantId : authStore.tenantId));
const canViewSqlLog = computed(() => authStore.hasPermission('ADMIN:SQLLOG:READ'));

/**
 * 加载仪表盘数据。
 *
 * @author 余炘洋
 * @date 2026-01-27
 */
const loadDashboard = async () => {
  loading.value = true;
  try {
    const safeDays = Math.min(365, Math.max(1, Math.round(days.value || 30)));
    days.value = safeDays;
    dashboard.value = await fetchProfitDashboard(safeDays);
  } catch (error) {
    ElMessage.error(toCustomerFacingError(error instanceof Error ? error.message : '加载仪表盘失败'));
  } finally {
    loading.value = false;
  }
};

const topQuestions = computed(() => dashboard.value?.topQuestions || []);
const accuracyTrend = computed(() => dashboard.value?.accuracyTrend || []);
const tokenCostStats = computed(() => dashboard.value?.tokenCostStats || []);

const totalQuestionCount = computed(() => {
  return topQuestions.value.reduce((sum, item) => sum + (Number(item.totalCount) || 0), 0);
});

/**
 * 模型成本总计（后端口径为整数“分”，以整数累计避免浮点精度漂移）。
 */
const totalTokenCostCents = computed(() => {
  return tokenCostStats.value.reduce((sum, item) => sum + Math.round(Number(item.totalCost) || 0), 0);
});

/**
 * 按评价总数加权计算平均准确率，替代晦涩的“趋势样本数”。
 */
const averageAccuracySummary = computed(() => {
  const totalEvaluated = accuracyTrend.value.reduce((sum, item) => sum + (Number(item.totalCount) || 0), 0);
  const totalPositive = accuracyTrend.value.reduce((sum, item) => sum + (Number(item.positiveCount) || 0), 0);
  if (totalEvaluated <= 0) {
    return {
      display: '--',
      caption: '暂无评价记录'
    };
  }
  const rate = (totalPositive * 100) / totalEvaluated;
  return {
    display: `${rate.toFixed(1)}%`,
    caption: `共 ${accuracyTrend.value.length} 天 / ${formatInteger(totalEvaluated)} 条评价`
  };
});

const formatInteger = (value?: number | null): string => {
  if (value === null || value === undefined || !Number.isFinite(Number(value))) {
    return '0';
  }
  return integerFormatter.format(Math.round(Number(value)));
};

const formatCostYuan = (cents?: number | null): string => {
  if (cents === null || cents === undefined || !Number.isFinite(Number(cents))) {
    return '¥0.00';
  }
  return `¥${yuanFormatter.format(Math.round(Number(cents)) / 100)}`;
};

const formatCostCell = (cents?: number | null): string => {
  const safeCents = Number.isFinite(Number(cents)) ? Math.round(Number(cents)) : 0;
  return `${formatCostYuan(safeCents)}（${formatInteger(safeCents)} 分）`;
};

const formatAccuracy = (value?: number | null): string => {
  if (value === null || value === undefined || !Number.isFinite(Number(value))) {
    return '0.0%';
  }
  return `${Number(value).toFixed(1)}%`;
};

const selectPresetDays = (presetDays: number) => {
  if (days.value === presetDays) {
    return;
  }
  days.value = presetDays;
  loadDashboard();
};

const handleDaysChange = (value: number | undefined) => {
  if (typeof value !== 'number' || !Number.isFinite(value)) {
    return;
  }
  loadDashboard();
};

/**
 * 跳转到 SQL 日志详情。
 *
 * @param question 问题内容
 * @author 余炘洋
 * @date 2026-01-27
 */
const handleTopQuestionClick = (question?: string) => {
  if (!canViewSqlLog.value) {
    ElMessage.warning('当前账号无 SQL 日志查看权限');
    return;
  }
  if (!question || !question.trim()) {
    ElMessage.warning('问题内容为空，无法跳转');
    return;
  }
  router.push({path: '/sql-log', query: {question}});
};

watch(effectiveTenantId, (nextTenantId, previousTenantId) => {
  if (nextTenantId !== previousTenantId) {
    loadDashboard();
  }
});

onMounted(loadDashboard);
</script>

<template>
  <div class="page">
    <div class="header-block">
      <div class="page-title">仪表盘</div>
      <div class="page-desc">概览租户活跃度、模型成本（元 / 分）与问答质量趋势。</div>
    </div>

    <el-card class="card" shadow="never">
      <div class="toolbar">
        <div class="toolbar-left">
          <span class="toolbar-label">统计周期</span>
          <div class="preset-group">
            <el-button
              v-for="preset in DAY_PRESETS"
              :key="preset.value"
              size="small"
              :type="days === preset.value ? 'primary' : 'default'"
              plain
              @click="selectPresetDays(preset.value)"
            >
              {{ preset.label }}
            </el-button>
          </div>
          <el-input-number
            v-model="days"
            :min="1"
            :max="365"
            :step="1"
            size="small"
            @change="handleDaysChange"
          />
          <span class="toolbar-unit">天</span>
        </div>
        <el-button type="primary" :loading="loading" @click="loadDashboard">刷新</el-button>
      </div>

      <div class="summary-grid">
        <div class="summary-card">
          <div class="summary-label">活跃租户</div>
          <div class="summary-value">{{ formatInteger(dashboard?.activeTenantCount ?? 0) }}</div>
          <div class="summary-sub">当前正常服务中的租户</div>
        </div>
        <div class="summary-card">
          <div class="summary-label">Top 10 问答次数</div>
          <div class="summary-value">{{ formatInteger(totalQuestionCount) }}</div>
          <div class="summary-sub">高频问题累计调用次数</div>
        </div>
        <div class="summary-card">
          <div class="summary-label">模型成本汇总</div>
          <div class="summary-value">{{ formatCostYuan(totalTokenCostCents) }}</div>
          <div class="summary-sub">折合 {{ formatInteger(totalTokenCostCents) }} 分</div>
        </div>
        <div class="summary-card">
          <div class="summary-label">平均准确率</div>
          <div class="summary-value">{{ averageAccuracySummary.display }}</div>
          <div class="summary-sub">{{ averageAccuracySummary.caption }}</div>
        </div>
      </div>
    </el-card>

    <el-card class="card" shadow="never">
      <div class="section-title">准确率趋势</div>
      <div class="table-wrap">
        <el-table :data="accuracyTrend" border v-loading="loading">
          <el-table-column prop="date" label="日期" min-width="140"/>
          <el-table-column prop="accuracy" label="准确率" min-width="120">
            <template #default="scope">{{ formatAccuracy(scope.row.accuracy) }}</template>
          </el-table-column>
          <el-table-column prop="positiveCount" label="好评数" min-width="120">
            <template #default="scope">{{ formatInteger(scope.row.positiveCount) }}</template>
          </el-table-column>
          <el-table-column prop="totalCount" label="评价总数" min-width="120">
            <template #default="scope">{{ formatInteger(scope.row.totalCount) }}</template>
          </el-table-column>
        </el-table>
      </div>
    </el-card>

    <el-card class="card" shadow="never">
      <div class="section-title">Top 问题消耗</div>
      <div class="table-wrap">
        <el-table :data="topQuestions" border v-loading="loading">
          <el-table-column prop="question" label="问题" min-width="240" show-overflow-tooltip/>
          <el-table-column prop="totalTokens" label="Token 总量" min-width="130">
            <template #default="scope">{{ formatInteger(scope.row.totalTokens) }}</template>
          </el-table-column>
          <el-table-column prop="totalCost" label="成本（元 / 分）" min-width="160">
            <template #default="scope">{{ formatCostCell(scope.row.totalCost) }}</template>
          </el-table-column>
          <el-table-column prop="totalCount" label="调用次数" min-width="110">
            <template #default="scope">{{ formatInteger(scope.row.totalCount) }}</template>
          </el-table-column>
          <el-table-column v-if="canViewSqlLog" label="穿透" width="120">
            <template #default="scope">
              <el-button size="small" @click="handleTopQuestionClick(scope.row.question)">查看日志</el-button>
            </template>
          </el-table-column>
        </el-table>
      </div>
    </el-card>

    <el-card class="card" shadow="never">
      <div class="section-title">模型成本分布</div>
      <div class="table-wrap">
        <el-table :data="tokenCostStats" border v-loading="loading">
          <el-table-column prop="modelName" label="模型" min-width="160"/>
          <el-table-column prop="totalTokens" label="Token 总量" min-width="130">
            <template #default="scope">{{ formatInteger(scope.row.totalTokens) }}</template>
          </el-table-column>
          <el-table-column prop="totalCost" label="成本（元 / 分）" min-width="160">
            <template #default="scope">{{ formatCostCell(scope.row.totalCost) }}</template>
          </el-table-column>
          <el-table-column prop="totalCount" label="调用次数" min-width="110">
            <template #default="scope">{{ formatInteger(scope.row.totalCount) }}</template>
          </el-table-column>
        </el-table>
      </div>
    </el-card>
  </div>
</template>

<style scoped>
.page {
  padding: 6px;
}

.header-block {
  margin-bottom: 12px;
}

.page-title {
  font-size: 20px;
  font-weight: 600;
  margin-bottom: 6px;
}

.page-desc {
  color: #64748b;
  margin-top: 4px;
  font-size: 13px;
}

.card {
  border-radius: 14px;
  margin-bottom: 16px;
  border: 1px solid #e2e8f0;
  box-shadow: 0 8px 24px rgba(15, 23, 42, 0.05);
}

.toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 16px;
  gap: 12px;
  flex-wrap: wrap;
}

.toolbar-left {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.toolbar-label,
.toolbar-unit {
  font-size: 13px;
  color: #475569;
}

.preset-group {
  display: flex;
  align-items: center;
  gap: 6px;
}

.summary-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(180px, 1fr));
  gap: 16px;
}

.summary-card {
  background: linear-gradient(180deg, #f8fafc 0%, #eff6ff 100%);
  border-radius: 12px;
  padding: 16px;
  border: 1px solid #e2e8f0;
}

.summary-label {
  color: #475569;
  font-size: 13px;
}

.summary-value {
  font-size: 22px;
  font-weight: 700;
  color: #0f172a;
  margin-top: 6px;
}

.summary-sub {
  margin-top: 4px;
  font-size: 12px;
  color: #64748b;
}

.section-title {
  font-size: 16px;
  font-weight: 600;
  margin-bottom: 12px;
  color: #0f172a;
}

.table-wrap {
  overflow-x: auto;
}

.table-wrap :deep(.el-table) {
  min-width: 620px;
}

@media (max-width: 900px) {
  .summary-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 10px;
  }

  .summary-card {
    padding: 12px;
  }

  .summary-value {
    font-size: 20px;
  }

  .toolbar-left {
    width: 100%;
  }

  .toolbar-left :deep(.el-input-number) {
    max-width: 150px;
  }
}

@media (max-width: 640px) {
  .summary-grid {
    grid-template-columns: 1fr;
  }

  .section-title {
    font-size: 15px;
  }
}
</style>
