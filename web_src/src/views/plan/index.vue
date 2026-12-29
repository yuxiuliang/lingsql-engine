<script setup lang="ts">
import {computed, onMounted, reactive, ref, shallowRef} from 'vue';
import {ElMessage, ElMessageBox} from 'element-plus';
import {fetchTenants, TenantView} from '@/api/tenant';
import {
  BillingPlanCreateRequest,
  BillingPlanUpdateRequest,
  BillingPlanView,
  createPlan,
  deletePlan,
  fetchPlans,
  updatePlan
} from '@/api/plan';
import {useAuthStore} from '@/store/auth';

const SERVICE_LEVEL_OPTIONS = [
  {value: 'FREE', label: 'FREE（免费版）'},
  {value: 'BASIC', label: 'BASIC（基础版）'},
  {value: 'PRO', label: 'PRO（专业版）'},
  {value: 'ENTERPRISE', label: 'ENTERPRISE（企业版）'}
];

const TENANT_TYPE_OPTIONS = [
  {value: 'NORMAL', label: 'NORMAL（标准客户）'},
  {value: 'SMB', label: 'SMB（成长企业）'},
  {value: 'VIP', label: 'VIP（VIP 客户）'},
  {value: 'ENTERPRISE', label: 'ENTERPRISE（大型企业）'},
  {value: 'TRIAL', label: 'TRIAL（试用租户）'}
];

const authStore = useAuthStore();
const loading = shallowRef(false);
const tenants = ref<TenantView[]>([]);
const tenantKeyword = shallowRef('');

const planLoading = shallowRef(false);
const planList = ref<BillingPlanView[]>([]);
const planKeyword = shallowRef('');
const planDialogVisible = shallowRef(false);
const planSaving = shallowRef(false);
const editingPlanId = shallowRef<number | null>(null);

const planForm = reactive({
  planCode: '',
  planName: '',
  status: 1,
  serviceLevel: 'PRO',
  tenantType: 'NORMAL',
  defaultQuotaBalance: null as number | null,
  remark: ''
});

const isSysAdmin = computed(() => authStore.isSysAdmin);

const loadTenants = async () => {
  if (!isSysAdmin.value) {
    tenants.value = [];
    return;
  }
  loading.value = true;
  try {
    tenants.value = await fetchTenants();
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '加载套餐数据失败');
  } finally {
    loading.value = false;
  }
};

const loadPlans = async () => {
  planLoading.value = true;
  try {
    planList.value = await fetchPlans();
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '加载套餐失败');
  } finally {
    planLoading.value = false;
  }
};

const filteredTenants = computed(() => {
  const key = tenantKeyword.value.trim().toLowerCase();
  if (!key) {
    return tenants.value;
  }
  return tenants.value.filter((item) => {
    return [item.tenantName, item.tenantId, item.planName, item.serviceLevel]
      .filter(Boolean)
      .some((value) => String(value).toLowerCase().includes(key));
  });
});

const filteredPlans = computed(() => {
  const key = planKeyword.value.trim().toLowerCase();
  if (!key) {
    return planList.value;
  }
  return planList.value.filter((plan) => {
    return [plan.planName, plan.planCode, plan.serviceLevel, plan.tenantType]
      .filter(Boolean)
      .some((value) => String(value).toLowerCase().includes(key));
  });
});

const planSummary = computed(() => {
  const summaryMap = new Map<string, {planName: string; tenantCount: number; activeCount: number; totalBalance: number}>();
  tenants.value.forEach((tenant) => {
    const planName = tenant.planName?.trim() || '未设置';
    const entry = summaryMap.get(planName) || {
      planName,
      tenantCount: 0,
      activeCount: 0,
      totalBalance: 0
    };
    entry.tenantCount += 1;
    if (tenant.status === 1) {
      entry.activeCount += 1;
    }
    entry.totalBalance += tenant.quotaBalance || 0;
    summaryMap.set(planName, entry);
  });
  return Array.from(summaryMap.values()).sort((a, b) => b.tenantCount - a.tenantCount);
});

const totalTenantCount = computed(() => tenants.value.length);
const activeTenantCount = computed(() => tenants.value.filter((tenant) => tenant.status === 1).length);
const planTypeCount = computed(() => planSummary.value.length);
const totalBalance = computed(() => tenants.value.reduce((sum, item) => sum + (item.quotaBalance || 0), 0));

