<script setup lang="ts">
import {computed, reactive, ref, shallowRef, watch} from 'vue';
import {useRoute} from 'vue-router';
import {ElMessage, ElMessageBox} from 'element-plus';
import {AiModelConfig, createModelConfig, deleteModelConfig, fetchModelConfigs, updateModelConfig} from '@/api/config';
import {disableModel, enableModel, fetchModelHealth, ModelHealthView, probeModel} from '@/api/admin';
import TenantModelRoutePanel from './components/TenantModelRoutePanel.vue';

type ModelTabName = 'config' | 'health' | 'routes';

const route = useRoute();
const activeTab = shallowRef<ModelTabName>('config');
const routePanelRefreshVersion = shallowRef(0);
const modelConfigs = ref<AiModelConfig[]>([]);
const modelHealthList = ref<ModelHealthView[]>([]);
const loadingConfig = shallowRef(false);
const loadingHealth = shallowRef(false);
const saving = shallowRef(false);
const dialogVisible = shallowRef(false);
const editingId = shallowRef<number | null>(null);
const probingId = shallowRef<number | null>(null);
const togglingId = shallowRef<number | null>(null);

const form = reactive<AiModelConfig>({
  providerName: '',
  modelName: '',
  modelVersion: '',
  baseUrl: '',
  apiKey: '',
  isActive: 0,
  weight: 100,
  priority: 1,
  autoRecover: 1,
  cooldownSeconds: 300
});

const healthMap = computed(() => {
  const map = new Map<number, ModelHealthView>();
  modelHealthList.value.forEach((item) => {
    map.set(item.id, item);
  });
  return map;
});

/**
 * 创建空模型配置。
 *
 * @return 模型配置
 * @author 余炘洋
 * @date 2026-01-23
 */
const buildEmptyModel = (): AiModelConfig => ({
  providerName: '',
  modelName: '',
  modelVersion: '',
  baseUrl: '',
  apiKey: '',
  isActive: 0,
  weight: 100,
  priority: 1,
  autoRecover: 1,
  cooldownSeconds: 300
});

/**
 * 加载模型配置列表。
 *
 * @author 余炘洋
 * @date 2026-01-23
 */
const loadModelConfigs = async () => {
  loadingConfig.value = true;
  try {
    modelConfigs.value = await fetchModelConfigs();
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '加载模型配置失败');
  } finally {
    loadingConfig.value = false;
  }
};

/**
 * 加载模型健康状态。
 *
 * @author 余炘洋
 * @date 2026-01-23
 */
const loadModelHealth = async () => {
  loadingHealth.value = true;
  try {
    modelHealthList.value = await fetchModelHealth();
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '加载模型健康失败');
  } finally {
    loadingHealth.value = false;
  }
};

/**
 * 同步刷新配置表、健康表与租户授权面板。
 */
const syncAllModelViews = async () => {
  await Promise.all([loadModelConfigs(), loadModelHealth()]);
  routePanelRefreshVersion.value += 1;
};

/**
 * 初始化新增表单。
 *
 * @author 余炘洋
 * @date 2026-01-23
 */
const handleCreate = () => {
  editingId.value = null;
  Object.assign(form, buildEmptyModel());
  form.apiKeyConfigured = false;
  dialogVisible.value = true;
};

/**
 * 进入编辑模式。
 *
 * @param row 模型配置
 * @author 余炘洋
 * @date 2026-01-23
 */
const handleEdit = (row: AiModelConfig) => {
  editingId.value = row.id || null;
  Object.assign(form, buildEmptyModel(), row);
  form.apiKey = '';
  dialogVisible.value = true;
};

/**
 * 保存模型配置。
 *
 * @author 余炘洋
 * @date 2026-01-23
 */
const handleSave = async () => {
  const providerName = form.providerName?.trim() || '';
  const modelName = form.modelName?.trim() || '';
  const baseUrl = form.baseUrl?.trim() || '';
  if (!providerName || !modelName || !baseUrl) {
    ElMessage.warning('请填写模型供应商、名称与地址');
    return;
  }
  if (!editingId.value && !form.apiKey?.trim()) {
    ElMessage.warning('新建模型配置必须填写访问密钥（API Key）');
    return;
  }
  const payload: AiModelConfig = {
    ...form,
    providerName,
    modelName,
    modelVersion: form.modelVersion?.trim() || '',
    baseUrl,
    apiKey: form.apiKey?.trim() || undefined
  };
  saving.value = true;
  try {
    if (editingId.value) {
      await updateModelConfig(editingId.value, payload);
      ElMessage.success('模型配置已更新，请验证后再启用');
    } else {
      await createModelConfig(payload);
      ElMessage.success('模型配置已创建，请验证后再启用');
    }
    dialogVisible.value = false;
    await syncAllModelViews();
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '保存失败');
  } finally {
    saving.value = false;
  }
};

