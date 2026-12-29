<script setup lang="ts">
import {computed, onMounted, reactive, ref, shallowRef, watch} from 'vue';
import {useRoute} from 'vue-router';
import {ElMessage, ElMessageBox} from 'element-plus';
import {fetchTenants, type TenantView} from '@/api/tenant';
import {useAuthStore} from '@/store/auth';
import {
  activateBillingPolicy,
  BillingCommercialReadinessView,
  BillingPolicyVersion,
  BillingPolicyVersionRequest,
  BillingReconcileLogView,
  BillingUnknownInvocation,
  createBillingPolicy,
  fetchBillingOverride,
  fetchBillingOverrides,
  fetchBillingPolicies,
  fetchBillingReadinessSnapshot,
  fetchBillingReconcileLogs,
  fetchUnknownInvocations,
  fetchVendorBills,
  importVendorBills,
  resolveBillingReconcileLog,
  resolveUnknownInvocation,
  TenantBillingOverride,
  TenantBillingOverrideRequest,
  updateBillingPolicy,
  upsertBillingOverride,
  VendorBillEvent,
  VendorBillImportReport
} from '@/api/billing';

type BillingTabName = 'policies' | 'overrides' | 'vendor-bills' | 'unknown' | 'reconcile';

const route = useRoute();
const authStore = useAuthStore();
const activeTab = shallowRef<BillingTabName>('policies');
const loadedTabs = reactive<Record<BillingTabName, boolean>>({
  policies: false,
  overrides: false,
  'vendor-bills': false,
  unknown: false,
  reconcile: false
});

const tenantOptions = ref<TenantView[]>([]);
const tenantLoading = shallowRef(false);

const policyList = ref<BillingPolicyVersion[]>([]);
const policyLoading = shallowRef(false);
const policyDialogVisible = shallowRef(false);
const policySaving = shallowRef(false);
const editingPolicyId = shallowRef<number | null>(null);

const policyForm = reactive({
  versionCode: '',
  status: 1,
  effectiveTime: '',
  defaultUnitCost: null as number | null,
  defaultDailyLimit: null as number | null,
  defaultDailyTokenLimit: null as number | null,
  defaultTenantWeight: null as number | null,
  modelUnitCostText: '',
  serviceLevelLimitText: '',
  tenantTypeWeightText: '',
  description: ''
});

const overrideList = ref<TenantBillingOverride[]>([]);
const overrideLoading = shallowRef(false);
const overrideDialogVisible = shallowRef(false);
const overrideSaving = shallowRef(false);
const overrideKeyword = shallowRef('');
const editingOverride = shallowRef(false);

const overrideForm = reactive({
  tenantId: '',
  priceMultiplier: null as number | null,
  status: 1,
  remark: ''
});

const VENDOR_BILL_MATCH_STATE_OPTIONS = [
  {value: 'NO_REFERENCE', label: '无请求标识'},
  {value: 'NOT_FOUND', label: '未找到调用'},
  {value: 'PENDING', label: '调用待终态'},
  {value: 'UNKNOWN', label: '调用 UNKNOWN'},
  {value: 'MATCHED', label: '一致'},
  {value: 'MISMATCH', label: '不一致'},
  {value: 'CONFLICT', label: '冲突'}
];

const VENDOR_BILL_CSV_TEMPLATE = [
  'tenantId,providerName,externalBillId,amountMinor,currency,status,providerRequestId,vendorTokens',
  'tenant_demo,Qwen,bill-20261017-001,120,CNY,SETTLED,req-provider-001,1500'
].join('\n');

const MAX_CSV_FILE_SIZE = 5 * 1024 * 1024;

const csvFileInputRef = ref<HTMLInputElement | null>(null);
const uploadedCsvFileName = shallowRef('');
const onlyImportIssues = shallowRef(false);
const vendorBillList = ref<VendorBillEvent[]>([]);
const vendorBillLoading = shallowRef(false);
const vendorBillImporting = shallowRef(false);
const vendorBillCsv = shallowRef('');
const vendorBillImportReport = ref<VendorBillImportReport | null>(null);
const vendorBillFilter = reactive({tenantId: '', providerName: '', matchState: '', externalBillId: ''});
const vendorBillPage = reactive({page: 1, size: 10, total: 0});

const unknownList = ref<BillingUnknownInvocation[]>([]);
const unknownLoading = shallowRef(false);
const unknownFilter = reactive({tenantId: '', providerName: ''});
const unknownPage = reactive({page: 1, size: 10, total: 0});

const resolveDialogVisible = shallowRef(false);
const resolveSaving = shallowRef(false);
const evidenceLoading = shallowRef(false);
const resolveTarget = ref<BillingUnknownInvocation | null>(null);
const evidenceBills = ref<VendorBillEvent[]>([]);
const evidenceSearch = reactive({externalBillId: ''});
const resolveForm = reactive({
  resolutionType: 'CONFIRMED_USAGE',
  evidenceHash: '',
  providerRequestId: '',
  actualTokens: null as number | null
});

const readinessWindowHours = shallowRef(24);
const readinessLoading = shallowRef(false);
const readinessSnapshot = ref<BillingCommercialReadinessView | null>(null);

const reconcileList = ref<BillingReconcileLogView[]>([]);
const reconcileLoading = shallowRef(false);
const resolvingReconcileId = shallowRef<number | null>(null);
const reconcileFilter = reactive({
  tenantId: '',
  requestId: '',
  status: '' as '' | '0' | '1',
  dateRange: [] as string[]
});
const reconcilePage = reactive({page: 1, size: 10, total: 0});

const isSysAdmin = computed(() => authStore.isSysAdmin);

const filteredImportRows = computed(() => {
  const rows = vendorBillImportReport.value?.rows ?? [];
  if (!onlyImportIssues.value) {
    return rows;
  }
  return rows.filter((row) => row.outcome !== 'IMPORTED');
});

const loadTenants = async () => {
  if (!isSysAdmin.value) {
    return;
  }
  tenantLoading.value = true;
  try {
    tenantOptions.value = await fetchTenants();
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '加载租户列表失败');
  } finally {
    tenantLoading.value = false;
  }
};

const formatJsonText = (value?: string | null): string => {
  if (!value) {
    return '';
  }
  try {
    const parsed = JSON.parse(value);
    return JSON.stringify(parsed, null, 2);
  } catch {
    return String(value);
  }
};

const parseJsonText = <T>(text: string, label: string): T | undefined => {
  if (!text || !text.trim()) {
    return undefined;
  }
  try {
    return JSON.parse(text) as T;
  } catch {
    throw new Error(`${label} 格式错误，请输入合法 JSON`);
  }
};

const resolveNumber = (value: number | null): number | undefined => {
  return value == null ? undefined : value;
};

const jsonFieldLabels = {
  modelUnitCostText: '模型单价配置',
  serviceLevelLimitText: '服务等级限额',
  tenantTypeWeightText: '租户类型权重'
} as const;

type JsonFieldKey = keyof typeof jsonFieldLabels;

const handleJsonAction = (field: JsonFieldKey, mode: 'validate' | 'format') => {
  const label = jsonFieldLabels[field];
  const raw = policyForm[field];
  if (!raw || !raw.trim()) {
    ElMessage.warning(`${label} 为空`);
    return;
  }
  try {
    const parsed = JSON.parse(raw);
    if (mode === 'format') {
      policyForm[field] = JSON.stringify(parsed, null, 2);
      ElMessage.success(`${label} 已格式化`);
      return;
    }
    ElMessage.success(`${label} 校验通过`);
  } catch {
    ElMessage.error(`${label} 格式错误，请检查括号与引号`);
  }
};