const formatBalance = (value?: number | null) => {
  if (value === undefined || value === null) {
    return '-';
  }
  return `${(value / 100).toFixed(2)} 元（${value.toLocaleString('zh-CN')} 分）`;
};

const normalizeUpperEnum = (value: string) => {
  const trimmed = value.trim().toUpperCase();
  return trimmed || undefined;
};

const resetPlanForm = () => {
  planForm.planCode = '';
  planForm.planName = '';
  planForm.status = 1;
  planForm.serviceLevel = 'PRO';
  planForm.tenantType = 'NORMAL';
  planForm.defaultQuotaBalance = null;
  planForm.remark = '';
};

const handlePlanCreate = () => {
  editingPlanId.value = null;
  resetPlanForm();
  planDialogVisible.value = true;
};

const handlePlanEdit = (row: BillingPlanView) => {
  editingPlanId.value = row.id;
  planForm.planCode = row.planCode || '';
  planForm.planName = row.planName || '';
  planForm.status = row.status ?? 1;
  planForm.serviceLevel = (row.serviceLevel || '').toUpperCase();
  planForm.tenantType = (row.tenantType || '').toUpperCase();
  planForm.defaultQuotaBalance = row.defaultQuotaBalance ?? null;
  planForm.remark = row.remark || '';
  planDialogVisible.value = true;
};

const buildCreatePayload = (): BillingPlanCreateRequest => {
  return {
    planCode: planForm.planCode.trim() || undefined,
    planName: planForm.planName.trim(),
    status: planForm.status,
    serviceLevel: normalizeUpperEnum(planForm.serviceLevel),
    tenantType: normalizeUpperEnum(planForm.tenantType),
    defaultQuotaBalance: planForm.defaultQuotaBalance ?? undefined,
    remark: planForm.remark.trim() || undefined
  };
};

const buildUpdatePayload = (): BillingPlanUpdateRequest => {
  return {
    planCode: planForm.planCode.trim() || undefined,
    planName: planForm.planName.trim() || undefined,
    status: planForm.status,
    serviceLevel: normalizeUpperEnum(planForm.serviceLevel),
    tenantType: normalizeUpperEnum(planForm.tenantType),
    defaultQuotaBalance: planForm.defaultQuotaBalance ?? undefined,
    remark: planForm.remark.trim() || undefined
  };
};

const handlePlanSave = async () => {
  if (!planForm.planName.trim()) {
    ElMessage.warning('请填写套餐名称');
    return;
  }
  planSaving.value = true;
  try {
    if (editingPlanId.value) {
      await updatePlan(editingPlanId.value, buildUpdatePayload());
      ElMessage.success('套餐已更新');
    } else {
      await createPlan(buildCreatePayload());
      ElMessage.success('套餐已创建');
    }
    planDialogVisible.value = false;
    await loadPlans();
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '保存失败');
  } finally {
    planSaving.value = false;
  }
};

const handlePlanDelete = async (row: BillingPlanView) => {
  try {
    await ElMessageBox.confirm(
      `确认删除套餐“${row.planName}”（${row.planCode}）？已绑定该套餐的租户可能触发首问就绪阻断。`,
      '确认删除套餐',
      {type: 'warning', confirmButtonText: '确认删除', cancelButtonText: '取消'}
    );
    await deletePlan(row.id);
    ElMessage.success('套餐已删除');
    await loadPlans();
  } catch (error) {
    if (!isMessageBoxCancel(error)) {
      ElMessage.error(error instanceof Error ? error.message : '删除失败');
    }
  }
};

const resolveExpireState = (expireTime?: string): 'expired' | 'soon' | 'normal' | 'unknown' => {
  if (!expireTime) {
    return 'unknown';
  }
  const parsed = new Date(expireTime);
  if (Number.isNaN(parsed.getTime())) {
    return 'unknown';
  }
  const now = new Date();
  const diffMs = parsed.getTime() - now.getTime();
  if (diffMs < 0) {
    return 'expired';
  }
  const diffDays = diffMs / (1000 * 60 * 60 * 24);
  return diffDays <= 7 ? 'soon' : 'normal';
};

const resolveStatusText = (status?: number) => {
  return status === 1 ? '启用' : '停用';
};

const resolveStatusType = (status?: number) => {
  return status === 1 ? 'success' : 'info';
};