/**
 * 删除模型配置。
 *
 * @param row 模型配置
 * @author 余炘洋
 * @date 2026-01-23
 */
const handleDelete = async (row: AiModelConfig) => {
  if (!row.id) {
    return;
  }
  try {
    await ElMessageBox.confirm(
      `确认删除模型“${row.providerName || ''} / ${row.modelName || row.id}”？删除后已授权该模型的租户路由将失效。`,
      '确认删除模型',
      {type: 'warning', confirmButtonText: '确认删除', cancelButtonText: '取消'}
    );
    await deleteModelConfig(row.id);
    ElMessage.success('模型配置已删除');
    await syncAllModelViews();
  } catch (error) {
    if (!isMessageBoxCancel(error)) {
      ElMessage.error(error instanceof Error ? error.message : '删除失败');
    }
  }
};

/**
 * 启用模型。
 *
 * @param modelId 模型ID
 * @author 余炘洋
 * @date 2026-01-23
 */
const handleEnable = async (modelId?: number) => {
  if (!modelId || togglingId.value !== null) {
    return;
  }
  togglingId.value = modelId;
  try {
    await enableModel(modelId);
    ElMessage.success('模型已启用');
    await syncAllModelViews();
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '启用失败');
  } finally {
    togglingId.value = null;
  }
};

/**
 * 禁用模型（带二次确认）。
 *
 * @param row 模型健康记录
 * @author 余炘洋
 * @date 2026-01-23
 */
const handleDisable = async (row: ModelHealthView) => {
  if (!row.id || togglingId.value !== null) {
    return;
  }
  try {
    await ElMessageBox.confirm(
      `禁用模型“${row.providerName} / ${row.modelName}”后，已授权该模型的租户将不再路由到此模型；若租户无其他健康备用模型将导致问数失败。确认继续？`,
      '确认禁用模型',
      {type: 'warning', confirmButtonText: '确认禁用', cancelButtonText: '取消'}
    );
  } catch (error) {
    if (!isMessageBoxCancel(error)) {
      ElMessage.error('操作取消异常');
    }
    return;
  }
  togglingId.value = row.id;
  try {
    await disableModel(row.id);
    ElMessage.success('模型已禁用');
    await syncAllModelViews();
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '禁用失败');
  } finally {
    togglingId.value = null;
  }
};

const handleProbe = async (modelId?: number) => {
  if (!modelId || probingId.value !== null) {
    return;
  }
  probingId.value = modelId;
  try {
    const result = await probeModel(modelId);
    if (result.status === 'HEALTHY') {
      ElMessage.success(`模型验证通过，耗时 ${result.costMs} ms`);
    } else {
      ElMessage.error(result.message || '模型验证失败');
    }
    await syncAllModelViews();
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '模型验证失败');
  } finally {
    probingId.value = null;
  }
};

const resolveConfigProbeStatus = (row: AiModelConfig): string | undefined => {
  const health = row.id ? healthMap.value.get(row.id) : undefined;
  return health?.probeStatus ?? row.lastProbeStatus;
};

const resolveConfigFused = (row: AiModelConfig): boolean => {
  const health = row.id ? healthMap.value.get(row.id) : undefined;
  return Boolean(health?.fused);
};

const canQuickEnableConfig = (row: AiModelConfig): boolean => {
  if (!row.id) {
    return false;
  }
  return row.isActive !== 1 && resolveConfigProbeStatus(row) === 'HEALTHY' && !resolveConfigFused(row);
};

/**
 * 解析故障或熔断诊断信息。
 *
 * @param row 健康视图
 * @return 诊断文本
 */