const resetPolicyForm = () => {
  policyForm.versionCode = '';
  policyForm.status = 1;
  policyForm.effectiveTime = '';
  policyForm.defaultUnitCost = null;
  policyForm.defaultDailyLimit = null;
  policyForm.defaultDailyTokenLimit = null;
  policyForm.defaultTenantWeight = null;
  policyForm.modelUnitCostText = '';
  policyForm.serviceLevelLimitText = '';
  policyForm.tenantTypeWeightText = '';
  policyForm.description = '';
};

const loadPolicies = async () => {
  policyLoading.value = true;
  try {
    policyList.value = await fetchBillingPolicies();
    loadedTabs.policies = true;
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '加载计费策略失败');
  } finally {
    policyLoading.value = false;
  }
};

const handleCreatePolicy = () => {
  editingPolicyId.value = null;
  resetPolicyForm();
  policyDialogVisible.value = true;
};

const handleEditPolicy = (row: BillingPolicyVersion) => {
  editingPolicyId.value = row.id;
  policyForm.versionCode = row.versionCode || '';
  policyForm.status = row.status ?? 1;
  policyForm.effectiveTime = row.effectiveTime || '';
  policyForm.defaultUnitCost = row.defaultUnitCost ?? null;
  policyForm.defaultDailyLimit = row.defaultDailyLimit ?? null;
  policyForm.defaultDailyTokenLimit = row.defaultDailyTokenLimit ?? null;
  policyForm.defaultTenantWeight = row.defaultTenantWeight ?? null;
  policyForm.modelUnitCostText = formatJsonText(row.modelUnitCost);
  policyForm.serviceLevelLimitText = formatJsonText(row.serviceLevelLimit);
  policyForm.tenantTypeWeightText = formatJsonText(row.tenantTypeWeight);
  policyForm.description = row.description || '';
  policyDialogVisible.value = true;
};

const handleSavePolicy = async () => {
  if (!policyForm.versionCode.trim()) {
    ElMessage.warning('请填写版本号');
    return;
  }
  let payload: BillingPolicyVersionRequest;
  try {
    payload = {
      versionCode: policyForm.versionCode.trim(),
      status: policyForm.status,
      effectiveTime: policyForm.effectiveTime || undefined,
      defaultUnitCost: resolveNumber(policyForm.defaultUnitCost),
      defaultDailyLimit: resolveNumber(policyForm.defaultDailyLimit),
      defaultDailyTokenLimit: resolveNumber(policyForm.defaultDailyTokenLimit),
      defaultTenantWeight: resolveNumber(policyForm.defaultTenantWeight),
      modelUnitCost: parseJsonText<Record<string, number>>(policyForm.modelUnitCostText, '模型单价配置'),
      serviceLevelLimit: parseJsonText<Record<string, {dailyCallLimit: number; dailyTokenLimit: number}>>(
        policyForm.serviceLevelLimitText,
        '服务等级限额'
      ),
      tenantTypeWeight: parseJsonText<Record<string, number>>(policyForm.tenantTypeWeightText, '租户类型权重'),
      description: policyForm.description || undefined
    };
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '计费策略格式错误');
    return;
  }
  policySaving.value = true;
  try {
    if (editingPolicyId.value) {
      await updateBillingPolicy(editingPolicyId.value, payload);
      ElMessage.success('计费策略已更新');
    } else {
      await createBillingPolicy(payload);
      ElMessage.success('计费策略已创建');
    }
    policyDialogVisible.value = false;
    await loadPolicies();
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '保存计费策略失败');
  } finally {
    policySaving.value = false;
  }
};

const handleActivatePolicy = async (row: BillingPolicyVersion) => {
  if (!row.id) {
    return;
  }
  try {
    await ElMessageBox.confirm(`确认将版本 ${row.versionCode} 设为生效？`, '提示', {type: 'warning'});
    await activateBillingPolicy(row.id);
    ElMessage.success('计费策略已生效');
    await loadPolicies();
  } catch (error) {
    if (isMessageBoxCancel(error)) {
      return;
    }
    ElMessage.error(error instanceof Error ? error.message : '计费策略生效失败');
  }
};

const loadOverrides = async () => {
  overrideLoading.value = true;
  try {
    overrideList.value = await fetchBillingOverrides();
    loadedTabs.overrides = true;
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '加载租户覆盖失败');
  } finally {
    overrideLoading.value = false;
  }
};

const filteredOverrides = computed(() => {
  const keyword = overrideKeyword.value.trim().toLowerCase();
  if (!keyword) {
    return overrideList.value;
  }
  return overrideList.value.filter((item) => String(item.tenantId || '').toLowerCase().includes(keyword));
});

const handleEditOverride = (row?: TenantBillingOverride) => {
  editingOverride.value = !!row;
  overrideForm.tenantId = row?.tenantId || '';
  overrideForm.priceMultiplier = row?.priceMultiplier ?? null;
  overrideForm.status = row?.status ?? 1;
  overrideForm.remark = row?.remark || '';
  overrideDialogVisible.value = true;
};

const handleLoadOverride = async () => {
  const targetTenantId = overrideForm.tenantId.trim();
  if (!targetTenantId) {
    ElMessage.warning('请选择或输入租户');
    return;
  }
  const existing = overrideList.value.find((item) => item.tenantId === targetTenantId);
  if (existing) {
    handleEditOverride(existing);
    ElMessage.success('已载入该租户现有覆盖配置');
    return;
  }
  try {
    const data = await fetchBillingOverride(targetTenantId);
    if (!data) {
      ElMessage.info('该租户尚未配置计费覆盖，将按新配置保存');
      editingOverride.value = false;
      overrideForm.priceMultiplier = null;
      overrideForm.status = 1;
      overrideForm.remark = '';
      return;
    }
    handleEditOverride(data);
    ElMessage.success('已载入租户覆盖配置');
  } catch (error) {
    const message = error instanceof Error ? error.message : '加载租户覆盖失败';
    if (message.includes('不存在') || message.includes('查询租户计费覆盖失败')) {
      ElMessage.info('未找到已保存覆盖配置，可直接填写并按新配置保存');
      editingOverride.value = false;
      return;
    }
    ElMessage.error(message);
  }
};

const handleSaveOverride = async () => {
  const targetTenantId = overrideForm.tenantId.trim();
  if (!targetTenantId) {
    ElMessage.warning('请选择或输入租户');
    return;
  }
  const payload: TenantBillingOverrideRequest = {
    priceMultiplier: resolveNumber(overrideForm.priceMultiplier),
    status: overrideForm.status,
    remark: overrideForm.remark || undefined
  };
  overrideSaving.value = true;
  try {
    await upsertBillingOverride(targetTenantId, payload);
    ElMessage.success('租户计费覆盖已保存');
    overrideDialogVisible.value = false;
    await loadOverrides();
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '保存租户覆盖失败');
  } finally {
    overrideSaving.value = false;
  }
};

const isMessageBoxCancel = (error: unknown) => {
  return error === 'cancel' || error === 'close';
};

