<script setup lang="ts">
import {computed} from 'vue';
import type {TenantView} from '@/api/tenant';
import type {TenantFirstQuestionReadinessView} from '@/api/tenant-readiness';
import TenantFirstQuestionReadinessSummary from '@/views/model/components/TenantFirstQuestionReadinessSummary.vue';

interface Props {
  modelValue: boolean;
  tenant: TenantView | null;
  readiness?: TenantFirstQuestionReadinessView;
  loading: boolean;
}

const props = defineProps<Props>();
const emit = defineEmits<{
  'update:modelValue': [value: boolean];
  refresh: [];
}>();

const visible = computed({
  get: () => props.modelValue,
  set: (value: boolean) => emit('update:modelValue', value)
});

const dialogTitle = computed(() => {
  if (!props.tenant) {
    return '租户首问五项就绪检查';
  }
  return `首问五项就绪 - ${props.tenant.tenantName}（${props.tenant.tenantId}）`;
});

const handleNavigate = () => {
  visible.value = false;
};
</script>

<template>
  <el-dialog
    v-model="visible"
    :title="dialogTitle"
    width="680px"
    :close-on-click-modal="false"
  >
    <div v-loading="loading" class="readiness-dialog-body">
      <TenantFirstQuestionReadinessSummary
        :readiness="readiness"
        :loading="loading"
        @navigate="handleNavigate"
      />
      <el-empty
        v-if="!loading && !readiness"
        description="暂未获取到该租户的首问就绪状态，请点击刷新重试"
      />
    </div>
    <template #footer>
      <el-button :loading="loading" @click="emit('refresh')">刷新检查</el-button>
      <el-button type="primary" @click="visible = false">关闭</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.readiness-dialog-body {
  min-height: 120px;
}
</style>
