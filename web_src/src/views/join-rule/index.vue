<script setup lang="ts">
import {computed, reactive, ref, shallowRef, watch} from 'vue';
import {useRouter} from 'vue-router';
import {ElMessage, ElMessageBox} from 'element-plus';
import {createJoinRule, deleteJoinRule, fetchJoinRules, JoinRuleItem, updateJoinRule} from '@/api/config';
import {fetchTenantSchema, refreshTenantSemantic, SchemaTableInfo} from '@/api/admin';
import {useAuthStore} from '@/store/auth';

const router = useRouter();
const joinRules = ref<JoinRuleItem[]>([]);
const loading = shallowRef(false);
const saving = shallowRef(false);
const schemaLoading = shallowRef(false);
const refreshingSemantic = shallowRef(false);
const dialogVisible = shallowRef(false);
const editingId = shallowRef<number | null>(null);
const keyword = shallowRef('');
const statusFilter = shallowRef<'' | '1' | '0'>('');
const schemaTables = ref<SchemaTableInfo[]>([]);
const authStore = useAuthStore();

const form = reactive<JoinRuleItem>({
  tenantId: '',
  leftTable: '',
  rightTable: '',
  onExpr: '',
  description: '',
  status: 1
});

const isSysAdmin = computed(() => authStore.isSysAdmin);

const activeTenantId = computed(() => {
  return isSysAdmin.value ? authStore.activeTenantId : authStore.tenantId;
});

const activeTenantName = computed(() => {
  return isSysAdmin.value ? authStore.activeTenantName : authStore.tenantName;
});

const hasTenantSelected = computed(() => {
  return !isSysAdmin.value || !!authStore.activeTenantId;
});

const formTenantLabel = computed(() => {
  if (!form.tenantId) {
    return '全局';
  }
  if (form.tenantId === activeTenantId.value && activeTenantName.value) {
    return activeTenantName.value;
  }
  return form.tenantId;
});

const filteredJoinRules = computed(() => {
  const key = keyword.value.trim().toLowerCase();
  return joinRules.value.filter((item) => {
    if (statusFilter.value !== '' && String(item.status ?? 0) !== statusFilter.value) {
      return false;
    }
    if (!key) {
      return true;
    }
    return [item.leftTable, item.rightTable, item.onExpr, item.description]
      .filter(Boolean)
      .some((value) => String(value).toLowerCase().includes(key));
  });
});

const canManageRow = (row: JoinRuleItem) => {
  if (isSysAdmin.value) {
    return true;
  }
  return !!row.tenantId;
};

const buildEmptyJoinRule = (): JoinRuleItem => ({
  tenantId: '',
  leftTable: '',
  rightTable: '',
  onExpr: '',
  description: '',
  status: 1
});

const loadJoinRules = async () => {
  if (!hasTenantSelected.value) {
    joinRules.value = [];
    loading.value = false;
    return;
  }
  loading.value = true;
  try {
    joinRules.value = await fetchJoinRules(activeTenantId.value || undefined);
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '加载 Join 规则失败');
  } finally {
    loading.value = false;
  }
};

const handleCreate = () => {
  if (!hasTenantSelected.value) {
    ElMessage.warning('请先选择要管理的租户');
    return;
  }
  editingId.value = null;
  Object.assign(form, buildEmptyJoinRule());
  form.tenantId = activeTenantId.value || '';
  void loadSchema();
  dialogVisible.value = true;
};

const handleEdit = (row: JoinRuleItem) => {
  if (!canManageRow(row)) {
    ElMessage.warning('无权限编辑全局 Join 规则');
    return;
  }
  editingId.value = row.id || null;
  Object.assign(form, row);
  void loadSchema();
  dialogVisible.value = true;
};

