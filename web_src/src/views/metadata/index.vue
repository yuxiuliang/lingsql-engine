<script setup lang="ts">
import {computed, onMounted, ref, shallowRef, watch} from 'vue';
import type {ElTree} from 'element-plus';
import {ElMessage, ElMessageBox} from 'element-plus';
import {useAuthStore} from '@/store/auth';
import {formatSchemaSyncReceipt, syncTenantSchema} from '@/api/admin';
import {
  aiSuggestMetadata,
  fetchMetadataSchema,
  fetchMetadataTable,
  MetadataFieldView,
  MetadataTableInfo,
  MetadataTableView,
  updateIsolationField,
  updateMetadataField
} from '@/api/metadata';

/**
 * 树节点定义。
 *
 * @author 余炘洋
 * @date 2026-01-23
 */
interface TreeNode {
  id: string;
  label: string;
  type: 'tenant' | 'schema' | 'table';
  tableName?: string;
  children?: TreeNode[];
}

const authStore = useAuthStore();
const schemaLoading = shallowRef(false);
const tableLoading = shallowRef(false);
const syncLoading = shallowRef(false);
const aiSuggestLoading = shallowRef(false);
const batchSaving = shallowRef(false);
const savingColumn = shallowRef('');
const isolatingColumn = shallowRef('');
const treeFilterText = shallowRef('');
const treeRef = ref<InstanceType<typeof ElTree> | null>(null);
const schemaTables = ref<MetadataTableInfo[]>([]);
const treeData = ref<TreeNode[]>([]);
const activeTable = ref<MetadataTableView | null>(null);
const activeTableName = shallowRef('');
const originalComments = ref<Record<string, string>>({});
const savedRowKeys = ref<Set<string>>(new Set());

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

const dirtyColumns = computed(() => {
  const columns = activeTable.value?.columns || [];
  return columns.filter((col) => {
    const current = col.businessComment ?? '';
    const original = originalComments.value[col.columnName] ?? '';
    return current !== original;
  });
});

const buildTree = () => {
  const tenantId = activeTenantId.value || '未选择租户';
  const tenantName = activeTenantName.value || tenantId;
  const groups: Record<string, MetadataTableInfo[]> = {};
  schemaTables.value.forEach((table) => {
    const schemaName = table.schemaName || 'default';
    if (!groups[schemaName]) {
      groups[schemaName] = [];
    }
    groups[schemaName].push(table);
  });
  const schemaNodes = Object.keys(groups).map((schemaName) => ({
    id: `schema:${schemaName}`,
    label: schemaName,
    type: 'schema' as const,
    children: groups[schemaName].map((table) => ({
      id: `table:${table.tableName}`,
      label: formatTableLabel(table.tableName, table.tableComment),
      type: 'table' as const,
      tableName: table.tableName
    }))
  }));
  treeData.value = [
    {
      id: `tenant:${tenantId}`,
      label: `租户：${tenantName}`,
      type: 'tenant',
      children: schemaNodes
    }
  ];
};

const filterTreeNode = (keyword: string, data: TreeNode) => {
  const normalized = keyword.trim().toLowerCase();
  if (!normalized) {
    return true;
  }
  return (data.label || '').toLowerCase().includes(normalized)
    || (data.tableName || '').toLowerCase().includes(normalized);
};

const loadSchema = async () => {
  if (!hasTenantSelected.value || !activeTenantId.value) {
    return;
  }
  schemaLoading.value = true;
  try {
    schemaTables.value = await fetchMetadataSchema(activeTenantId.value);
    buildTree();
    if (treeFilterText.value.trim()) {
      treeRef.value?.filter(treeFilterText.value);
    }
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '加载 Schema 失败');
  } finally {
    schemaLoading.value = false;
  }
};

const handleSyncSchema = async () => {
  if (!hasTenantSelected.value || !activeTenantId.value) {
    ElMessage.warning('请先选择租户');
    return;
  }
  if (syncLoading.value) {
    return;
  }
  syncLoading.value = true;
  try {
    const receipt = await syncTenantSchema(activeTenantId.value);
    ElMessage.success(formatSchemaSyncReceipt(receipt));
    await loadSchema();
    if (activeTableName.value) {
      await loadTableDetail(activeTableName.value);
    }
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '同步失败');
  } finally {
    syncLoading.value = false;
  }
};

