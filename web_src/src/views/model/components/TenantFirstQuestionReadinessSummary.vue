<script setup lang="ts">
import {computed} from 'vue';
import {useRoute, useRouter} from 'vue-router';
import {CircleCheck, WarningFilled} from '@element-plus/icons-vue';
import type {TenantFirstQuestionReadinessView, TenantReadinessCheckView} from '@/api/tenant-readiness';
import {useAuthStore} from '@/store/auth';

export interface ReadinessFixTarget {
  code: string;
  path: string;
  label: string;
  query?: Record<string, string>;
}

interface Props {
  readiness?: TenantFirstQuestionReadinessView;
  loading?: boolean;
  showActions?: boolean;
}

const props = withDefaults(defineProps<Props>(), {
  loading: false,
  showActions: true
});

const emit = defineEmits<{
  navigate: [target: ReadinessFixTarget];
}>();

const router = useRouter();
const route = useRoute();
const authStore = useAuthStore();

/**
 * 按阻断检查项推导对应的管理端修复入口。
 *
 * @param check 就绪检查项
 * @return 修复目标
 */
const resolveFixTarget = (check: TenantReadinessCheckView): ReadinessFixTarget => {
  const reason = check.failureReason || '';
  switch (check.code) {
    case 'TENANT_ACTIVE':
      return {code: check.code, path: '/tenant', label: '去租户管理'};
    case 'TENANT_ADMIN_LOGIN':
      if (reason.includes('权限')) {
        return {code: check.code, path: '/permission', label: '去配权限池'};
      }
      return {code: check.code, path: '/user', label: '去用户管理'};
    case 'BILLING_AVAILABLE':
      if (reason.includes('套餐')) {
        return {code: check.code, path: '/plan', label: '去套餐管理'};
      }
      return {code: check.code, path: '/billing', label: '去计费规则'};
    case 'DATASOURCE_SCHEMA_READY':
      if (reason.includes('Schema') || reason.includes('同步') || reason.includes('刷新')) {
        return {code: check.code, path: '/metadata', label: '去同步 Schema'};
      }
      return {code: check.code, path: '/datasource', label: '去配数据源'};
    case 'MODEL_ROUTE_READY':
      if (reason.includes('验证') || reason.includes('探测')) {
        return {code: check.code, path: '/model', query: {tab: 'health'}, label: '去验证模型'};
      }
      return {code: check.code, path: '/model', query: {tab: 'routes'}, label: '去授权模型'};
    default:
      return {code: check.code, path: '/tenant', label: '去处理'};
  }
};

const failedChecks = computed(() => {
  return (props.readiness?.checks ?? [])
    .filter((item) => !item.passed)
    .map((check) => ({
      check,
      target: resolveFixTarget(check)
    }));
});

const handleFixClick = async (target: ReadinessFixTarget) => {
  if (props.readiness?.tenantId) {
    authStore.setActiveTenant(props.readiness.tenantId, props.readiness.tenantName ?? '');
  }
  emit('navigate', target);
  const samePath = route.path === target.path;
  const targetTab = target.query?.tab;
  const currentTab = typeof route.query.tab === 'string' ? route.query.tab : undefined;
  if (samePath && targetTab === currentTab) {
    return;
  }
  await router.push({
    path: target.path,
    query: target.query
  });
};
</script>

<template>
  <div v-if="readiness" class="readiness-summary" v-loading="loading">
    <div class="readiness-summary__heading">
      <div class="readiness-summary__title">
        <span>首问五项就绪</span>
        <span v-if="readiness.tenantName || readiness.tenantId" class="readiness-summary__tenant">
          {{ readiness.tenantName ? `${readiness.tenantName}（${readiness.tenantId}）` : readiness.tenantId }}
        </span>
      </div>
      <el-tag :type="readiness.ready ? 'success' : 'danger'" size="small">
        {{ readiness.ready ? '可以问数' : `存在 ${failedChecks.length} 项阻断` }}
      </el-tag>
    </div>

    <div class="readiness-summary__checks">
      <div
        v-for="check in readiness.checks"
        :key="check.code"
        class="readiness-summary__check"
        :class="{'is-passed': check.passed}"
      >
        <el-icon><component :is="check.passed ? CircleCheck : WarningFilled"/></el-icon>
        <span>{{ check.name }}</span>
      </div>
    </div>

    <div v-if="failedChecks.length" class="readiness-summary__blockers">
      <div
        v-for="item in failedChecks"
        :key="item.check.code"
        class="readiness-summary__blocker"
      >
        <div class="readiness-summary__blocker-info">
          <span class="readiness-summary__blocker-name">{{ item.check.name }}：</span>
          <span class="readiness-summary__blocker-reason">{{ item.check.failureReason || '尚未满足首问条件' }}</span>
        </div>
        <el-button
          v-if="showActions"
          link
          type="primary"
          size="small"
          @click="handleFixClick(item.target)"
        >
          {{ item.target.label }}
        </el-button>
      </div>
    </div>
  </div>
</template>

<style scoped>
.readiness-summary {
  padding: 12px 14px;
  margin-bottom: 12px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: var(--el-border-radius-base);
  background: var(--el-fill-color-extra-light);
}

.readiness-summary__heading,
.readiness-summary__title,
.readiness-summary__checks,
.readiness-summary__check {
  display: flex;
  align-items: center;
}

.readiness-summary__heading {
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 10px;
  color: var(--el-text-color-primary);
  font-weight: 600;
}

.readiness-summary__title {
  gap: 8px;
  flex-wrap: wrap;
}

.readiness-summary__tenant {
  font-size: 12px;
  font-weight: 400;
  color: var(--el-text-color-secondary);
}

.readiness-summary__checks {
  flex-wrap: wrap;
  gap: 8px 16px;
}

.readiness-summary__check {
  gap: 5px;
  color: var(--el-color-danger);
  font-size: 13px;
}

.readiness-summary__check.is-passed {
  color: var(--el-color-success);
}

.readiness-summary__blockers {
  margin-top: 10px;
  padding-top: 10px;
  border-top: 1px dashed var(--el-border-color-lighter);
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.readiness-summary__blocker {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  font-size: 12px;
  line-height: 1.5;
}

.readiness-summary__blocker-info {
  color: var(--el-text-color-regular);
  word-break: break-word;
}

.readiness-summary__blocker-name {
  color: var(--el-color-danger);
  font-weight: 600;
}

.readiness-summary__blocker-reason {
  color: var(--el-text-color-regular);
}
</style>
