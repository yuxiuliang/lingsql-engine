<script setup lang="ts">
import {computed, onMounted, ref, shallowRef, watch} from 'vue';
import {ElMessage, ElMessageBox} from 'element-plus';
import {fetchTenants, TenantView} from '@/api/tenant';
import {AgentPluginView, fetchPlugins, fetchTenantPlugins, updateTenantPluginGrant} from '@/api/plugin';
import {useAuthStore} from '@/store/auth';

interface PluginGuideMeta {
  entryPoint: string;
  usageNote: string;
}

const PLUGIN_GUIDE_MAP: Record<string, PluginGuideMeta> = {
  secure_query: {
    entryPoint: '编排主链必经安全接缝（SqlRewriter → SqlSecurityChecker → JDBC）',
    usageNote: '不可关闭的系统插件，负责所有业务问数 SQL 的租户隔离改写、合规校验与只读执行。'
  },
  knowledge_retrieve: {
    entryPoint: 'SQL 架构师生成前受控知识检索注入',
    usageNote: '授权后在 SQL 生成前按租户检索已发布的知识库文档（支持溯源引用）；未授权时自动降级为无知识。'
  },
  calculate_metric: {
    entryPoint: '指标与数值表达式受控计算（无 SpEL / 无外部脚本）',
    usageNote: '提供内置递归下降求值器，用于受控口径公式与派生指标的确定性计算。'
  },
  chart_mapper: {
    entryPoint: '业务查询成功后的服务端图表配置映射',
    usageNote: '授权后自动生成受控 ECharts 配置并随问答结果与历史持久化展示；未授权时降级为前端本地概览。'
  }
};

const authStore = useAuthStore();

const catalogLoading = shallowRef(false);
const catalog = ref<AgentPluginView[]>([]);

const tenants = ref<TenantView[]>([]);
const activeTenantId = shallowRef('');
const tenantLoading = shallowRef(false);
const tenantPlugins = ref<AgentPluginView[]>([]);
const savingPluginIds = ref<Record<string, boolean>>({});
let tenantPluginRequestVersion = 0;

/**
 * 判断是否系统管理员。
 *
 * @author 余炘洋
 * @date 2026-10-17
 */
const isSysAdmin = computed(() => authStore.isSysAdmin);

const selectedTenantLabel = computed(() => {
  const matched = tenants.value.find((item) => item.tenantId === activeTenantId.value);
  return matched ? `${matched.tenantName}（${matched.tenantId}）` : activeTenantId.value;
});

/**
 * 获取插件接入点与用途说明。
 *
 * @param pluginId 插件标识
 * @return 说明元数据
 */
const resolvePluginGuide = (pluginId: string): PluginGuideMeta => {
  return PLUGIN_GUIDE_MAP[pluginId] || {
    entryPoint: '经 AgentPluginExecutor 网关按运行策略受控调用',
    usageNote: '仅在对应租户显式授权且运行策略放行时生效，未授权一律 fail-closed 拒绝。'
  };
};

/**
 * 加载插件目录。
 *
 * @author 余炘洋
 * @date 2026-10-17
 */
const loadCatalog = async () => {
  if (!isSysAdmin.value) {
    catalog.value = [];
    return;
  }
  catalogLoading.value = true;
  try {
    catalog.value = await fetchPlugins();
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '加载插件目录失败');
  } finally {
    catalogLoading.value = false;
  }
};

/**
 * 加载租户列表（仅系统管理员）。
 *
 * @author 余炘洋
 * @date 2026-10-17
 */
const loadTenants = async () => {
  if (!isSysAdmin.value) {
    tenants.value = [];
    return;
  }
  try {
    tenants.value = await fetchTenants();
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '加载租户列表失败');
  }
};

/**
 * 加载租户插件授权视图，带请求版本号防切换租户竞态。
 *
 * @author 余炘洋
 * @date 2026-10-17
 */