const loadVendorBills = async () => {
  vendorBillLoading.value = true;
  try {
    const result = await fetchVendorBills({
      tenantId: vendorBillFilter.tenantId.trim() || undefined,
      providerName: vendorBillFilter.providerName.trim() || undefined,
      matchState: vendorBillFilter.matchState || undefined,
      externalBillId: vendorBillFilter.externalBillId.trim() || undefined,
      page: vendorBillPage.page,
      size: vendorBillPage.size
    });
    vendorBillList.value = result.list;
    vendorBillPage.total = result.total;
    loadedTabs['vendor-bills'] = true;
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '加载供应商账单失败');
  } finally {
    vendorBillLoading.value = false;
  }
};

const handleSearchVendorBills = async () => {
  vendorBillPage.page = 1;
  await loadVendorBills();
};

const triggerCsvFileSelect = () => {
  csvFileInputRef.value?.click();
};

const handleCsvFileChange = async (event: Event) => {
  const input = event.target as HTMLInputElement | null;
  const file = input?.files?.[0];
  if (!file) {
    return;
  }
  try {
    if (file.size > MAX_CSV_FILE_SIZE) {
      ElMessage.warning('CSV 文件不能超过 5 MB');
      return;
    }
    const text = await file.text();
    vendorBillCsv.value = text.replace(/^\uFEFF/, '');
    uploadedCsvFileName.value = file.name;
    ElMessage.success(`已读取文件「${file.name}」，核对后点击“导入账单”提交`);
  } catch {
    ElMessage.error('读取 CSV 文件失败，请确认文件为 UTF-8 编码');
  } finally {
    if (input) {
      input.value = '';
    }
  }
};

const handleDownloadCsvTemplate = () => {
  const blob = new Blob([`\uFEFF${VENDOR_BILL_CSV_TEMPLATE}\n`], {
    type: 'text/csv;charset=utf-8'
  });
  const url = URL.createObjectURL(blob);
  const link = document.createElement('a');
  link.href = url;
  link.download = 'vendor-bills-template.csv';
  document.body.appendChild(link);
  link.click();
  document.body.removeChild(link);
  URL.revokeObjectURL(url);
};

const handleClearCsv = () => {
  vendorBillCsv.value = '';
  uploadedCsvFileName.value = '';
};

const handleImportVendorBills = async () => {
  if (!vendorBillCsv.value.trim()) {
    ElMessage.warning('请上传 CSV 文件或粘贴供应商账单内容');
    return;
  }
  vendorBillImporting.value = true;
  try {
    const report = await importVendorBills(vendorBillCsv.value);
    vendorBillImportReport.value = report;
    onlyImportIssues.value = report.rejectedCount > 0 || report.duplicateCount > 0;
    ElMessage.success(
      `导入完成：导入 ${report.importedCount} 行，重复 ${report.duplicateCount} 行，拒绝 ${report.rejectedCount} 行`
    );
    vendorBillPage.page = 1;
    await loadVendorBills();
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '导入供应商账单失败');
  } finally {
    vendorBillImporting.value = false;
  }
};

const handleVendorBillPageChange = async (page: number) => {
  vendorBillPage.page = page;
  await loadVendorBills();
};

const handleVendorBillSizeChange = async (size: number) => {
  vendorBillPage.size = size;
  vendorBillPage.page = 1;
  await loadVendorBills();
};

const loadUnknownInvocations = async () => {
  unknownLoading.value = true;
  try {
    const result = await fetchUnknownInvocations({
      tenantId: unknownFilter.tenantId.trim() || undefined,
      providerName: unknownFilter.providerName.trim() || undefined,
      page: unknownPage.page,
      size: unknownPage.size
    });
    unknownList.value = result.list;
    unknownPage.total = result.total;
    loadedTabs.unknown = true;
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '加载 UNKNOWN 调用失败');
  } finally {
    unknownLoading.value = false;
  }
};

const handleSearchUnknown = async () => {
  unknownPage.page = 1;
  await loadUnknownInvocations();
};

const handleUnknownPageChange = async (page: number) => {
  unknownPage.page = page;
  await loadUnknownInvocations();
};

const handleUnknownSizeChange = async (size: number) => {
  unknownPage.size = size;
  unknownPage.page = 1;
  await loadUnknownInvocations();
};

const handleOpenResolve = (row: BillingUnknownInvocation) => {
  resolveTarget.value = row;
  resolveForm.resolutionType = 'CONFIRMED_USAGE';
  resolveForm.evidenceHash = '';
  resolveForm.providerRequestId = '';
  resolveForm.actualTokens = null;
  evidenceSearch.externalBillId = '';
  evidenceBills.value = [];
  resolveDialogVisible.value = true;
  void handleSearchEvidence(true);
};

const handleSearchEvidence = async (silentEmpty = false) => {
  const target = resolveTarget.value;
  if (!target || !target.tenantId) {
    if (!silentEmpty) {
      ElMessage.warning('当前调用缺少租户信息，无法检索账单');
    }
    return;
  }
  evidenceLoading.value = true;
  try {
    const result = await fetchVendorBills({
      tenantId: target.tenantId,
      providerName: target.providerName || undefined,
      externalBillId: evidenceSearch.externalBillId.trim() || undefined,
      page: 1,
      size: 10
    });
    evidenceBills.value = result.list;
    if (result.list.length === 0 && !silentEmpty) {
      ElMessage.info('未找到匹配账单，请手动填写证据摘要与供应商请求ID');
    }
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '检索供应商账单失败');
  } finally {
    evidenceLoading.value = false;
  }
};

const handleApplyBillEvidence = (bill: VendorBillEvent) => {
  resolveForm.evidenceHash = bill.evidenceHash || '';
  resolveForm.providerRequestId = bill.providerRequestId || '';
  if (bill.vendorTokens !== undefined && bill.vendorTokens !== null) {
    resolveForm.actualTokens = bill.vendorTokens;
  }
  ElMessage.success('已引用账单证据，请核对后提交裁决');
};

const handleCopyEvidence = async (value?: string) => {
  if (!value) {
    return;
  }
  try {
    await navigator.clipboard.writeText(value);
    ElMessage.success('证据摘要已复制');
  } catch {
    ElMessage.warning('当前环境不支持自动复制，请手动选择摘要文本');
  }
};

const handleResolve = async () => {
  const target = resolveTarget.value;
  if (!target) {
    return;
  }
  const evidenceHash = resolveForm.evidenceHash.trim();
  if (!/^[0-9a-fA-F]{64}$/.test(evidenceHash)) {
    ElMessage.warning('证据摘要必须为 64 位十六进制 SHA-256');
    return;
  }
  const providerRequestId = resolveForm.providerRequestId.trim();
  if (!providerRequestId) {
    ElMessage.warning('请填写供应商请求ID');
    return;
  }
  const confirmedUsage = resolveForm.resolutionType === 'CONFIRMED_USAGE';
  if (confirmedUsage && (resolveForm.actualTokens === null || resolveForm.actualTokens === undefined)) {
    ElMessage.warning('确认用量时必须填写实际 Token');
    return;
  }
  if (
    confirmedUsage
    && resolveForm.actualTokens !== null
    && target.maxBillableTokens != null
    && resolveForm.actualTokens > target.maxBillableTokens
  ) {
    ElMessage.warning(`实际 Token 不能超过最大可计费上限（${target.maxBillableTokens}）`);
    return;
  }
  try {
    await ElMessageBox.confirm('裁决不可逆：确认后将按外部证据固化该物理调用的资金状态。', '确认裁决', {
      type: 'warning'
    });
  } catch (error) {
    if (isMessageBoxCancel(error)) {
      return;
    }
    ElMessage.error('裁决确认失败，请重试');
    return;
  }
  resolveSaving.value = true;
  try {
    const receipt = await resolveUnknownInvocation(target.invocationId, {
      evidenceHash,
      providerRequestId,
      resolutionType: resolveForm.resolutionType as 'CONFIRMED_USAGE' | 'CONFIRMED_NOT_BILLED',
      actualTokens: confirmedUsage && resolveForm.actualTokens !== null ? resolveForm.actualTokens : undefined
    });
    ElMessage.success(`裁决完成：${receipt.state}，结算 ${receipt.actualAmount} 分，退款 ${receipt.refundAmount} 分`);
    resolveDialogVisible.value = false;
    const refreshTasks: Promise<unknown>[] = [loadUnknownInvocations()];
    if (loadedTabs['vendor-bills']) {
      refreshTasks.push(loadVendorBills());
    }
    if (loadedTabs.reconcile) {
      refreshTasks.push(loadReadinessSnapshot());
    }
    await Promise.all(refreshTasks);
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '裁决失败');
  } finally {
    resolveSaving.value = false;
  }
};