const handleSave = async () => {
  if (!form.leftTable?.trim() || !form.rightTable?.trim() || !form.onExpr?.trim()) {
    ElMessage.warning('请填写左右表与 Join 条件');
    return;
  }
  if (!editingId.value && !activeTenantId.value) {
    ElMessage.warning('请先选择租户');
    return;
  }
  saving.value = true;
  try {
    const payload: JoinRuleItem = {
      ...form,
      tenantId: editingId.value ? form.tenantId : (activeTenantId.value || ''),
      leftTable: form.leftTable.trim(),
      rightTable: form.rightTable.trim(),
      onExpr: form.onExpr.trim(),
      description: form.description?.trim() || ''
    };
    if (editingId.value) {
      await updateJoinRule(editingId.value, payload);
      ElMessage.success('Join 规则已更新');
    } else {
      await createJoinRule(payload);
      ElMessage.success('Join 规则已创建');
    }
    dialogVisible.value = false;
    await loadJoinRules();
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '保存失败');
  } finally {
    saving.value = false;
  }
};

const handleDelete = async (row: JoinRuleItem) => {
  if (!row.id) {
    return;
  }
  if (!canManageRow(row)) {
    ElMessage.warning('无权限删除全局 Join 规则');
    return;
  }
  try {
    await ElMessageBox.confirm(`确认删除 Join 规则“${row.leftTable} ⋈ ${row.rightTable}”？`, '确认删除', {type: 'warning'});
    await deleteJoinRule(row.id);
    ElMessage.success('Join 规则已删除');
    await loadJoinRules();
  } catch (error) {
    if (!isMessageBoxCancel(error)) {
      ElMessage.error(error instanceof Error ? error.message : '删除失败');
    }
  }
};

const loadSchema = async () => {
  const tenantId = activeTenantId.value;
  if (!tenantId) {
    return;
  }
  schemaLoading.value = true;
  try {
    schemaTables.value = await fetchTenantSchema(tenantId);
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '加载表结构失败');
  } finally {
    schemaLoading.value = false;
  }
};

const handleRefreshSemantic = async () => {
  if (!activeTenantId.value || refreshingSemantic.value) {
    return;
  }
  refreshingSemantic.value = true;
  try {
    const message = await refreshTenantSemantic(activeTenantId.value);
    ElMessage.success(message || '语义缓存已刷新');
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '刷新语义缓存失败');
  } finally {
    refreshingSemantic.value = false;
  }
};

