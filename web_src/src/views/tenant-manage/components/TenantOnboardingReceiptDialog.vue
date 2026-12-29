<script setup lang="ts">
import {computed} from 'vue';
import type {TenantProvisioningReceipt} from '@/api/tenant';
import type {TenantFirstQuestionReadinessView} from '@/api/tenant-readiness';
import TenantFirstQuestionReadinessSummary from '@/views/model/components/TenantFirstQuestionReadinessSummary.vue';

interface Props {
  modelValue: boolean;
  receipt: TenantProvisioningReceipt | null;
  readiness?: TenantFirstQuestionReadinessView;
  readinessLoading: boolean;
}

const props = defineProps<Props>();
const emit = defineEmits<{
  'update:modelValue': [value: boolean];
  refreshReadiness: [];
}>();

const visible = computed({
  get: () => props.modelValue,
  set: (value: boolean) => emit('update:modelValue', value)
});

const formatBalance = (value?: number | null) => {
  if (value === undefined || value === null) {
    return '-';
  }
  return `${(value / 100).toFixed(2)} 元（${value.toLocaleString('zh-CN')} 分）`;
};

const handleNavigate = () => {
  visible.value = false;
};
</script>

<template>
  <el-dialog
    v-model="visible"
    title="租户 READY 开户回执与首问就绪"
    width="720px"
    :close-on-click-modal="false"
  >
    <template v-if="receipt">
      <el-alert
        type="success"
        :closable="false"
        show-icon
        class="receipt-alert"
        :title="`租户「${receipt.tenantName}」（${receipt.tenantId}）已完成 READY 开户`"
        description="下方已同步加载首问五项就绪检查，请按阻断项一键完成 Schema 同步与模型授权即可开始首次问数。"
      />

      <el-descriptions :column="2" border size="small" class="receipt-descriptions">
        <el-descriptions-item label="租户标识">{{ receipt.tenantId }}</el-descriptions-item>
        <el-descriptions-item label="租户名称">{{ receipt.tenantName }}</el-descriptions-item>
        <el-descriptions-item label="初始管理员">{{ receipt.adminUsername }}</el-descriptions-item>
        <el-descriptions-item label="绑定套餐">{{ receipt.planName }}</el-descriptions-item>
        <el-descriptions-item label="初始余额">{{ formatBalance(receipt.openingBalance) }}</el-descriptions-item>
        <el-descriptions-item label="隔离模式">
          <el-tag :type="receipt.isolationMode === 'LOGICAL' ? 'warning' : 'success'" size="small">
            {{ receipt.isolationMode === 'LOGICAL' ? '逻辑隔离' : '物理隔离' }}
          </el-tag>
        </el-descriptions-item>
        <el-descriptions-item label="开户预检" :span="2">
          <div class="receipt-tags">
            <el-tag :type="receipt.loginReady ? 'success' : 'danger'" size="small">
              {{ receipt.loginReady ? '管理员登录就绪' : '管理员未就绪' }}
            </el-tag>
            <el-tag :type="receipt.billingReady ? 'success' : 'danger'" size="small">
              {{ receipt.billingReady ? '套餐计费就绪' : '计费未就绪' }}
            </el-tag>
            <el-tag :type="receipt.dataSourceConnectionVerified ? 'success' : 'danger'" size="small">
              {{ receipt.dataSourceConnectionVerified ? '数据源连通已验' : '数据源连通未验' }}
            </el-tag>
            <el-tag :type="receipt.dataSourceReadOnlyVerified ? 'success' : 'danger'" size="small">
              {{ receipt.dataSourceReadOnlyVerified ? '只读权限已验' : '只读权限未验' }}
            </el-tag>
          </div>
        </el-descriptions-item>
      </el-descriptions>

      <TenantFirstQuestionReadinessSummary
        :readiness="readiness"
        :loading="readinessLoading"
        @navigate="handleNavigate"
      />
      <div v-if="!readiness && !readinessLoading" class="empty-readiness">
        暂未拉取到首问就绪检查结果，可点击下方“刷新就绪状态”重试。
      </div>
    </template>

    <template #footer>
      <el-button :loading="readinessLoading" @click="emit('refreshReadiness')">刷新就绪状态</el-button>
      <el-button type="primary" @click="visible = false">完成并关闭</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.receipt-alert {
  margin-bottom: 14px;
}

.receipt-descriptions {
  margin-bottom: 14px;
}

.receipt-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.empty-readiness {
  font-size: 13px;
  color: #64748b;
  padding: 8px 0;
}
</style>