const loadReadinessSnapshot = async () => {
  readinessLoading.value = true;
  try {
    readinessSnapshot.value = await fetchBillingReadinessSnapshot(readinessWindowHours.value);
    loadedTabs.reconcile = true;
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '加载计费商用就绪快照失败');
  } finally {
    readinessLoading.value = false;
  }
};

const loadReconcileLogs = async () => {
  reconcileLoading.value = true;
  try {
    const result = await fetchBillingReconcileLogs({
      tenantId: reconcileFilter.tenantId.trim() || undefined,
      requestId: reconcileFilter.requestId.trim() || undefined,
      status: reconcileFilter.status === '' ? undefined : Number(reconcileFilter.status),
      startTime: reconcileFilter.dateRange.length === 2 ? reconcileFilter.dateRange[0] : undefined,
      endTime: reconcileFilter.dateRange.length === 2 ? reconcileFilter.dateRange[1] : undefined,
      page: reconcilePage.page,
      size: reconcilePage.size
    });
    reconcileList.value = result.list || [];
    reconcilePage.total = result.total || 0;
    loadedTabs.reconcile = true;
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '加载对账差异日志失败');
  } finally {
    reconcileLoading.value = false;
  }
};

const handleSearchReconcileLogs = async () => {
  reconcilePage.page = 1;
  await loadReconcileLogs();
};

const handleResetReconcileFilters = async () => {
  reconcileFilter.tenantId = '';
  reconcileFilter.requestId = '';
  reconcileFilter.status = '';
  reconcileFilter.dateRange = [];
  reconcilePage.page = 1;
  await loadReconcileLogs();
};

const handleReconcilePageChange = async (page: number) => {
  reconcilePage.page = page;
  await loadReconcileLogs();
};

const handleReconcileSizeChange = async (size: number) => {
  reconcilePage.size = size;
  reconcilePage.page = 1;
  await loadReconcileLogs();
};

const handleResolveReconcileLog = async (row: BillingReconcileLogView) => {
  if (!row.id || resolvingReconcileId.value !== null) {
    return;
  }
  let note = '';
  try {
    const result = await ElMessageBox.prompt(
      `确认将对账日志 #${row.id}（请求 ${row.requestId || '-'}，差异 ${formatMinor(row.diffAmount)}）标记为已处理？`,
      '处理对账差异',
      {
        confirmButtonText: '确认标记',
        cancelButtonText: '取消',
        inputPlaceholder: '可选：填写核查结论或处理说明',
        inputType: 'textarea'
      }
    );
    note = (result.value || '').trim();
  } catch (error) {
    if (isMessageBoxCancel(error)) {
      return;
    }
    return;
  }
  resolvingReconcileId.value = row.id;
  try {
    await resolveBillingReconcileLog(row.id, note || undefined);
    ElMessage.success('对账差异已标记为已处理');
    await Promise.all([loadReconcileLogs(), loadReadinessSnapshot()]);
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '标记对账差异失败');
  } finally {
    resolvingReconcileId.value = null;
  }
};

const loadTabDataIfNeeded = (tab: BillingTabName) => {
  if (tab === 'policies' && !loadedTabs.policies) {
    void loadPolicies();
  } else if (tab === 'overrides' && !loadedTabs.overrides) {
    void loadOverrides();
  } else if (tab === 'vendor-bills' && !loadedTabs['vendor-bills']) {
    void loadVendorBills();
  } else if (tab === 'unknown' && !loadedTabs.unknown) {
    void loadUnknownInvocations();
  } else if (tab === 'reconcile' && !loadedTabs.reconcile) {
    void Promise.all([loadReadinessSnapshot(), loadReconcileLogs()]);
  }
};

const handleTabChange = (name: string | number) => {
  const tab = String(name) as BillingTabName;
  loadTabDataIfNeeded(tab);
};

const formatMatchState = (state?: string) => {
  if (!state) {
    return '-';
  }
  const option = VENDOR_BILL_MATCH_STATE_OPTIONS.find((item) => item.value === state);
  return option ? option.label : state;
};

const matchStateTagType = (state?: string) => {
  if (state === 'MATCHED') {
    return 'success';
  }
  if (state === 'MISMATCH' || state === 'CONFLICT') {
    return 'danger';
  }
  if (state === 'UNKNOWN') {
    return 'warning';
  }
  return 'info';
};

const formatMinor = (value?: number | null) => {
  if (value === undefined || value === null) {
    return '-';
  }
  return `${(value / 100).toFixed(2)} 元（${value} 分）`;
};

const formatPercent = (rate?: number | null) => {
  if (rate === undefined || rate === null || Number.isNaN(rate)) {
    return '0.00%';
  }
  return `${(rate * 100).toFixed(2)}%`;
};

watch(
  () => route.query.tab,
  (tab) => {
    if (
      tab === 'policies'
      || tab === 'overrides'
      || tab === 'vendor-bills'
      || tab === 'unknown'
      || tab === 'reconcile'
    ) {
      activeTab.value = tab;
      loadTabDataIfNeeded(tab);
    }
  },
  {immediate: true}
);

onMounted(() => {
  void loadTenants();
  loadTabDataIfNeeded(activeTab.value);
});
</script>