const goToMetadata = async () => {
  dialogVisible.value = false;
  await router.push('/metadata');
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

watch(activeTenantId, () => {
  dialogVisible.value = false;
  schemaTables.value = [];
  void loadJoinRules();
});

void loadJoinRules();
</script>

<template>
  <div class="join-rule-page">
    <div v-if="!hasTenantSelected" class="empty-state">
      <el-empty description="请在顶部选择要管理的租户"/>
    </div>
    <template v-else>
      <div class="toolbar">
        <div class="toolbar-left">
          <el-input
            v-model="keyword"
            placeholder="搜索左表 / 右表 / Join 条件 / 描述"
            clearable
            style="width: 280px"
          />
          <el-select v-model="statusFilter" placeholder="状态" clearable style="width: 120px">
            <el-option label="启用" value="1"/>
            <el-option label="停用" value="0"/>
          </el-select>
        </div>
        <div class="toolbar-right">
          <el-button type="primary" @click="handleCreate">新增规则</el-button>
          <el-button :loading="refreshingSemantic" @click="handleRefreshSemantic">刷新语义缓存</el-button>
          <el-button :loading="loading" @click="loadJoinRules">刷新</el-button>
        </div>
      </div>
      <el-table :data="filteredJoinRules" border v-loading="loading" empty-text="暂无匹配的 Join 规则">
        <el-table-column label="范围" min-width="120">
          <template #default="scope">
            <el-tag :type="scope.row.tenantId ? 'success' : 'info'">
              {{ scope.row.tenantId ? '租户' : '全局' }}
            </el-tag>
            <span v-if="scope.row.tenantId" class="tenant-id">{{ scope.row.tenantId }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="leftTable" label="左表" min-width="140"/>
        <el-table-column prop="rightTable" label="右表" min-width="140"/>
        <el-table-column prop="onExpr" label="Join 条件" min-width="220" show-overflow-tooltip/>
        <el-table-column prop="description" label="描述" min-width="180" show-overflow-tooltip/>
        <el-table-column prop="status" label="状态" width="90">
          <template #default="scope">
            <el-tag :type="resolveStatusType(scope.row.status)">{{ resolveStatusText(scope.row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="160" fixed="right">
          <template #default="scope">
            <el-button size="small" :disabled="!canManageRow(scope.row)" @click="handleEdit(scope.row)">编辑</el-button>
            <el-button size="small" type="danger" :disabled="!canManageRow(scope.row)" @click="handleDelete(scope.row)">
              删除
            </el-button>
          </template>
        </el-table-column>
      </el-table>

      <el-dialog v-model="dialogVisible" :title="editingId ? '编辑 Join 规则' : '新增 Join 规则'" width="560px" :close-on-click-modal="false">
        <el-alert
          v-if="!schemaLoading && schemaTables.length === 0"
          type="warning"
          :closable="false"
          show-icon
          class="schema-alert"
        >
          <template #title>
            当前租户尚未同步 Schema 缓存，可手动输入表名，或先前往元数据页同步表结构。
          </template>
          <el-button link type="primary" size="small" @click="goToMetadata">去元数据页同步 Schema</el-button>
        </el-alert>
        <el-form label-width="120px">
          <el-form-item label="所属租户">
            <el-tag :type="form.tenantId ? 'success' : 'info'">{{ formTenantLabel }}</el-tag>
          </el-form-item>
          <el-form-item label="左表" required>
            <el-select
              v-model="form.leftTable"
              filterable
              allow-create
              default-first-option
              :loading="schemaLoading"
              style="width: 100%"
              placeholder="请选择或输入左表名"
            >
              <el-option
                v-for="table in schemaTables"
                :key="table.tableName"
                :label="table.tableComment ? `${table.tableName}（${table.tableComment}）` : table.tableName"
                :value="table.tableName"
              />
            </el-select>
          </el-form-item>
          <el-form-item label="右表" required>
            <el-select
              v-model="form.rightTable"
              filterable
              allow-create
              default-first-option
              :loading="schemaLoading"
              style="width: 100%"
              placeholder="请选择或输入右表名"
            >
              <el-option
                v-for="table in schemaTables"
                :key="table.tableName"
                :label="table.tableComment ? `${table.tableName}（${table.tableComment}）` : table.tableName"
                :value="table.tableName"
              />
            </el-select>
          </el-form-item>
          <el-form-item label="Join 条件" required>
            <el-input v-model="form.onExpr" placeholder="例如：orders.customer_id = customers.id"/>
          </el-form-item>
          <el-form-item label="描述">
            <el-input v-model="form.description" placeholder="业务说明"/>
          </el-form-item>
          <el-form-item label="状态">
            <el-select v-model="form.status" style="width: 100%">
              <el-option :value="1" label="启用"/>
              <el-option :value="0" label="停用"/>
            </el-select>
          </el-form-item>
        </el-form>
        <template #footer>
          <el-button @click="dialogVisible = false">取消</el-button>
          <el-button type="primary" :loading="saving" @click="handleSave">保存</el-button>
        </template>
      </el-dialog>
    </template>
  </div>
</template>

<style scoped>
.join-rule-page {
  background: #ffffff;
  padding: 16px;
  border-radius: 16px;
  box-shadow: 0 4px 12px rgba(0, 0, 0, 0.05);
}

.toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 12px;
}

.toolbar-left,
.toolbar-right {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.schema-alert {
  margin-bottom: 12px;
}

.empty-state {
  padding: 24px 0;
}

.tenant-id {
  margin-left: 8px;
  color: #64748b;
  font-size: 12px;
}
</style>