const snapshotOriginalComments = (table: MetadataTableView | null) => {
  const map: Record<string, string> = {};
  (table?.columns || []).forEach((col) => {
    map[col.columnName] = col.businessComment ?? '';
  });
  originalComments.value = map;
};

const loadTableDetail = async (tableName: string) => {
  if (!activeTenantId.value) {
    return;
  }
  tableLoading.value = true;
  activeTableName.value = tableName;
  try {
    activeTable.value = await fetchMetadataTable(activeTenantId.value, tableName);
    snapshotOriginalComments(activeTable.value);
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '加载表详情失败');
  } finally {
    tableLoading.value = false;
  }
};

const handleNodeClick = (node: TreeNode) => {
  if (node.type === 'table' && node.tableName) {
    void loadTableDetail(node.tableName);
  }
};

const handleSaveComment = async (row: MetadataFieldView) => {
  if (!activeTenantId.value || !activeTableName.value || savingColumn.value) {
    return;
  }
  savingColumn.value = row.columnName;
  try {
    await updateMetadataField(activeTenantId.value, activeTableName.value, row.columnName, row.businessComment || '');
    originalComments.value = {
      ...originalComments.value,
      [row.columnName]: row.businessComment ?? ''
    };
    ElMessage.success('已保存');
    highlightRow(row.columnName);
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '保存失败');
  } finally {
    savingColumn.value = '';
  }
};

/**
 * 批量保存当前表所有已修改的业务注释。
 */
const handleBatchSaveComments = async () => {
  if (!activeTenantId.value || !activeTableName.value || batchSaving.value) {
    return;
  }
  const targets = [...dirtyColumns.value];
  if (!targets.length) {
    ElMessage.info('当前没有未保存的业务注释改动');
    return;
  }
  batchSaving.value = true;
  let successCount = 0;
  let failCount = 0;
  const nextOriginals = {...originalComments.value};
  try {
    const chunkSize = 4;
    for (let index = 0; index < targets.length; index += chunkSize) {
      const chunk = targets.slice(index, index + chunkSize);
      const results = await Promise.allSettled(
        chunk.map((col) =>
          updateMetadataField(activeTenantId.value, activeTableName.value, col.columnName, col.businessComment || '')
            .then(() => col)
        )
      );
      results.forEach((result) => {
        if (result.status === 'fulfilled') {
          successCount += 1;
          nextOriginals[result.value.columnName] = result.value.businessComment ?? '';
          highlightRow(result.value.columnName);
        } else {
          failCount += 1;
        }
      });
    }
    originalComments.value = nextOriginals;
    if (failCount === 0) {
      ElMessage.success(`已批量保存 ${successCount} 个字段注释`);
    } else {
      ElMessage.warning(`批量保存完成：成功 ${successCount} 个，失败 ${failCount} 个，请重试失败项`);
    }
  } finally {
    batchSaving.value = false;
  }
};

/**
 * 更新隔离字段：二次确认且仅接口成功后变更状态，防止失败漂移。
 *
 * @param row       字段行
 * @param nextValue 目标状态
 */
const handleIsolationChange = async (row: MetadataFieldView, nextValue: boolean) => {
  if (!activeTenantId.value || !activeTableName.value || isolatingColumn.value) {
    return;
  }
  const actionLabel = nextValue
    ? `将字段「${row.columnName}」设为表「${activeTableName.value}」的逻辑隔离字段（会取消同表其他字段的隔离标记）`
    : `取消字段「${row.columnName}」的逻辑隔离标记`;
  try {
    await ElMessageBox.confirm(
      `确认${actionLabel}？逻辑隔离字段直接决定多租户 SQL 行级隔离条件，请务必核对正确。`,
      '确认修改隔离字段',
      {type: 'warning', confirmButtonText: '确认修改', cancelButtonText: '取消'}
    );
  } catch (error) {
    if (!isMessageBoxCancel(error)) {
      ElMessage.error('操作取消异常');
    }
    return;
  }
  isolatingColumn.value = row.columnName;
  try {
    await updateIsolationField(activeTenantId.value, activeTableName.value, row.columnName, nextValue);
    row.isolatedField = nextValue;
    if (nextValue) {
      activeTable.value?.columns.forEach((item) => {
        if (item.columnName !== row.columnName) {
          item.isolatedField = false;
        }
      });
    }
    ElMessage.success('已更新隔离字段');
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '更新失败');
  } finally {
    isolatingColumn.value = '';
  }
};