const loadTenantPlugins = async () => {
  const tenantId = activeTenantId.value;
  if (!isSysAdmin.value || !tenantId) {
    tenantPluginRequestVersion += 1;
    tenantPlugins.value = [];
    return;
  }
  const requestVersion = ++tenantPluginRequestVersion;
  tenantLoading.value = true;
  try {
    const items = await fetchTenantPlugins(tenantId);
    if (requestVersion === tenantPluginRequestVersion && activeTenantId.value === tenantId) {
      tenantPlugins.value = items;
    }
  } catch (error) {
    if (requestVersion === tenantPluginRequestVersion) {
      ElMessage.error(error instanceof Error ? error.message : '加载租户插件授权失败');
    }
  } finally {
    if (requestVersion === tenantPluginRequestVersion) {
      tenantLoading.value = false;
    }
  }
};

/**
 * 判断某插件当前是否正在提交授权变更。
 *
 * @param pluginId 插件标识
 * @return 是否加锁
 */
const isPluginSaving = (pluginId: string): boolean => {
  return Boolean(savingPluginIds.value[pluginId]);
};

/**
 * 切换租户插件授权：通过 before-change + 二次确认 + 行级并发锁防止误触与状态覆盖。
 *
 * @param row 插件视图
 * @return 是否允许切换
 */
const handleGrantBeforeChange = async (row: AgentPluginView): Promise<boolean> => {
  const tenantId = activeTenantId.value;
  if (!tenantId || !row.grantable || !isSysAdmin.value) {
    return false;
  }
  if (isPluginSaving(row.pluginId)) {
    return false;
  }
  const nextGranted = row.granted !== true;
  const actionLabel = nextGranted ? '授权启用' : '取消授权';
  const impactTip = nextGranted
    ? '授权后该租户可在受控运行策略内调用此插件。'
    : '取消授权后，执行网关将立即拒绝该租户对此插件的调用（fail-closed）。';
  try {
    await ElMessageBox.confirm(
      `确认为租户 ${selectedTenantLabel.value} ${actionLabel}插件「${row.pluginId}」？${impactTip}`,
      nextGranted ? '确认插件授权' : '确认取消插件授权',
      {
        type: nextGranted ? 'info' : 'warning',
        confirmButtonText: actionLabel,
        cancelButtonText: '取消'
      }
    );
  } catch {
    return false;
  }
  savingPluginIds.value = {...savingPluginIds.value, [row.pluginId]: true};
  try {
    const updated = await updateTenantPluginGrant(tenantId, row.pluginId, nextGranted);
    if (activeTenantId.value === tenantId) {
      tenantPlugins.value = tenantPlugins.value.map((item) =>
        item.pluginId === row.pluginId ? updated : item
      );
    }
    ElMessage.success(nextGranted ? `已授权 ${row.pluginId}` : `已取消授权 ${row.pluginId}`);
    return true;
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '插件授权更新失败');
    return false;
  } finally {
    const nextMap = {...savingPluginIds.value};
    delete nextMap[row.pluginId];
    savingPluginIds.value = nextMap;
  }
};

const resolveAccessText = (access: string) => {
  return access === 'SYSTEM_ONLY' ? '系统插件' : '受控业务插件';
};

const resolveAccessType = (access: string) => {
  return access === 'SYSTEM_ONLY' ? 'info' : 'warning';
};

const resolveGrantText = (row: AgentPluginView) => {
  if (!row.grantable) {
    return '系统插件固定调用';
  }
  return row.granted === true ? '已授权' : '未授权（拒绝调用）';
};

const resolveGrantType = (row: AgentPluginView) => {
  if (!row.grantable) {
    return 'info';
  }
  return row.granted === true ? 'success' : 'danger';
};

watch(
  () => authStore.activeTenantId,
  (tenantId) => {
    if (!isSysAdmin.value) {
      return;
    }
    const nextTenant = tenantId || '';
    if (activeTenantId.value !== nextTenant) {
      activeTenantId.value = nextTenant;
      void loadTenantPlugins();
    }
  }
);

onMounted(async () => {
  if (!isSysAdmin.value) {
    return;
  }
  activeTenantId.value = authStore.activeTenantId || '';
  await Promise.all([loadCatalog(), loadTenants()]);
  if (activeTenantId.value) {
    await loadTenantPlugins();
  }
});
</script>