const isMessageBoxCancel = (error: unknown) => {
  return error === 'cancel' || error === 'close';
};

onMounted(() => {
  void loadPlans();
  void loadTenants();
});
</script>

<template>
  <div class="page">
    <div class="page-title">套餐管理</div>
    <div class="page-desc">维护计费套餐的服务等级、租户类型与默认余额（单位：分，100 分 = 1.00 元），并查看租户分布。</div>

    <el-card class="card" shadow="never">
      <div class="section-title">套餐配置</div>
      <div class="toolbar">
        <el-input v-model="planKeyword" placeholder="搜索套餐名称/编码/等级" clearable style="width: 240px"/>
        <div class="toolbar-actions">
          <el-button type="primary" :disabled="!isSysAdmin" @click="handlePlanCreate">新增套餐</el-button>
          <el-button :loading="planLoading" @click="loadPlans">刷新</el-button>
        </div>
        <div class="toolbar-tip" v-if="!isSysAdmin">仅系统管理员可管理套餐。</div>
      </div>
      <el-table :data="filteredPlans" border v-loading="planLoading" empty-text="暂无套餐配置">
        <el-table-column prop="planCode" label="套餐编码" min-width="150"/>
        <el-table-column prop="planName" label="套餐名称" min-width="150"/>
        <el-table-column prop="serviceLevel" label="服务等级" width="120"/>
        <el-table-column prop="tenantType" label="租户类型" width="120"/>
        <el-table-column label="默认余额（分）" min-width="180">
          <template #default="scope">
            {{ formatBalance(scope.row.defaultQuotaBalance) }}
          </template>
        </el-table-column>
        <el-table-column prop="status" label="状态" width="90">
          <template #default="scope">
            <el-tag :type="resolveStatusType(scope.row.status)">
              {{ resolveStatusText(scope.row.status) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="remark" label="备注" min-width="160" show-overflow-tooltip/>
        <el-table-column label="操作" width="160" fixed="right">
          <template #default="scope">
            <el-button size="small" :disabled="!isSysAdmin" @click="handlePlanEdit(scope.row)">编辑</el-button>
            <el-button size="small" type="danger" :disabled="!isSysAdmin" @click="handlePlanDelete(scope.row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <template v-if="isSysAdmin">
      <el-card class="card" shadow="never">
        <div class="toolbar">
          <el-input v-model="tenantKeyword" placeholder="搜索租户/套餐/等级" clearable style="width: 240px"/>
          <el-button :loading="loading" @click="loadTenants">刷新</el-button>
        </div>
        <div class="summary-grid">
          <div class="summary-card">
            <div class="summary-label">租户总数</div>
            <div class="summary-value">{{ totalTenantCount }}</div>
          </div>
          <div class="summary-card">
            <div class="summary-label">启用租户</div>
            <div class="summary-value">{{ activeTenantCount }}</div>
          </div>
          <div class="summary-card">
            <div class="summary-label">套餐类型数</div>
            <div class="summary-value">{{ planTypeCount }}</div>
          </div>
          <div class="summary-card">
            <div class="summary-label">余额合计（分）</div>
            <div class="summary-value summary-value--balance">{{ formatBalance(totalBalance) }}</div>
          </div>
        </div>
      </el-card>

      <el-card class="card" shadow="never">
        <div class="section-title">套餐分布</div>
        <el-table :data="planSummary" border v-loading="loading" empty-text="暂无租户套餐分布">
          <el-table-column prop="planName" label="套餐" min-width="160"/>
          <el-table-column prop="tenantCount" label="租户数" min-width="120"/>
          <el-table-column prop="activeCount" label="启用租户" min-width="120"/>
          <el-table-column label="余额合计（分）" min-width="180">
            <template #default="scope">{{ formatBalance(scope.row.totalBalance) }}</template>
          </el-table-column>
        </el-table>
      </el-card>

      <el-card class="card" shadow="never">
        <div class="section-title">租户清单</div>
        <el-table :data="filteredTenants" border v-loading="loading" empty-text="暂无匹配租户">
          <el-table-column prop="tenantName" label="租户名称" min-width="160"/>
          <el-table-column prop="tenantId" label="租户ID" min-width="160"/>
          <el-table-column prop="planName" label="套餐" min-width="120"/>
          <el-table-column prop="serviceLevel" label="服务等级" width="120"/>
          <el-table-column label="余额（分）" min-width="180">
            <template #default="scope">{{ formatBalance(scope.row.quotaBalance) }}</template>
          </el-table-column>
          <el-table-column prop="expireTime" label="到期时间" min-width="210">
            <template #default="scope">
              <span v-if="!scope.row.expireTime">-</span>
              <div v-else-if="resolveExpireState(scope.row.expireTime) === 'expired'" class="expire-cell">
                <el-tag type="danger" size="small">已过期</el-tag>
                <span>{{ scope.row.expireTime }}</span>
              </div>
              <div v-else-if="resolveExpireState(scope.row.expireTime) === 'soon'" class="expire-cell">
                <el-tag type="warning" size="small">即将到期</el-tag>
                <span>{{ scope.row.expireTime }}</span>
              </div>
              <span v-else>{{ scope.row.expireTime }}</span>
            </template>
          </el-table-column>
          <el-table-column prop="status" label="状态" width="90">
            <template #default="scope">
              <el-tag :type="scope.row.status === 1 ? 'success' : 'info'">
                {{ scope.row.status === 1 ? '启用' : '停用' }}
              </el-tag>
            </template>
          </el-table-column>
        </el-table>
      </el-card>
    </template>

    <el-dialog v-model="planDialogVisible" :title="editingPlanId ? '编辑套餐' : '新增套餐'" width="640px" :close-on-click-modal="false">
      <el-form label-width="128px">
        <el-form-item label="套餐名称" required>
          <el-input v-model="planForm.planName" placeholder="请输入套餐名称"/>
        </el-form-item>
        <el-form-item label="套餐编码">
          <el-input v-model="planForm.planCode" placeholder="留空自动生成"/>
        </el-form-item>
        <el-form-item label="服务等级">
          <el-select
            v-model="planForm.serviceLevel"
            filterable
            allow-create
            default-first-option
            clearable
            placeholder="请选择服务等级"
            style="width: 100%"
          >
            <el-option
              v-for="item in SERVICE_LEVEL_OPTIONS"
              :key="item.value"
              :label="item.label"
              :value="item.value"
            />
          </el-select>
          <div class="form-tip">自动转为大写并与计费策略中的 serviceLevelLimit 键名对齐。</div>
        </el-form-item>
        <el-form-item label="租户类型">
          <el-select
            v-model="planForm.tenantType"
            filterable
            allow-create
            default-first-option
            clearable
            placeholder="请选择租户类型"
            style="width: 100%"
          >
            <el-option
              v-for="item in TENANT_TYPE_OPTIONS"
              :key="item.value"
              :label="item.label"
              :value="item.value"
            />
          </el-select>
          <div class="form-tip">自动转为大写并与计费策略中的 tenantTypeWeight 键名对齐。</div>
        </el-form-item>
        <el-form-item label="默认余额（分）">
          <el-input-number v-model="planForm.defaultQuotaBalance" :min="0" :step="1000" style="width: 100%"/>
          <div class="form-tip">单位：分（100 分 = 1.00 元）。READY 开户要求套餐启用且默认余额大于 0。</div>
        </el-form-item>
        <el-form-item label="状态">
          <el-select v-model="planForm.status" style="width: 100%">
            <el-option label="启用" :value="1"/>
            <el-option label="停用" :value="0"/>
          </el-select>
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="planForm.remark" type="textarea" :rows="2" placeholder="备注说明"/>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="planDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="planSaving" @click="handlePlanSave">保存</el-button>
      </template>
    </el-dialog>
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
  margin-bottom: 16px;
}

.toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 16px;
  gap: 12px;
  flex-wrap: wrap;
}

.toolbar-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.toolbar-tip,
.form-tip {
  color: #64748b;
  font-size: 12px;
  margin-top: 4px;
}

.summary-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(180px, 1fr));
  gap: 16px;
}

.summary-card {
  background: #f8fafc;
  border-radius: 12px;
  padding: 16px;
}

.summary-label {
  color: #64748b;
  font-size: 13px;
}

.summary-value {
  font-size: 22px;
  font-weight: 600;
  margin-top: 6px;
}

.summary-value--balance {
  font-size: 16px;
}

.section-title {
  font-size: 16px;
  font-weight: 600;
  margin-bottom: 12px;
}

.expire-cell {
  display: flex;
  align-items: center;
  gap: 6px;
}
</style>