const handleAiSuggest = async () => {
  if (!activeTenantId.value || !activeTable.value) {
    ElMessage.warning('请先选择表');
    return;
  }
  if (aiSuggestLoading.value) {
    return;
  }
  aiSuggestLoading.value = true;
  try {
    const response = await aiSuggestMetadata(
      activeTenantId.value,
      activeTable.value.tableName,
      activeTable.value.columns.map((item) => ({
        name: item.columnName,
        comment: item.columnComment
      }))
    );
    const suggestions = response.suggestions || [];
    if (!suggestions.length) {
      ElMessage.warning('暂无可用建议');
      return;
    }
    let updatedCount = 0;
    suggestions.forEach((item) => {
      const target = activeTable.value?.columns.find((col) => col.columnName === item.columnName);
      if (target) {
        target.businessComment = item.comment;
        updatedCount += 1;
      }
    });
    ElMessage.success(`AI 已填充 ${updatedCount} 个字段建议，核对后可点击“批量保存”一键生效`);
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '解析失败');
  } finally {
    aiSuggestLoading.value = false;
  }
};

const isColumnDirty = (row: MetadataFieldView) => {
  return (row.businessComment ?? '') !== (originalComments.value[row.columnName] ?? '');
};

const rowClassName = ({row}: {row: MetadataFieldView}) => {
  const classes: string[] = [];
  if (!row.businessComment) {
    classes.push('missing-comment');
  }
  if (savedRowKeys.value.has(row.columnName)) {
    classes.push('saved-flash');
  }
  return classes.join(' ');
};

const isGarbled = (comment?: string) => {
  if (!comment) {
    return false;
  }
  return comment.includes('\uFFFD') || comment.includes('Ã') || comment.includes('â') || comment.includes('Â');
};

const formatComment = (comment?: string) => {
  if (!comment || isGarbled(comment)) {
    return '未配置';
  }
  return comment;
};

const formatTableLabel = (tableName: string, comment?: string) => {
  const displayComment = formatComment(comment);
  if (displayComment === '未配置') {
    return tableName;
  }
  return `${tableName}（${displayComment}）`;
};

const highlightRow = (columnName: string) => {
  savedRowKeys.value.add(columnName);
  setTimeout(() => {
    savedRowKeys.value.delete(columnName);
  }, 900);
};

const isMessageBoxCancel = (error: unknown) => {
  return error === 'cancel' || error === 'close';
};

const tableTitle = computed(() => {
  if (!activeTable.value) {
    return '请选择表';
  }
  const table = activeTable.value;
  return formatTableLabel(table.tableName, table.tableComment);
});

watch(treeFilterText, (value) => {
  treeRef.value?.filter(value);
});

onMounted(() => {
  void loadSchema();
});

watch(activeTenantId, () => {
  activeTable.value = null;
  activeTableName.value = '';
  originalComments.value = {};
  schemaTables.value = [];
  treeData.value = [];
  treeFilterText.value = '';
  if (hasTenantSelected.value) {
    void loadSchema();
  }
});
</script>