const resolveFailureDiagnostic = (row: ModelHealthView): string => {
  const parts: string[] = [];
  if (row.fused && row.fuseReason) {
    parts.push(`熔断：${row.fuseReason}`);
  }
  if (row.lastFailReason && row.lastFailReason !== row.fuseReason) {
    parts.push(`调用失败：${row.lastFailReason}`);
  }
  if (row.probeStatus === 'FAILED' && row.lastProbeErrorCode) {
    parts.push(`探测错误码：${row.lastProbeErrorCode}`);
  }
  if (!parts.length && row.fuseReason) {
    parts.push(row.fuseReason);
  }
  return parts.length ? parts.join('；') : '-';
};

const resolveActiveText = (value?: number) => {
  return value === 1 ? '已启用' : '已停用';
};

const resolveActiveType = (value?: number) => {
  return value === 1 ? 'success' : 'info';
};

const resolveHealthText = (probeStatus?: string, fused?: boolean) => {
  if (fused) {
    return '已熔断';
  }
  if (probeStatus === 'FAILED') {
    return '验证失败';
  }
  if (probeStatus !== 'HEALTHY') {
    return '未验证';
  }
  return '正常';
};

const resolveHealthType = (probeStatus?: string, fused?: boolean) => {
  if (fused || probeStatus === 'FAILED') {
    return 'danger';
  }
  if (probeStatus !== 'HEALTHY') {
    return 'info';
  }
  return 'success';
};

const isMessageBoxCancel = (error: unknown) => {
  return error === 'cancel' || error === 'close';
};

const handleTabChange = (name: string | number) => {
  if (name === 'routes') {
    routePanelRefreshVersion.value += 1;
  } else if (name === 'health') {
    void loadModelHealth();
  } else if (name === 'config') {
    void loadModelConfigs();
  }
};

watch(
  () => route.query.tab,
  (tab) => {
    if (tab === 'config' || tab === 'health' || tab === 'routes') {
      activeTab.value = tab;
    }
  },
  {immediate: true}
);

void Promise.all([loadModelConfigs(), loadModelHealth()]);
</script>

