<script setup lang="ts">
import {computed, reactive, ref, shallowRef, watch} from 'vue';
import {ElMessage, ElMessageBox} from 'element-plus';
import {
  createLexiconItem,
  deleteLexiconItem,
  fetchLexiconItems,
  SemanticLexiconItem,
  updateLexiconItem
} from '@/api/config';
import {refreshTenantSemantic} from '@/api/admin';
import {useAuthStore} from '@/store/auth';

const lexiconItems = ref<SemanticLexiconItem[]>([]);
const loading = shallowRef(false);
const saving = shallowRef(false);
const refreshingSemantic = shallowRef(false);
const dialogVisible = shallowRef(false);
const editingId = shallowRef<number | null>(null);
const keyword = shallowRef('');
const statusFilter = shallowRef<'' | '1' | '0'>('');
const authStore = useAuthStore();

const form = reactive<SemanticLexiconItem>({
  tenantId: '',
  term: '',
  mapping: '',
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

const filteredLexiconItems = computed(() => {
  const key = keyword.value.trim().toLowerCase();
  return lexiconItems.value.filter((item) => {
    if (statusFilter.value !== '' && String(item.status ?? 0) !== statusFilter.value) {
      return false;
    }
    if (!key) {
      return true;
    }
    return [item.term, item.mapping, item.description]
      .filter(Boolean)
      .some((value) => String(value).toLowerCase().includes(key));
  });
});

const canManageRow = (row: SemanticLexiconItem) => {
  if (isSysAdmin.value) {
    return true;
  }
  return !!row.tenantId;
};

const buildEmptyLexicon = (): SemanticLexiconItem => ({
  tenantId: '',
  term: '',
  mapping: '',
  description: '',
  status: 1
});

const loadLexicon = async () => {
  if (!hasTenantSelected.value) {
    lexiconItems.value = [];
    loading.value = false;
    return;
  }
  loading.value = true;
  try {
    lexiconItems.value = await fetchLexiconItems(activeTenantId.value || undefined);
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '加载语义字典失败');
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
  Object.assign(form, buildEmptyLexicon());
  form.tenantId = activeTenantId.value || '';
  dialogVisible.value = true;
};

const handleEdit = (row: SemanticLexiconItem) => {
  if (!canManageRow(row)) {
    ElMessage.warning('无权限编辑全局术语');
    return;
  }
  editingId.value = row.id || null;
  Object.assign(form, row);
  dialogVisible.value = true;
};

const handleSave = async () => {
  if (!form.term?.trim() || !form.mapping?.trim()) {
    ElMessage.warning('请填写术语和映射表达式');
    return;
  }
  if (!editingId.value && !activeTenantId.value) {
    ElMessage.warning('请先选择租户');
    return;
  }
  saving.value = true;
  try {
    const payload: SemanticLexiconItem = {
      ...form,
      tenantId: editingId.value ? form.tenantId : (activeTenantId.value || ''),
      term: form.term.trim(),
      mapping: form.mapping.trim(),
      description: form.description?.trim() || ''
    };
    if (editingId.value) {
      await updateLexiconItem(editingId.value, payload);
      ElMessage.success('语义字典已更新');
    } else {
      await createLexiconItem(payload);
      ElMessage.success('语义字典已创建');
    }
    dialogVisible.value = false;
    await loadLexicon();
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '保存失败');
  } finally {
    saving.value = false;
  }
};

const handleDelete = async (row: SemanticLexiconItem) => {
  if (!row.id) {
    return;
  }
  if (!canManageRow(row)) {
    ElMessage.warning('无权限删除全局术语');
    return;
  }
  try {
    await ElMessageBox.confirm(`确认删除语义术语“${row.term}”？`, '确认删除', {type: 'warning'});
    await deleteLexiconItem(row.id);
    ElMessage.success('语义字典已删除');
    await loadLexicon();
  } catch (error) {
    if (!isMessageBoxCancel(error)) {
      ElMessage.error(error instanceof Error ? error.message : '删除失败');
    }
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
  void loadLexicon();
});

void loadLexicon();
</script>

<template>
  <div class="lexicon-page">
    <div v-if="!hasTenantSelected" class="empty-state">
      <el-empty description="请在顶部选择要管理的租户"/>
    </div>
    <template v-else>
      <div class="toolbar">
        <div class="toolbar-left">
          <el-input
            v-model="keyword"
            placeholder="搜索术语 / 映射表达式 / 描述"
            clearable
            style="width: 260px"
          />
          <el-select v-model="statusFilter" placeholder="状态" clearable style="width: 120px">
            <el-option label="启用" value="1"/>
            <el-option label="停用" value="0"/>
          </el-select>
        </div>
        <div class="toolbar-right">
          <el-button type="primary" @click="handleCreate">新增术语</el-button>
          <el-button :loading="refreshingSemantic" @click="handleRefreshSemantic">刷新语义缓存</el-button>
          <el-button :loading="loading" @click="loadLexicon">刷新</el-button>
        </div>
      </div>
      <el-table :data="filteredLexiconItems" border v-loading="loading" empty-text="暂无匹配的语义字典条目">
        <el-table-column label="范围" min-width="120">
          <template #default="scope">
            <el-tag :type="scope.row.tenantId ? 'success' : 'info'">
              {{ scope.row.tenantId ? '租户' : '全局' }}
            </el-tag>
            <span v-if="scope.row.tenantId" class="tenant-id">{{ scope.row.tenantId }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="term" label="术语" min-width="140"/>
        <el-table-column prop="mapping" label="映射表达式" min-width="220" show-overflow-tooltip/>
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

      <el-dialog v-model="dialogVisible" :title="editingId ? '编辑语义字典' : '新增语义字典'" width="560px" :close-on-click-modal="false">
        <el-form label-width="120px">
          <el-form-item label="所属租户">
            <el-tag :type="form.tenantId ? 'success' : 'info'">{{ formTenantLabel }}</el-tag>
          </el-form-item>
          <el-form-item label="术语" required>
            <el-input v-model="form.term" placeholder="例如：订单金额"/>
          </el-form-item>
          <el-form-item label="映射表达式" required>
            <el-input v-model="form.mapping" placeholder="例如：sum(order_amount)"/>
          </el-form-item>
          <el-form-item label="描述">
            <el-input v-model="form.description" placeholder="说明口径"/>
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
.lexicon-page {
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

.empty-state {
  padding: 24px 0;
}

.tenant-id {
  margin-left: 8px;
  color: #64748b;
  font-size: 12px;
}
</style>