<template>
  <div class="page">
    <div class="page-title">计费与对账工作台</div>
    <div class="page-desc">维护计费策略版本、租户覆盖、供应商 CSV 账单导入、UNKNOWN 裁决与商用对账验收。</div>

    <el-tabs v-model="activeTab" type="border-card" class="card" @tab-change="handleTabChange">
      <el-tab-pane label="策略版本" name="policies">
        <div class="toolbar">
          <el-button type="primary" @click="handleCreatePolicy">新增策略</el-button>
          <el-button :loading="policyLoading" @click="loadPolicies">刷新</el-button>
        </div>
        <el-table :data="policyList" border v-loading="policyLoading" empty-text="暂无计费策略版本">
          <el-table-column prop="versionCode" label="版本号" min-width="140"/>
          <el-table-column prop="status" label="状态" width="90">
            <template #default="scope">
              <el-tag :type="scope.row.status === 1 ? 'success' : 'info'">
                {{ scope.row.status === 1 ? '生效' : '停用' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="effectiveTime" label="生效时间" min-width="160"/>
          <el-table-column prop="defaultUnitCost" label="默认单价" min-width="120"/>
          <el-table-column prop="defaultDailyLimit" label="默认日调用" min-width="120"/>
          <el-table-column prop="defaultDailyTokenLimit" label="默认日Token" min-width="140"/>
          <el-table-column prop="defaultTenantWeight" label="默认权重" min-width="120"/>
          <el-table-column prop="description" label="说明" min-width="200" show-overflow-tooltip/>
          <el-table-column label="操作" width="200" fixed="right">
            <template #default="scope">
              <el-button size="small" @click="handleEditPolicy(scope.row)">编辑</el-button>
              <el-button size="small" type="success" @click="handleActivatePolicy(scope.row)">生效</el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>

      <el-tab-pane label="租户覆盖" name="overrides">
        <div class="toolbar">
          <div class="toolbar-left">
            <el-input v-model="overrideKeyword" placeholder="搜索租户ID" clearable style="width: 220px"/>
          </div>
          <div class="toolbar-right">
            <el-button type="primary" @click="handleEditOverride()">新增/更新</el-button>
            <el-button :loading="overrideLoading" @click="loadOverrides">刷新</el-button>
          </div>
        </div>
        <el-table :data="filteredOverrides" border v-loading="overrideLoading" empty-text="暂无租户计费覆盖">
          <el-table-column prop="tenantId" label="租户ID" min-width="160"/>
          <el-table-column prop="priceMultiplier" label="加价倍率" min-width="120"/>
          <el-table-column prop="status" label="状态" width="90">
            <template #default="scope">
              <el-tag :type="scope.row.status === 1 ? 'success' : 'info'">
                {{ scope.row.status === 1 ? '生效' : '停用' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="remark" label="备注" min-width="200" show-overflow-tooltip/>
          <el-table-column prop="updateTime" label="更新时间" min-width="160"/>
          <el-table-column label="操作" width="120" fixed="right">
            <template #default="scope">
              <el-button size="small" @click="handleEditOverride(scope.row)">编辑</el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>

      <el-tab-pane label="供应商账单" name="vendor-bills">
        <div class="toolbar">
          <div class="toolbar-left">
            <el-select
              v-model="vendorBillFilter.tenantId"
              filterable
              clearable
              allow-create
              default-first-option
              :loading="tenantLoading"
              placeholder="选择租户"
              style="width: 220px"
              @change="handleSearchVendorBills"
            >
              <el-option
                v-for="tenant in tenantOptions"
                :key="tenant.tenantId"
                :label="`${tenant.tenantName}（${tenant.tenantId}）`"
                :value="tenant.tenantId"
              />
            </el-select>
            <el-input v-model="vendorBillFilter.providerName" placeholder="供应商" clearable style="width: 140px"/>
            <el-select v-model="vendorBillFilter.matchState" placeholder="匹配状态" clearable style="width: 140px" @change="handleSearchVendorBills">
              <el-option
                v-for="option in VENDOR_BILL_MATCH_STATE_OPTIONS"
                :key="option.value"
                :value="option.value"
                :label="option.label"
              />
            </el-select>
            <el-input v-model="vendorBillFilter.externalBillId" placeholder="外部账单标识" clearable style="width: 170px"/>
            <el-button type="primary" @click="handleSearchVendorBills">查询</el-button>
          </div>
          <div class="toolbar-right">
            <el-button :loading="vendorBillLoading" @click="loadVendorBills">刷新</el-button>
          </div>
        </div>

        <input
          ref="csvFileInputRef"
          type="file"
          accept=".csv,text/csv"
          class="hidden-file-input"
          @change="handleCsvFileChange"
        />
        <div class="csv-upload-bar">
          <div class="toolbar-left">
            <el-button plain @click="triggerCsvFileSelect">上传 CSV 文件</el-button>
            <el-button link type="primary" @click="handleDownloadCsvTemplate">下载 CSV 模板</el-button>
            <el-tag v-if="uploadedCsvFileName" size="small" type="success" closable @close="handleClearCsv">
              {{ uploadedCsvFileName }}
            </el-tag>
          </div>
          <div class="toolbar-right">
            <el-button @click="handleClearCsv">清空</el-button>
            <el-button type="primary" :loading="vendorBillImporting" @click="handleImportVendorBills">导入账单</el-button>
          </div>
        </div>
        <el-input
          v-model="vendorBillCsv"
          type="textarea"
          :rows="4"
          placeholder="tenantId,providerName,externalBillId,amountMinor,currency,status,providerRequestId,vendorTokens"
        />
        <div class="form-tip import-tip">
          支持上传 UTF-8 编码的 .csv 文件（上限 5 MB）或直接粘贴；逐行校验导入，非法行拒绝、重复行跳过且不覆盖已导入账单。
        </div>

        <div v-if="vendorBillImportReport" class="import-report">
          <div class="import-report-header">
            <div class="import-report-tags">
              <el-tag type="info" size="small">数据行 {{ vendorBillImportReport.totalRows }}</el-tag>
              <el-tag type="success" size="small">导入 {{ vendorBillImportReport.importedCount }}</el-tag>
              <el-tag type="warning" size="small">重复 {{ vendorBillImportReport.duplicateCount }}</el-tag>
              <el-tag type="danger" size="small">拒绝 {{ vendorBillImportReport.rejectedCount }}</el-tag>
              <span class="form-tip">CSV 摘要 {{ vendorBillImportReport.csvSha256.slice(0, 16) }}…</span>
            </div>
            <el-checkbox v-model="onlyImportIssues">仅看重复 / 拒绝行</el-checkbox>
          </div>
          <el-table :data="filteredImportRows" border size="small" max-height="260" class="import-rows">
            <el-table-column prop="lineNumber" label="行号" width="70"/>
            <el-table-column prop="externalBillId" label="账单标识" min-width="140"/>
            <el-table-column prop="outcome" label="结果" width="110"/>
            <el-table-column label="匹配" width="120">
              <template #default="scope">{{ formatMatchState(scope.row.matchState) }}</template>
            </el-table-column>
            <el-table-column prop="message" label="说明" min-width="240" show-overflow-tooltip/>
          </el-table>
        </div>

        <el-table :data="vendorBillList" border v-loading="vendorBillLoading" empty-text="暂无供应商账单记录">
          <el-table-column prop="tenantId" label="租户ID" min-width="120"/>
          <el-table-column prop="providerName" label="供应商" min-width="110"/>
          <el-table-column prop="externalBillId" label="账单标识" min-width="140"/>
          <el-table-column prop="providerRequestId" label="供应商请求ID" min-width="160"/>
          <el-table-column label="账单金额" min-width="150">
            <template #default="scope">{{ formatMinor(scope.row.amountMinor) }}</template>
          </el-table-column>
          <el-table-column prop="vendorTokens" label="账单Token" width="100"/>
          <el-table-column prop="currency" label="币种" width="80"/>
          <el-table-column label="匹配状态" width="120">
            <template #default="scope">
              <el-tag :type="matchStateTagType(scope.row.matchState)">
                {{ formatMatchState(scope.row.matchState) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="平台结算" min-width="150">
            <template #default="scope">{{ formatMinor(scope.row.matchedActualAmount) }}</template>
          </el-table-column>
          <el-table-column prop="matchedState" label="调用状态" width="110"/>
          <el-table-column label="证据摘要" min-width="170">
            <template #default="scope">
              <el-button
                v-if="scope.row.evidenceHash"
                link
                type="primary"
                @click="handleCopyEvidence(scope.row.evidenceHash)"
              >
                {{ scope.row.evidenceHash.slice(0, 16) }}…
              </el-button>
              <span v-else>-</span>
            </template>
          </el-table-column>
          <el-table-column prop="matchTime" label="匹配时间" min-width="160"/>
        </el-table>
        <el-pagination
          class="pagination"
          layout="total, sizes, prev, pager, next"
          :total="vendorBillPage.total"
          :current-page="vendorBillPage.page"
          :page-size="vendorBillPage.size"
          @size-change="handleVendorBillSizeChange"
          @current-change="handleVendorBillPageChange"
        />
      </el-tab-pane>

      <el-tab-pane label="UNKNOWN 裁决" name="unknown">
        <div class="toolbar">
          <div class="toolbar-left">
            <el-select
              v-model="unknownFilter.tenantId"
              filterable
              clearable
              allow-create
              default-first-option
              :loading="tenantLoading"
              placeholder="选择租户"
              style="width: 220px"
              @change="handleSearchUnknown"
            >
              <el-option
                v-for="tenant in tenantOptions"
                :key="tenant.tenantId"
                :label="`${tenant.tenantName}（${tenant.tenantId}）`"
                :value="tenant.tenantId"
              />
            </el-select>
            <el-input v-model="unknownFilter.providerName" placeholder="供应商" clearable style="width: 160px"/>
            <el-button type="primary" @click="handleSearchUnknown">查询</el-button>
          </div>
          <div class="toolbar-right">
            <el-button :loading="unknownLoading" @click="loadUnknownInvocations">刷新</el-button>
          </div>
        </div>
        <div class="form-tip unknown-hint">
          调用已派发但缺少可信用量，必须依据外部证据（供应商账单或供应商控制台记录）裁决，裁决结果不可回退。
        </div>
        <el-table :data="unknownList" border v-loading="unknownLoading" empty-text="当前无待裁决的 UNKNOWN 物理调用">
          <el-table-column prop="invocationId" label="物理调用ID" min-width="180"/>
          <el-table-column prop="tenantId" label="租户ID" min-width="120"/>
          <el-table-column prop="stage" label="阶段" width="130"/>
          <el-table-column label="模型" min-width="160">
            <template #default="scope">
              {{ scope.row.modelName }}{{ scope.row.modelVersion ? ` / ${scope.row.modelVersion}` : '' }}
            </template>
          </el-table-column>
          <el-table-column prop="providerName" label="供应商" min-width="110"/>
          <el-table-column prop="maxBillableTokens" label="最大可计费Token" width="150"/>
          <el-table-column label="预留金额" min-width="150">
            <template #default="scope">{{ formatMinor(scope.row.reservedAmount) }}</template>
          </el-table-column>
          <el-table-column prop="failureCode" label="失败原因" min-width="140"/>
          <el-table-column prop="dispatchedAt" label="派发时间" min-width="160"/>
          <el-table-column label="操作" width="110" fixed="right">
            <template #default="scope">
              <el-button size="small" type="warning" @click="handleOpenResolve(scope.row)">裁决</el-button>
            </template>
          </el-table-column>
        </el-table>
        <el-pagination
          class="pagination"
          layout="total, sizes, prev, pager, next"
          :total="unknownPage.total"
          :current-page="unknownPage.page"
          :page-size="unknownPage.size"
          @size-change="handleUnknownSizeChange"
          @current-change="handleUnknownPageChange"
        />
      </el-tab-pane>

      <el-tab-pane label="对账与商用就绪" name="reconcile">
        <div class="reconcile-section">
          <div class="toolbar">
            <div class="toolbar-left">
              <span class="section-heading">计费商用就绪快照</span>
              <el-tag v-if="readinessSnapshot" :type="readinessSnapshot.ready ? 'success' : 'danger'">
                {{ readinessSnapshot.ready ? '已达商用标准' : '存在阻断项' }}
              </el-tag>
              <span v-if="readinessSnapshot?.generatedAt" class="form-tip">
                生成时间：{{ readinessSnapshot.generatedAt }}
              </span>
            </div>
            <div class="toolbar-right">
              <el-select v-model="readinessWindowHours" style="width: 140px" @change="loadReadinessSnapshot">
                <el-option label="近 1 小时" :value="1"/>
                <el-option label="近 6 小时" :value="6"/>
                <el-option label="近 24 小时" :value="24"/>
                <el-option label="近 72 小时" :value="72"/>
                <el-option label="近 168 小时" :value="168"/>
              </el-select>
              <el-button :loading="readinessLoading" @click="loadReadinessSnapshot">刷新快照</el-button>
            </div>
          </div>

          <div v-loading="readinessLoading">
            <div v-if="readinessSnapshot" class="readiness-grid">
              <div class="metric-card">
                <div class="metric-label">账本总事件 / 失败</div>
                <div class="metric-value">
                  {{ readinessSnapshot.ledgerTotal }} / {{ readinessSnapshot.ledgerFailed }}
                </div>
                <div class="metric-sub">失败率 {{ formatPercent(readinessSnapshot.ledgerFailedRate) }}</div>
              </div>
              <div class="metric-card">
                <div class="metric-label">待裁决 UNKNOWN</div>
                <div class="metric-value" :class="{'metric-danger': readinessSnapshot.unknownInvocationCount > 0}">
                  {{ readinessSnapshot.unknownInvocationCount }}
                </div>
                <div class="metric-sub">需依据外部账单裁决收口</div>
              </div>
              <div class="metric-card">
                <div class="metric-label">超时异常调用</div>
                <div class="metric-value" :class="{'metric-danger': (readinessSnapshot.stalePendingCount + readinessSnapshot.staleReservedInvocationCount + readinessSnapshot.staleDispatchedInvocationCount) > 0}">
                  {{ readinessSnapshot.stalePendingCount + readinessSnapshot.staleReservedInvocationCount + readinessSnapshot.staleDispatchedInvocationCount }}
                </div>
                <div class="metric-sub">
                  遗留 {{ readinessSnapshot.stalePendingCount }} / 未派发 {{ readinessSnapshot.staleReservedInvocationCount }} / 未确认 {{ readinessSnapshot.staleDispatchedInvocationCount }}
                </div>
              </div>
              <div class="metric-card">
                <div class="metric-label">未处理对账差异</div>
                <div class="metric-value" :class="{'metric-danger': readinessSnapshot.openReconcileCount > 0}">
                  {{ readinessSnapshot.openReconcileCount }}
                </div>
                <div class="metric-sub">下方对账日志可逐条核销</div>
              </div>
              <div class="metric-card">
                <div class="metric-label">启用套餐 / 异常套餐</div>
                <div class="metric-value">
                  {{ readinessSnapshot.activePlanCount }} / {{ readinessSnapshot.invalidPlanCount }}
                </div>
                <div class="metric-sub">异常指余额为空或负数</div>
              </div>
            </div>

            <el-table
              v-if="readinessSnapshot?.checks?.length"
              :data="readinessSnapshot.checks"
              border
              size="small"
              class="readiness-checks-table"
            >
              <el-table-column prop="name" label="验收项" min-width="200"/>
              <el-table-column label="结果" width="100">
                <template #default="scope">
                  <el-tag :type="scope.row.passed ? 'success' : 'danger'" size="small">
                    {{ scope.row.passed ? '通过' : '阻断' }}
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column prop="message" label="说明" min-width="300"/>
            </el-table>
          </div>
        </div>

        <el-divider/>

        <div class="reconcile-section">
          <div class="toolbar">
            <div class="toolbar-left">
              <span class="section-heading">计费对账差异日志</span>
              <el-select
                v-model="reconcileFilter.tenantId"
                filterable
                clearable
                allow-create
                default-first-option
                :loading="tenantLoading"
                placeholder="选择租户"
                style="width: 210px"
                @change="handleSearchReconcileLogs"
              >
                <el-option
                  v-for="tenant in tenantOptions"
                  :key="tenant.tenantId"
                  :label="`${tenant.tenantName}（${tenant.tenantId}）`"
                  :value="tenant.tenantId"
                />
              </el-select>
              <el-input v-model="reconcileFilter.requestId" placeholder="请求 ID" clearable style="width: 180px"/>
              <el-select v-model="reconcileFilter.status" placeholder="处理状态" clearable style="width: 130px" @change="handleSearchReconcileLogs">
                <el-option label="未处理" value="0"/>
                <el-option label="已处理" value="1"/>
              </el-select>
              <el-date-picker
                v-model="reconcileFilter.dateRange"
                type="datetimerange"
                range-separator="至"
                start-placeholder="开始时间"
                end-placeholder="结束时间"
                value-format="YYYY-MM-DD HH:mm:ss"
                style="width: 340px"
                @change="handleSearchReconcileLogs"
              />
              <el-button type="primary" @click="handleSearchReconcileLogs">查询</el-button>
              <el-button @click="handleResetReconcileFilters">重置</el-button>
            </div>
            <div class="toolbar-right">
              <el-button :loading="reconcileLoading" @click="loadReconcileLogs">刷新</el-button>
            </div>
          </div>

          <el-table :data="reconcileList" border v-loading="reconcileLoading" empty-text="当前无计费对账差异记录">
            <el-table-column prop="id" label="ID" width="76"/>
            <el-table-column prop="tenantId" label="租户ID" min-width="130"/>
            <el-table-column prop="requestId" label="请求ID" min-width="190" show-overflow-tooltip/>
            <el-table-column label="预扣总额" min-width="140">
              <template #default="scope">{{ formatMinor(scope.row.reserveTotal) }}</template>
            </el-table-column>
            <el-table-column label="CLOSE 总额" min-width="140">
              <template #default="scope">{{ formatMinor(scope.row.closeTotal) }}</template>
            </el-table-column>
            <el-table-column label="差异金额" min-width="140">
              <template #default="scope">
                <span :class="{'metric-danger': (scope.row.diffAmount ?? 0) !== 0}">
                  {{ formatMinor(scope.row.diffAmount) }}
                </span>
              </template>
            </el-table-column>
            <el-table-column label="状态" width="96">
              <template #default="scope">
                <el-tag :type="scope.row.status === 1 ? 'success' : 'warning'">
                  {{ scope.row.status === 1 ? '已处理' : '未处理' }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="resolveNote" label="处理说明" min-width="180" show-overflow-tooltip/>
            <el-table-column prop="resolveTime" label="处理时间" min-width="160"/>
            <el-table-column prop="latestTime" label="最新账本时间" min-width="160"/>
            <el-table-column label="操作" width="120" fixed="right">
              <template #default="scope">
                <el-button
                  v-if="scope.row.status !== 1"
                  size="small"
                  type="primary"
                  plain
                  :loading="resolvingReconcileId === scope.row.id"
                  @click="handleResolveReconcileLog(scope.row)"
                >
                  标记已处理
                </el-button>
                <span v-else class="form-tip">已核销</span>
              </template>
            </el-table-column>
          </el-table>
          <el-pagination
            class="pagination"
            layout="total, sizes, prev, pager, next"
            :total="reconcilePage.total"
            :current-page="reconcilePage.page"
            :page-size="reconcilePage.size"
            @size-change="handleReconcileSizeChange"
            @current-change="handleReconcilePageChange"
          />
        </div>
      </el-tab-pane>
    </el-tabs>

    <el-dialog
      v-model="policyDialogVisible"
      :title="editingPolicyId ? '编辑计费策略' : '新增计费策略'"
      width="720px"
      :close-on-click-modal="false"
    >
      <el-form label-width="140px">
        <el-form-item label="版本号" required>
          <el-input v-model="policyForm.versionCode" placeholder="例如：v2026.01"/>
        </el-form-item>
        <el-form-item label="状态">
          <el-select v-model="policyForm.status" style="width: 100%">
            <el-option :value="1" label="生效"/>
            <el-option :value="0" label="停用"/>
          </el-select>
        </el-form-item>
        <el-form-item label="生效时间">
          <el-date-picker
            v-model="policyForm.effectiveTime"
            type="datetime"
            placeholder="请选择生效时间"
            value-format="YYYY-MM-DDTHH:mm:ss"
          />
        </el-form-item>
        <el-form-item label="默认单价">
          <el-input-number v-model="policyForm.defaultUnitCost" :min="0" :step="1" style="width: 100%"/>
        </el-form-item>
        <el-form-item label="默认日调用上限">
          <el-input-number v-model="policyForm.defaultDailyLimit" :min="0" :step="1" style="width: 100%"/>
        </el-form-item>
        <el-form-item label="默认日Token上限">
          <el-input-number v-model="policyForm.defaultDailyTokenLimit" :min="0" :step="1" style="width: 100%"/>
        </el-form-item>
        <el-form-item label="默认租户权重">
          <el-input-number v-model="policyForm.defaultTenantWeight" :min="0" :step="0.1" style="width: 100%"/>
        </el-form-item>
        <el-form-item label="模型单价配置">
          <el-input
            v-model="policyForm.modelUnitCostText"
            type="textarea"
            :rows="4"
            placeholder='{"gpt-4": 120, "gpt-3.5": 20}'
          />
          <div class="json-actions">
            <el-button size="small" @click="handleJsonAction('modelUnitCostText', 'validate')">校验</el-button>
            <el-button size="small" @click="handleJsonAction('modelUnitCostText', 'format')">格式化</el-button>
          </div>
        </el-form-item>
        <el-form-item label="服务等级限额">
          <el-input
            v-model="policyForm.serviceLevelLimitText"
            type="textarea"
            :rows="4"
            placeholder='{"PRO": {"dailyCallLimit": 2000, "dailyTokenLimit": 200000}}'
          />
          <div class="json-actions">
            <el-button size="small" @click="handleJsonAction('serviceLevelLimitText', 'validate')">校验</el-button>
            <el-button size="small" @click="handleJsonAction('serviceLevelLimitText', 'format')">格式化</el-button>
          </div>
        </el-form-item>
        <el-form-item label="租户类型权重">
          <el-input
            v-model="policyForm.tenantTypeWeightText"
            type="textarea"
            :rows="3"
            placeholder='{"VIP": 1.2, "NORMAL": 1.0}'
          />
          <div class="json-actions">
            <el-button size="small" @click="handleJsonAction('tenantTypeWeightText', 'validate')">校验</el-button>
            <el-button size="small" @click="handleJsonAction('tenantTypeWeightText', 'format')">格式化</el-button>
          </div>
        </el-form-item>
        <el-form-item label="说明">
          <el-input v-model="policyForm.description" type="textarea" :rows="3" placeholder="版本说明"/>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="policyDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="policySaving" @click="handleSavePolicy">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog
      v-model="overrideDialogVisible"
      :title="editingOverride ? '编辑租户覆盖' : '新增租户覆盖'"
      width="520px"
      :close-on-click-modal="false"
    >
      <el-form label-width="120px">
        <el-form-item label="业务租户" required>
          <el-select
            v-model="overrideForm.tenantId"
            filterable
            allow-create
            default-first-option
            :loading="tenantLoading"
            placeholder="请选择或输入租户ID"
            style="width: 100%"
          >
            <el-option
              v-for="tenant in tenantOptions"
              :key="tenant.tenantId"
              :label="`${tenant.tenantName}（${tenant.tenantId}）`"
              :value="tenant.tenantId"
            />
          </el-select>
          <div class="form-tip">可从租户列表直接选择，也可手动输入 tenantId 后点“加载”检查已有配置。</div>
        </el-form-item>
        <el-form-item label="加价倍率">
          <el-input-number v-model="overrideForm.priceMultiplier" :min="0" :step="0.1" style="width: 100%"/>
        </el-form-item>
        <el-form-item label="状态">
          <el-select v-model="overrideForm.status" style="width: 100%">
            <el-option :value="1" label="生效"/>
            <el-option :value="0" label="停用"/>
          </el-select>
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="overrideForm.remark" type="textarea" :rows="3" placeholder="说明备注"/>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="handleLoadOverride">加载</el-button>
        <el-button @click="overrideDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="overrideSaving" @click="handleSaveOverride">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog
      v-model="resolveDialogVisible"
      title="UNKNOWN 裁决"
      width="700px"
      :close-on-click-modal="false"
    >
      <el-form label-width="140px">
        <el-form-item label="物理调用ID">
          <el-input :model-value="resolveTarget?.invocationId || ''" disabled/>
        </el-form-item>
        <el-form-item label="调用信息">
          <div class="resolve-summary">
            <span>租户：{{ resolveTarget?.tenantId || '-' }}</span>
            <span>供应商：{{ resolveTarget?.providerName || '-' }}</span>
            <span>模型：{{ resolveTarget?.modelName || '-' }}</span>
            <span>最大可计费 Token：{{ resolveTarget?.maxBillableTokens ?? '-' }}</span>
            <span>预留：{{ formatMinor(resolveTarget?.reservedAmount ?? null) }}</span>
          </div>
        </el-form-item>
        <el-form-item label="检索账单证据">
          <div class="evidence-toolbar">
            <el-input v-model="evidenceSearch.externalBillId" placeholder="外部账单标识（可留空检索同租户/供应商账单）" clearable/>
            <el-button :loading="evidenceLoading" @click="handleSearchEvidence(false)">检索</el-button>
          </div>
          <div v-loading="evidenceLoading" class="evidence-table-wrap">
            <el-table v-if="evidenceBills.length" :data="evidenceBills" border size="small" max-height="220" class="import-rows">
              <el-table-column prop="externalBillId" label="账单标识" min-width="130"/>
              <el-table-column prop="providerRequestId" label="供应商请求ID" min-width="150"/>
              <el-table-column label="金额" min-width="120">
                <template #default="scope">{{ formatMinor(scope.row.amountMinor) }}</template>
              </el-table-column>
              <el-table-column prop="vendorTokens" label="Token" width="84"/>
              <el-table-column label="匹配" width="104">
                <template #default="scope">{{ formatMatchState(scope.row.matchState) }}</template>
              </el-table-column>
              <el-table-column label="操作" width="80">
                <template #default="scope">
                  <el-button size="small" @click="handleApplyBillEvidence(scope.row)">引用</el-button>
                </template>
              </el-table-column>
            </el-table>
            <div v-else-if="!evidenceLoading" class="form-tip">
              已自动按租户与供应商检索，暂未找到候选账单；可先导入供应商 CSV 或手动录入证据摘要。
            </div>
          </div>
          <div class="form-tip">引用后自动填充证据摘要与供应商请求ID，可再手工核对修改。</div>
        </el-form-item>
        <el-form-item label="裁决类型">
          <el-select v-model="resolveForm.resolutionType" style="width: 100%">
            <el-option value="CONFIRMED_USAGE" label="确认已产生用量（结算）"/>
            <el-option value="CONFIRMED_NOT_BILLED" label="确认未计费（退款取消）"/>
          </el-select>
        </el-form-item>
        <el-form-item label="证据摘要" required>
          <el-input v-model="resolveForm.evidenceHash" placeholder="外部证据 SHA-256（64 位十六进制）"/>
        </el-form-item>
        <el-form-item label="供应商请求ID" required>
          <el-input v-model="resolveForm.providerRequestId" placeholder="供应商账单或控制台中的请求标识"/>
        </el-form-item>
        <el-form-item v-if="resolveForm.resolutionType === 'CONFIRMED_USAGE'" label="实际 Token" required>
          <el-input-number
            v-model="resolveForm.actualTokens"
            :min="0"
            :max="resolveTarget?.maxBillableTokens ?? undefined"
            :step="1"
            style="width: 100%"
          />
          <div class="form-tip">
            不可超过本次物理调用预留上限（{{ resolveTarget?.maxBillableTokens ?? '无上限' }} Token）。
          </div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="resolveDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="resolveSaving" @click="handleResolve">提交裁决</el-button>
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
}

.toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 16px;
  gap: 12px;
  flex-wrap: wrap;
}

.toolbar-left,
.toolbar-right {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.hidden-file-input {
  display: none;
}

.csv-upload-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 10px;
}

.import-tip {
  margin-bottom: 14px;
}

.json-actions {
  display: flex;
  gap: 8px;
  margin-top: 8px;
}

.form-tip {
  font-size: 12px;
  color: #64748b;
  margin-top: 6px;
}

.import-report {
  margin-bottom: 16px;
  padding: 12px;
  border-radius: 10px;
  background: #f8fafc;
  border: 1px solid #e2e8f0;
}

.import-report-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 10px;
}

.import-report-tags {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.import-rows {
  margin-top: 8px;
}

.unknown-hint {
  margin-bottom: 12px;
}

.pagination {
  margin-top: 16px;
  justify-content: flex-end;
}

.resolve-summary {
  display: flex;
  flex-wrap: wrap;
  gap: 8px 16px;
  font-size: 13px;
  color: #334155;
}

.evidence-toolbar {
  display: flex;
  gap: 8px;
  width: 100%;
}

.evidence-table-wrap {
  width: 100%;
  min-height: 28px;
}

.reconcile-section {
  margin-bottom: 8px;
}

.section-heading {
  font-size: 15px;
  font-weight: 600;
  color: #0f172a;
}

.readiness-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(180px, 1fr));
  gap: 12px;
  margin-bottom: 16px;
}

.metric-card {
  border: 1px solid #e2e8f0;
  border-radius: 10px;
  background: #f8fafc;
  padding: 14px;
}

.metric-label {
  font-size: 12px;
  color: #64748b;
}

.metric-value {
  margin-top: 6px;
  font-size: 20px;
  font-weight: 700;
  color: #0f172a;
}

.metric-sub {
  margin-top: 6px;
  font-size: 12px;
  color: #64748b;
}

.metric-danger {
  color: #dc2626;
}

.readiness-checks-table {
  margin-bottom: 8px;
}
</style>