<template>
  <div class="model-page">
    <el-tabs v-model="activeTab" @tab-change="handleTabChange">
      <el-tab-pane label="模型配置" name="config">
        <div class="toolbar">
          <el-button type="primary" @click="handleCreate">新增模型</el-button>
          <el-button :loading="loadingConfig" @click="syncAllModelViews">刷新</el-button>
        </div>
        <el-table :data="modelConfigs" border v-loading="loadingConfig" empty-text="暂无模型配置">
          <el-table-column prop="id" label="ID" width="76"/>
          <el-table-column prop="providerName" label="供应商" min-width="110"/>
          <el-table-column prop="modelName" label="模型名称" min-width="140"/>
          <el-table-column prop="modelVersion" label="模型版本" min-width="110"/>
          <el-table-column prop="baseUrl" label="地址" min-width="210" show-overflow-tooltip/>
          <el-table-column prop="weight" label="权重" width="76"/>
          <el-table-column prop="priority" label="优先级" width="84"/>
          <el-table-column label="探测状态" width="100">
            <template #default="scope">
              <el-tag :type="resolveHealthType(resolveConfigProbeStatus(scope.row), resolveConfigFused(scope.row))">
                {{ resolveHealthText(resolveConfigProbeStatus(scope.row), resolveConfigFused(scope.row)) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="isActive" label="状态" width="96">
            <template #default="scope">
              <el-tag :type="resolveActiveType(scope.row.isActive)">{{ resolveActiveText(scope.row.isActive) }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="290" fixed="right">
            <template #default="scope">
              <el-button
                size="small"
                type="primary"
                plain
                :loading="probingId === scope.row.id"
                @click="handleProbe(scope.row.id)"
              >验证</el-button>
              <el-button
                v-if="scope.row.isActive !== 1"
                size="small"
                type="success"
                plain
                :disabled="!canQuickEnableConfig(scope.row)"
                :loading="togglingId === scope.row.id"
                @click="handleEnable(scope.row.id)"
              >启用</el-button>
              <el-button size="small" @click="handleEdit(scope.row)">编辑</el-button>
              <el-button size="small" type="danger" @click="handleDelete(scope.row)">删除</el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>
      <el-tab-pane label="健康状态" name="health">
        <div class="toolbar">
          <el-button :loading="loadingHealth" @click="syncAllModelViews">刷新</el-button>
        </div>
        <el-table :data="modelHealthList" border v-loading="loadingHealth" empty-text="暂无模型健康数据">
          <el-table-column prop="id" label="ID" width="76"/>
          <el-table-column prop="providerName" label="供应商" min-width="110"/>
          <el-table-column prop="modelName" label="模型名称" min-width="140"/>
          <el-table-column prop="modelVersion" label="模型版本" min-width="110"/>
          <el-table-column prop="baseUrl" label="地址" min-width="200" show-overflow-tooltip/>
          <el-table-column prop="weight" label="权重" width="76"/>
          <el-table-column prop="priority" label="优先级" width="84"/>
          <el-table-column prop="failureCount" label="失败次数" width="90"/>
          <el-table-column prop="lastProbeCostMs" label="验证耗时(ms)" width="110"/>
          <el-table-column prop="fused" label="健康状态" width="100">
            <template #default="scope">
              <el-tag :type="resolveHealthType(scope.row.probeStatus, scope.row.fused)">
                {{ resolveHealthText(scope.row.probeStatus, scope.row.fused) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="最近故障 / 熔断原因" min-width="220" show-overflow-tooltip>
            <template #default="scope">
              <span :class="{'diagnostic-error': resolveFailureDiagnostic(scope.row) !== '-'}">
                {{ resolveFailureDiagnostic(scope.row) }}
              </span>
            </template>
          </el-table-column>
          <el-table-column prop="isActive" label="启用状态" width="96">
            <template #default="scope">
              <el-tag :type="resolveActiveType(scope.row.isActive)">{{ resolveActiveText(scope.row.isActive) }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="240" fixed="right">
            <template #default="scope">
              <el-button
                size="small"
                type="primary"
                plain
                :loading="probingId === scope.row.id"
                @click="handleProbe(scope.row.id)"
              >验证</el-button>
              <el-button
                size="small"
                type="success"
                :disabled="scope.row.isActive === 1 && !scope.row.fused"
                :loading="togglingId === scope.row.id"
                @click="handleEnable(scope.row.id)"
              >启用</el-button>
              <el-button
                size="small"
                type="warning"
                :disabled="scope.row.isActive !== 1"
                :loading="togglingId === scope.row.id"
                @click="handleDisable(scope.row)"
              >禁用</el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>
      <el-tab-pane label="租户授权" name="routes" lazy>
        <TenantModelRoutePanel
          :refresh-version="routePanelRefreshVersion"
          @switch-tab="activeTab = $event"
        />
      </el-tab-pane>
    </el-tabs>

    <el-dialog v-model="dialogVisible" :title="editingId ? '编辑模型配置' : '新增模型配置'" width="560px" :close-on-click-modal="false">
      <el-form label-width="110px">
        <el-form-item label="供应商" required>
          <el-input v-model="form.providerName" placeholder="例如：Qwen"/>
        </el-form-item>
        <el-form-item label="模型名称" required>
          <el-input v-model="form.modelName" placeholder="例如：Qwen-7B"/>
        </el-form-item>
        <el-form-item label="模型版本">
          <el-input v-model="form.modelVersion" placeholder="例如：2026-01"/>
        </el-form-item>
        <el-form-item label="模型地址" required>
          <el-input v-model="form.baseUrl" placeholder="例如：http://localhost:8000"/>
        </el-form-item>
        <el-form-item label="访问密钥" :required="!editingId">
          <el-input
            v-model="form.apiKey"
            type="password"
            :placeholder="editingId && form.apiKeyConfigured ? '留空保持原 API Key' : '请输入 API Key'"
            show-password
            autocomplete="new-password"
          />
        </el-form-item>
        <el-form-item label="权重">
          <el-input-number v-model="form.weight" :min="1" :max="1000"/>
        </el-form-item>
        <el-form-item label="优先级">
          <el-input-number v-model="form.priority" :min="1" :max="100"/>
        </el-form-item>
        <el-form-item label="自动恢复">
          <el-select v-model="form.autoRecover" style="width: 100%">
            <el-option :value="1" label="开启"/>
            <el-option :value="0" label="关闭"/>
          </el-select>
        </el-form-item>
        <el-form-item label="冷却时间(秒)">
          <el-input-number v-model="form.cooldownSeconds" :min="60" :max="3600"/>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="handleSave">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.model-page {
  background: #ffffff;
  padding: 16px;
  border-radius: 16px;
  box-shadow: 0 4px 12px rgba(0, 0, 0, 0.05);
}

.toolbar {
  display: flex;
  gap: 8px;
  margin-bottom: 12px;
}

.diagnostic-error {
  color: var(--el-color-danger);
}
</style>