<template>
  <div class="metadata-wrapper">
    <div v-if="!hasTenantSelected" class="metadata-empty">
      <el-empty description="请在顶部选择要管理的租户"/>
    </div>
    <div v-else class="metadata-page">
      <aside class="metadata-sidebar">
        <div class="sidebar-header">
          <div class="sidebar-title">元数据字典</div>
          <div class="sidebar-subtitle">已缓存 {{ schemaTables.length }} 张表</div>
        </div>
        <el-button class="sync-button" :loading="syncLoading" @click="handleSyncSchema">
          {{ syncLoading ? '同步中...' : '一键同步' }}
        </el-button>
        <el-input
          v-model="treeFilterText"
          placeholder="搜索表名或表注释"
          clearable
          size="small"
        />
        <el-tree
          ref="treeRef"
          v-loading="schemaLoading"
          class="schema-tree"
          :data="treeData"
          :filter-node-method="filterTreeNode"
          node-key="id"
          default-expand-all
          highlight-current
          @node-click="handleNodeClick"
        />
      </aside>
      <section class="metadata-content">
        <div class="content-header">
          <div class="content-title">{{ tableTitle }}</div>
          <div class="content-actions">
            <el-button
              type="success"
              plain
              :disabled="!activeTable || dirtyColumns.length === 0"
              :loading="batchSaving"
              @click="handleBatchSaveComments"
            >
              批量保存已改字段{{ dirtyColumns.length > 0 ? ` (${dirtyColumns.length})` : '' }}
            </el-button>
            <el-button
              type="primary"
              :disabled="!activeTable"
              :loading="aiSuggestLoading"
              @click="handleAiSuggest"
            >
              AI 语义解析
            </el-button>
          </div>
        </div>
        <el-table
          v-loading="tableLoading"
          :data="activeTable?.columns || []"
          border
          class="metadata-table"
          :row-class-name="rowClassName"
          :empty-text="activeTable ? '当前表暂无字段元数据' : '请从左侧选择要维护的表'"
        >
          <el-table-column prop="columnName" label="字段名" min-width="140"/>
          <el-table-column label="类型" min-width="120">
            <template #default="{row}">
              <span class="data-type">{{ row.dataType }}</span>
            </template>
          </el-table-column>
          <el-table-column label="原始注释" min-width="200">
            <template #default="{row}">
              <span>{{ formatComment(row.columnComment) }}</span>
            </template>
          </el-table-column>
          <el-table-column label="业务注释" min-width="240">
            <template #default="{row}">
              <el-input v-model="row.businessComment" placeholder="填写业务注释" size="small"/>
            </template>
          </el-table-column>
          <el-table-column label="隔离字段" width="120">
            <template #default="{row}">
              <el-switch
                :model-value="Boolean(row.isolatedField)"
                :loading="isolatingColumn === row.columnName"
                :disabled="Boolean(isolatingColumn) && isolatingColumn !== row.columnName"
                @change="handleIsolationChange(row, Boolean($event))"
              />
            </template>
          </el-table-column>
          <el-table-column label="操作" width="120">
            <template #default="{row}">
              <el-button
                size="small"
                :type="isColumnDirty(row) ? 'primary' : undefined"
                :loading="savingColumn === row.columnName"
                :disabled="batchSaving"
                @click="handleSaveComment(row)"
              >
                保存
              </el-button>
            </template>
          </el-table-column>
        </el-table>
      </section>
    </div>
  </div>
</template>

<style scoped>
.metadata-wrapper {
  background: transparent;
}

.metadata-empty {
  padding: 40px 0;
  background: #ffffff;
  border-radius: 16px;
}

.metadata-page {
  height: calc(100vh - 120px);
  display: grid;
  grid-template-columns: 280px 1fr;
  gap: 16px;
  padding: 14px;
  background: #f8fafc;
  border-radius: 16px;
}

.metadata-sidebar {
  background: #ffffff;
  border-radius: 16px;
  padding: 14px;
  color: #1f2937;
  display: flex;
  flex-direction: column;
  gap: 12px;
  box-shadow: 0 4px 12px rgba(0, 0, 0, 0.05);
}

.sidebar-title {
  font-size: 14px;
  font-weight: 600;
}

.sidebar-subtitle {
  font-size: 12px;
  color: #64748b;
}

.sync-button {
  border: none;
  background: rgba(64, 158, 255, 0.12);
  color: #1f2937;
}

.schema-tree {
  background: transparent;
  color: #334155;
  flex: 1;
  min-height: 0;
  overflow-y: auto;
}

.schema-tree :deep(.el-tree-node__content) {
  color: #334155;
}

.metadata-content {
  background: #ffffff;
  border-radius: 16px;
  padding: 14px;
  box-shadow: 0 4px 12px rgba(0, 0, 0, 0.05);
  display: flex;
  flex-direction: column;
  gap: 12px;
  min-width: 0;
}

.content-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.content-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.content-title {
  font-size: 16px;
  font-weight: 600;
  color: #1f2937;
}

.metadata-table {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
}

.metadata-table :deep(.el-table__header th) {
  background: #f1f5f9;
  color: #334155;
  font-weight: 600;
}

.metadata-table :deep(.el-table__row.missing-comment td) {
  background: #fff9db;
}

.metadata-table :deep(.el-table__row.saved-flash td) {
  animation: saveFlash 0.9s ease;
}

.data-type {
  font-size: 12px;
  color: #94a3b8;
}

@keyframes saveFlash {
  0% {
    background: rgba(34, 197, 94, 0.25);
  }
  100% {
    background: transparent;
  }
}

@media (max-width: 980px) {
  .metadata-page {
    grid-template-columns: 1fr;
  }
}
</style>