<template>
  <div class="page">
    <div class="page-title">插件治理</div>
    <div class="page-desc">查看插件注册元数据与生效接入点，并按租户维护受控业务插件授权；未授权插件在执行网关层被拒绝。</div>

    <el-result
      v-if="!isSysAdmin"
      icon="warning"
      title="无权限访问"
      sub-title="仅系统管理员可查看插件注册目录与维护租户插件授权"
    />

    <template v-else>
      <el-card class="card" shadow="never">
        <div class="toolbar">
          <div class="section-title">插件目录与生效接入点</div>
          <div class="toolbar-actions">
            <el-button :loading="catalogLoading" @click="loadCatalog">刷新</el-button>
          </div>
        </div>
        <el-table :data="catalog" border v-loading="catalogLoading" empty-text="暂无已注册插件">
          <el-table-column prop="pluginId" label="插件标识" min-width="170"/>
          <el-table-column prop="version" label="版本" width="90"/>
          <el-table-column label="访问级别" width="130">
            <template #default="scope">
              <el-tag :type="resolveAccessType(scope.row.access)">{{ resolveAccessText(scope.row.access) }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="costLevel" label="成本等级" width="100"/>
          <el-table-column label="幂等" width="85">
            <template #default="scope">
              <el-tag :type="scope.row.idempotent ? 'success' : 'info'">
                {{ scope.row.idempotent ? '幂等' : '非幂等' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="生效接入点" min-width="230" show-overflow-tooltip>
            <template #default="scope">
              {{ resolvePluginGuide(scope.row.pluginId).entryPoint }}
            </template>
          </el-table-column>
          <el-table-column label="能力与用途说明" min-width="280" show-overflow-tooltip>
            <template #default="scope">
              <div>{{ scope.row.description || '-' }}</div>
              <div class="guide-subtext">{{ resolvePluginGuide(scope.row.pluginId).usageNote }}</div>
            </template>
          </el-table-column>
        </el-table>
      </el-card>

      <el-card class="card" shadow="never">
        <div class="section-title">租户插件授权</div>
        <div class="toolbar">
          <el-select
            v-model="activeTenantId"
            filterable
            clearable
            placeholder="选择租户"
            style="width: 320px"
            @change="loadTenantPlugins"
          >
            <el-option
              v-for="tenant in tenants"
              :key="tenant.tenantId"
              :label="`${tenant.tenantName}（${tenant.tenantId}）`"
              :value="tenant.tenantId"
            />
          </el-select>
          <div class="toolbar-actions">
            <el-button :disabled="!activeTenantId" :loading="tenantLoading" @click="loadTenantPlugins">刷新</el-button>
          </div>
        </div>
        <el-table
          v-if="activeTenantId"
          :data="tenantPlugins"
          border
          v-loading="tenantLoading"
          empty-text="暂无可展示插件"
        >
          <el-table-column prop="pluginId" label="插件标识" min-width="170"/>
          <el-table-column label="访问级别" width="130">
            <template #default="scope">
              <el-tag :type="resolveAccessType(scope.row.access)">{{ resolveAccessText(scope.row.access) }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="costLevel" label="成本等级" width="100"/>
          <el-table-column label="授权状态" width="165">
            <template #default="scope">
              <el-tag :type="resolveGrantType(scope.row)">{{ resolveGrantText(scope.row) }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="授权开关" width="110" align="center">
            <template #default="scope">
              <el-switch
                :model-value="scope.row.granted === true"
                :loading="isPluginSaving(scope.row.pluginId)"
                :disabled="!scope.row.grantable || isPluginSaving(scope.row.pluginId)"
                :before-change="() => handleGrantBeforeChange(scope.row)"
              />
            </template>
          </el-table-column>
          <el-table-column label="生效接入点与说明" min-width="300" show-overflow-tooltip>
            <template #default="scope">
              <div>{{ resolvePluginGuide(scope.row.pluginId).entryPoint }}</div>
              <div class="guide-subtext">{{ scope.row.description || resolvePluginGuide(scope.row.pluginId).usageNote }}</div>
            </template>
          </el-table-column>
        </el-table>
        <div class="empty-tip" v-else>请选择租户后查看并维护插件授权状态（也可直接在顶部切换业务租户）。</div>
      </el-card>
    </template>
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

.section-title {
  font-size: 15px;
  font-weight: 600;
  margin-bottom: 12px;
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

.guide-subtext {
  margin-top: 2px;
  font-size: 12px;
  color: #64748b;
}

.empty-tip {
  color: #94a3b8;
  font-size: 13px;
  padding: 12px 0;
}
</style>
