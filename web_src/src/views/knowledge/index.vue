<script setup lang="ts">
import {computed, onMounted, reactive, ref, shallowRef, watch} from 'vue';
import {useRouter} from 'vue-router';
import {ElMessage, ElMessageBox} from 'element-plus';
import MarkdownIt from 'markdown-it';
import {useAuthStore} from '@/store/auth';
import {fetchTenants, TenantView} from '@/api/tenant';
import {fetchTenantPlugins} from '@/api/plugin';
import {
  archiveKnowledgeDocument,
  createKnowledgeDocument,
  deleteKnowledgeDocument,
  fetchKnowledgeDocuments,
  KnowledgeDocumentStatus,
  KnowledgeDocumentView,
  publishKnowledgeDocument,
  updateKnowledgeDocument
} from '@/api/knowledge';

const markdownRenderer = new MarkdownIt({
  html: false,
  linkify: true,
  breaks: true
});

const router = useRouter();
const authStore = useAuthStore();

const isSysAdmin = computed(() => authStore.isSysAdmin);
const canRead = computed(() => authStore.hasPermission('ADMIN:KNOWLEDGE:READ'));
const canWrite = computed(() => authStore.hasPermission('ADMIN:KNOWLEDGE:WRITE'));

const tenants = ref<TenantView[]>([]);
const tenantLoading = shallowRef(false);
const activeTenantId = shallowRef('');
const knowledgePluginGranted = shallowRef<boolean | null>(null);
const pluginCheckLoading = shallowRef(false);

const documents = ref<KnowledgeDocumentView[]>([]);
const loading = shallowRef(false);
const total = shallowRef(0);
const page = shallowRef(1);
const size = shallowRef(20);
const actionLoadingId = shallowRef<number | null>(null);

const filterForm = reactive({
  status: '' as '' | KnowledgeDocumentStatus,
  keyword: ''
});

const dialogVisible = shallowRef(false);
const saving = shallowRef(false);
const editingDoc = ref<KnowledgeDocumentView | null>(null);
const editorViewMode = shallowRef<'edit' | 'preview' | 'split'>('edit');

const docForm = reactive({
  title: '',
  source: '',
  version: '',
  content: ''
});

const previewDrawerVisible = shallowRef(false);
const previewDoc = ref<KnowledgeDocumentView | null>(null);

const statusOptions: Array<{label: string; value: KnowledgeDocumentStatus}> = [
  {label: '草稿', value: 'DRAFT'},
  {label: '已发布', value: 'PUBLISHED'},
  {label: '已归档', value: 'ARCHIVED'}
];

const effectiveTenantId = computed(() => {
  return isSysAdmin.value ? activeTenantId.value : authStore.tenantId;
});

const renderedEditorMarkdown = computed(() => {
  const raw = docForm.content.trim();
  return raw ? markdownRenderer.render(raw) : '<p class="md-empty">暂无 Markdown 内容可预览</p>';
});

const renderedPreviewMarkdown = computed(() => {
  const raw = previewDoc.value?.content?.trim() || '';
  return raw ? markdownRenderer.render(raw) : '<p class="md-empty">暂无正文内容</p>';
});

/**
 * 格式化时间展示。
 *
 * @param value ISO 时间字符串
 * @return 本地化时间
 */
const formatDateTime = (value?: string | null): string => {
  if (!value) {
    return '-';
  }
  const parsed = new Date(value);
  if (Number.isNaN(parsed.getTime())) {
    return value;
  }
  return parsed.toLocaleString('zh-CN', {hour12: false});
};

/**
 * 解析文档状态标签文本。
 *
 * @param status 状态码
 * @return 中文文本
 */
const resolveStatusText = (status?: KnowledgeDocumentStatus | string): string => {
  if (status === 'PUBLISHED') {
    return '已发布';
  }
  if (status === 'ARCHIVED') {
    return '已归档';
  }
  return '草稿';
};

/**
 * 解析文档状态标签类型。
 *
 * @param status 状态码
 * @return Element Plus 标签类型
 */
const resolveStatusType = (status?: KnowledgeDocumentStatus | string) => {
  if (status === 'PUBLISHED') {
    return 'success';
  }
  if (status === 'ARCHIVED') {
    return 'warning';
  }
  return 'info';
};

/**
 * 加载租户列表（仅系统管理员）。
 */
const loadTenants = async () => {
  if (!isSysAdmin.value || !canRead.value) {
    tenants.value = [];
    return;
  }
  tenantLoading.value = true;
  try {
    tenants.value = await fetchTenants();
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '加载租户列表失败');
  } finally {
    tenantLoading.value = false;
  }
};

/**
 * 检查当前租户是否已授权 knowledge_retrieve 插件（仅系统管理员可查）。
 */
const checkKnowledgePluginGrant = async () => {
  const tenantId = effectiveTenantId.value;
  if (!isSysAdmin.value || !tenantId) {
    knowledgePluginGranted.value = null;
    return;
  }
  pluginCheckLoading.value = true;
  try {
    const plugins = await fetchTenantPlugins(tenantId);
    const matched = plugins.find((item) => item.pluginId === 'knowledge_retrieve');
    knowledgePluginGranted.value = matched ? matched.granted === true : null;
  } catch {
    knowledgePluginGranted.value = null;
  } finally {
    pluginCheckLoading.value = false;
  }
};

/**
 * 分页加载知识库文档列表。
 */
const loadDocuments = async () => {
  if (!canRead.value) {
    documents.value = [];
    total.value = 0;
    return;
  }
  loading.value = true;
  try {
    const result = await fetchKnowledgeDocuments({
      tenantId: isSysAdmin.value ? (activeTenantId.value || undefined) : undefined,
      status: filterForm.status || undefined,
      keyword: filterForm.keyword.trim() || undefined,
      page: page.value,
      size: size.value
    });
    documents.value = result.list || [];
    total.value = result.total || 0;
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '加载知识库文档失败');
  } finally {
    loading.value = false;
  }
};

/**
 * 筛选变更：回到第一页并重新加载。
 */
const handleSearch = () => {
  page.value = 1;
  void loadDocuments();
};

/**
 * 租户切换：同步检查插件授权并重新加载文档。
 */
const handleTenantChange = () => {
  page.value = 1;
  void checkKnowledgePluginGrant();
  void loadDocuments();
};

/**
 * 重置筛选条件。
 */
const handleReset = () => {
  filterForm.status = '';
  filterForm.keyword = '';
  handleSearch();
};

/**
 * 切换每页条数。
 *
 * @param val 每页条数
 */
const handleSizeChange = (val: number) => {
  page.value = 1;
  size.value = val;
  void loadDocuments();
};

/**
 * 切换页码。
 *
 * @param val 目标页码
 */
const handlePageChange = (val: number) => {
  page.value = val;
  void loadDocuments();
};

/**
 * 前往插件治理页授权 knowledge_retrieve。
 */
const goToPluginGovernance = () => {
  if (isSysAdmin.value && activeTenantId.value) {
    const tenant = tenants.value.find((item) => item.tenantId === activeTenantId.value);
    authStore.setActiveTenant(activeTenantId.value, tenant?.tenantName || '');
  }
  void router.push('/plugin');
};

/**
 * 打开新增文档弹窗。
 */
const openCreateDialog = () => {
  if (isSysAdmin.value && !activeTenantId.value) {
    ElMessage.warning('请先选择目标租户再新增知识文档');
    return;
  }
  editingDoc.value = null;
  docForm.title = '';
  docForm.source = '';
  docForm.version = 'v1.0';
  docForm.content = '';
  editorViewMode.value = 'edit';
  dialogVisible.value = true;
};

/**
 * 打开编辑文档弹窗。
 *
 * @param row 文档记录
 */
const openEditDialog = (row: KnowledgeDocumentView) => {
  editingDoc.value = row;
  docForm.title = row.title || '';
  docForm.source = row.source || '';
  docForm.version = row.version || '';
  docForm.content = row.content || '';
  editorViewMode.value = 'edit';
  dialogVisible.value = true;
};

/**
 * 校验并保存文档（新建或更新）。
 */
const handleSave = async () => {
  const title = docForm.title.trim();
  const source = docForm.source.trim();
  const version = docForm.version.trim();
  const content = docForm.content.trim();
  if (!title) {
    ElMessage.warning('请填写文档标题');
    return;
  }
  if (title.length > 200) {
    ElMessage.warning('文档标题不能超过 200 个字符');
    return;
  }
  if (!source) {
    ElMessage.warning('请填写知识来源（例如：财务指标口径 / 业务规范文档）');
    return;
  }
  if (source.length > 120) {
    ElMessage.warning('知识来源不能超过 120 个字符');
    return;
  }
  if (!content) {
    ElMessage.warning('请填写文档正文内容');
    return;
  }
  saving.value = true;
  try {
    if (editingDoc.value) {
      const updated = await updateKnowledgeDocument(editingDoc.value.id, {
        title,
        source,
        version: version || undefined,
        content
      });
      ElMessage.success('知识文档已更新');
      if (previewDoc.value?.id === updated.id) {
        previewDoc.value = updated;
      }
    } else {
      await createKnowledgeDocument({
        tenantId: isSysAdmin.value ? (activeTenantId.value || undefined) : undefined,
        title,
        source,
        version: version || undefined,
        content
      });
      ElMessage.success('知识文档已创建（草稿状态，发布后生效）');
    }
    dialogVisible.value = false;
    await loadDocuments();
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '保存知识文档失败');
  } finally {
    saving.value = false;
  }
};

/**
 * 发布文档。
 *
 * @param row 文档记录
 */
const handlePublish = async (row: KnowledgeDocumentView) => {
  if (!row.version?.trim()) {
    ElMessage.warning('发布前请先编辑并填写文档版本号（如 v1.0），以保障问答引用溯源');
    return;
  }
  try {
    await ElMessageBox.confirm(
      `确认发布知识文档「${row.title}」（版本 ${row.version}）？发布后将进入受控知识检索并在已授权租户的问数前参与引用。`,
      '发布知识文档',
      {
        type: 'info',
        confirmButtonText: '确认发布',
        cancelButtonText: '取消'
      }
    );
  } catch {
    return;
  }
  actionLoadingId.value = row.id;
  try {
    const updated = await publishKnowledgeDocument(row.id);
    ElMessage.success('知识文档已发布');
    if (previewDoc.value?.id === updated.id) {
      previewDoc.value = updated;
    }
    await loadDocuments();
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '发布知识文档失败');
  } finally {
    actionLoadingId.value = null;
  }
};

/**
 * 归档文档。
 *
 * @param row 文档记录
 */
const handleArchive = async (row: KnowledgeDocumentView) => {
  try {
    await ElMessageBox.confirm(
      `确认归档知识文档「${row.title}」？归档后该文档将移出受控知识检索并清理检索分块。`,
      '归档知识文档',
      {
        type: 'warning',
        confirmButtonText: '确认归档',
        cancelButtonText: '取消'
      }
    );
  } catch {
    return;
  }
  actionLoadingId.value = row.id;
  try {
    const updated = await archiveKnowledgeDocument(row.id);
    ElMessage.success('知识文档已归档');
    if (previewDoc.value?.id === updated.id) {
      previewDoc.value = updated;
    }
    await loadDocuments();
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '归档知识文档失败');
  } finally {
    actionLoadingId.value = null;
  }
};

/**
 * 删除文档。
 *
 * @param row 文档记录
 */
const handleDelete = async (row: KnowledgeDocumentView) => {
  try {
    await ElMessageBox.confirm(
      `确认彻底删除知识文档「${row.title}」？删除后将清理其检索分块且不可恢复。`,
      '删除知识文档',
      {
        type: 'error',
        confirmButtonText: '确认删除',
        cancelButtonText: '取消'
      }
    );
  } catch {
    return;
  }
  actionLoadingId.value = row.id;
  try {
    await deleteKnowledgeDocument(row.id);
    ElMessage.success('知识文档已删除');
    if (previewDoc.value?.id === row.id) {
      previewDrawerVisible.value = false;
      previewDoc.value = null;
    }
    await loadDocuments();
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '删除知识文档失败');
  } finally {
    actionLoadingId.value = null;
  }
};

/**
 * 打开文档详情预览抽屉。
 *
 * @param row 文档记录
 */
const openPreviewDrawer = (row: KnowledgeDocumentView) => {
  previewDoc.value = row;
  previewDrawerVisible.value = true;
};

watch(
  () => authStore.activeTenantId,
  (tenantId) => {
    if (!isSysAdmin.value || !canRead.value) {
      return;
    }
    const nextTenant = tenantId || '';
    if (activeTenantId.value !== nextTenant) {
      activeTenantId.value = nextTenant;
      handleTenantChange();
    }
  }
);

onMounted(async () => {
  if (!canRead.value) {
    return;
  }
  if (isSysAdmin.value) {
    activeTenantId.value = authStore.activeTenantId || '';
    await loadTenants();
    await checkKnowledgePluginGrant();
  } else {
    activeTenantId.value = authStore.tenantId || '';
  }
  await loadDocuments();
});
</script>

<template>
  <div class="page">
    <div class="page-title">知识库管理</div>
    <div class="page-desc">
      沉淀企业指标口径、制度规则与业务术语 Markdown 文档；已发布文档按租户隔离并经受控插件
      <code>knowledge_retrieve</code> 参与问数检索与引用溯源。
    </div>

    <el-result
      v-if="!canRead"
      icon="warning"
      title="无权限访问"
      sub-title="当前账号没有知识库查看权限（ADMIN:KNOWLEDGE:READ）"
    />

    <template v-else>
      <el-alert
        v-if="isSysAdmin && activeTenantId && knowledgePluginGranted === false"
        type="warning"
        show-icon
        :closable="false"
        class="plugin-alert"
      >
        <template #title>
          当前租户（{{ activeTenantId }}）尚未在「插件治理」中授权 <code>knowledge_retrieve</code>，已发布文档暂不会在问数前参与检索。
        </template>
        <div class="plugin-alert-action">
          <el-button size="small" type="warning" plain @click="goToPluginGovernance">
            前往插件治理授权
          </el-button>
        </div>
      </el-alert>

      <el-alert
        v-else-if="isSysAdmin && activeTenantId && knowledgePluginGranted === true"
        type="success"
        show-icon
        :closable="false"
        class="plugin-alert"
        :title="`当前租户（${activeTenantId}）已授权 knowledge_retrieve 插件，已发布且携带版本号的文档将受控参与问数检索。`"
      />

      <el-alert
        v-else-if="!isSysAdmin"
        type="info"
        show-icon
        :closable="false"
        class="plugin-alert"
        title="提示：知识文档发布后，需确保系统管理员已在「插件治理」中为当前租户授权 knowledge_retrieve 插件才会参与问数检索。"
      />

      <el-card class="card" shadow="never">
        <div class="toolbar">
          <div class="filters">
            <el-select
              v-if="isSysAdmin"
              v-model="activeTenantId"
              filterable
              clearable
              placeholder="全部租户"
              :loading="tenantLoading"
              style="width: 240px"
              @change="handleTenantChange"
            >
              <el-option
                v-for="tenant in tenants"
                :key="tenant.tenantId"
                :label="`${tenant.tenantName}（${tenant.tenantId}）`"
                :value="tenant.tenantId"
              />
            </el-select>
            <el-select
              v-model="filterForm.status"
              clearable
              placeholder="全部状态"
              style="width: 140px"
              @change="handleSearch"
            >
              <el-option
                v-for="option in statusOptions"
                :key="option.value"
                :label="option.label"
                :value="option.value"
              />
            </el-select>
            <el-input
              v-model="filterForm.keyword"
              placeholder="搜索标题 / 来源 / 正文关键词"
              clearable
              style="width: 250px"
              @keyup.enter="handleSearch"
              @clear="handleSearch"
            />
            <el-button type="primary" @click="handleSearch">查询</el-button>
            <el-button @click="handleReset">重置</el-button>
            <el-button :loading="loading || pluginCheckLoading" @click="loadDocuments">刷新</el-button>
          </div>
          <div class="toolbar-actions">
            <el-button v-if="canWrite" type="primary" @click="openCreateDialog">新增文档</el-button>
          </div>
        </div>

        <el-table :data="documents" border v-loading="loading" empty-text="当前条件下暂无知识库文档">
          <el-table-column prop="id" label="ID" width="72"/>
          <el-table-column v-if="isSysAdmin" prop="tenantId" label="租户" min-width="120"/>
          <el-table-column prop="title" label="文档标题" min-width="220" show-overflow-tooltip/>
          <el-table-column prop="source" label="知识来源" min-width="160" show-overflow-tooltip/>
          <el-table-column prop="version" label="版本" width="110">
            <template #default="scope">
              <el-tag v-if="scope.row.version" size="small" effect="plain">{{ scope.row.version }}</el-tag>
              <span v-else class="muted-text">未设置</span>
            </template>
          </el-table-column>
          <el-table-column label="状态" width="105">
            <template #default="scope">
              <el-tag :type="resolveStatusType(scope.row.status)" size="small">
                {{ resolveStatusText(scope.row.status) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="创建人" width="120" show-overflow-tooltip>
            <template #default="scope">{{ scope.row.createdBy || '-' }}</template>
          </el-table-column>
          <el-table-column label="更新时间" min-width="165">
            <template #default="scope">{{ formatDateTime(scope.row.updatedAt || scope.row.createdAt) }}</template>
          </el-table-column>
          <el-table-column label="操作" width="260" fixed="right">
            <template #default="scope">
              <el-button link type="primary" @click="openPreviewDrawer(scope.row)">预览</el-button>
              <template v-if="canWrite">
                <el-button link type="primary" @click="openEditDialog(scope.row)">编辑</el-button>
                <el-button
                  v-if="scope.row.status !== 'PUBLISHED'"
                  link
                  type="success"
                  :loading="actionLoadingId === scope.row.id"
                  @click="handlePublish(scope.row)"
                >
                  发布
                </el-button>
                <el-button
                  v-if="scope.row.status === 'PUBLISHED'"
                  link
                  type="warning"
                  :loading="actionLoadingId === scope.row.id"
                  @click="handleArchive(scope.row)"
                >
                  归档
                </el-button>
                <el-button
                  link
                  type="danger"
                  :loading="actionLoadingId === scope.row.id"
                  @click="handleDelete(scope.row)"
                >
                  删除
                </el-button>
              </template>
            </template>
          </el-table-column>
        </el-table>

        <div class="pagination">
          <el-pagination
            background
            layout="total, sizes, prev, pager, next"
            :total="total"
            :current-page="page"
            :page-size="size"
            :page-sizes="[10, 20, 50]"
            @size-change="handleSizeChange"
            @current-change="handlePageChange"
          />
        </div>
      </el-card>
    </template>

    <el-dialog
      v-model="dialogVisible"
      :title="editingDoc ? '编辑知识文档' : '新增知识文档'"
      width="820px"
      :close-on-click-modal="false"
    >
      <el-form label-width="96px">
        <el-form-item label="目标租户">
          <el-tag type="info">{{ editingDoc ? editingDoc.tenantId : (effectiveTenantId || '未选择') }}</el-tag>
        </el-form-item>
        <el-form-item label="文档标题" required>
          <el-input
            v-model="docForm.title"
            maxlength="200"
            show-word-limit
            placeholder="例如：2026 销售收入与回款率指标口径说明"
          />
        </el-form-item>
        <el-form-item label="知识来源" required>
          <el-input
            v-model="docForm.source"
            maxlength="120"
            show-word-limit
            placeholder="例如：财务部指标字典 / 运营制度手册"
          />
        </el-form-item>
        <el-form-item label="文档版本">
          <el-input
            v-model="docForm.version"
            maxlength="64"
            placeholder="例如：v1.0（发布时必填，用于问答溯源展示）"
          />
        </el-form-item>
        <el-form-item label="Markdown 正文" required>
          <div class="editor-toolbar">
            <el-radio-group v-model="editorViewMode" size="small">
              <el-radio-button value="edit">编辑</el-radio-button>
              <el-radio-button value="split">分栏预览</el-radio-button>
              <el-radio-button value="preview">纯预览</el-radio-button>
            </el-radio-group>
            <span class="editor-tip">支持标准 Markdown；HTML 原生标签已禁用以保障安全。</span>
          </div>
          <div class="editor-body" :class="`editor-body--${editorViewMode}`">
            <el-input
              v-if="editorViewMode !== 'preview'"
              v-model="docForm.content"
              type="textarea"
              :rows="12"
              maxlength="20000"
              show-word-limit
              placeholder="请输入清晰的口径定义、计算公式、统计范围与例外规则（支持 Markdown 标题与列表）"
            />
            <div
              v-if="editorViewMode !== 'edit'"
              class="markdown-preview"
              v-html="renderedEditorMarkdown"
            />
          </div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="handleSave">保存</el-button>
      </template>
    </el-dialog>

    <el-drawer
      v-model="previewDrawerVisible"
      title="知识文档详情"
      size="680px"
      destroy-on-close
    >
      <template v-if="previewDoc">
        <el-descriptions :column="2" border size="small" class="preview-meta">
          <el-descriptions-item label="标题" :span="2">{{ previewDoc.title }}</el-descriptions-item>
          <el-descriptions-item label="租户">{{ previewDoc.tenantId }}</el-descriptions-item>
          <el-descriptions-item label="状态">
            <el-tag :type="resolveStatusType(previewDoc.status)" size="small">
              {{ resolveStatusText(previewDoc.status) }}
            </el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="来源">{{ previewDoc.source }}</el-descriptions-item>
          <el-descriptions-item label="版本">{{ previewDoc.version || '未设置' }}</el-descriptions-item>
          <el-descriptions-item label="创建人">{{ previewDoc.createdBy || '-' }}</el-descriptions-item>
          <el-descriptions-item label="更新时间">
            {{ formatDateTime(previewDoc.updatedAt || previewDoc.createdAt) }}
          </el-descriptions-item>
        </el-descriptions>

        <div v-if="canWrite" class="preview-actions">
          <el-button size="small" @click="openEditDialog(previewDoc)">编辑文档</el-button>
          <el-button
            v-if="previewDoc.status !== 'PUBLISHED'"
            size="small"
            type="success"
            :loading="actionLoadingId === previewDoc.id"
            @click="handlePublish(previewDoc)"
          >
            发布生效
          </el-button>
          <el-button
            v-if="previewDoc.status === 'PUBLISHED'"
            size="small"
            type="warning"
            :loading="actionLoadingId === previewDoc.id"
            @click="handleArchive(previewDoc)"
          >
            归档下线
          </el-button>
        </div>

        <div class="markdown-preview markdown-preview--drawer" v-html="renderedPreviewMarkdown"/>
      </template>
    </el-drawer>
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

.page-desc code,
.plugin-alert code {
  padding: 1px 6px;
  border-radius: 4px;
  background: #f1f5f9;
  color: #0f172a;
}

.plugin-alert {
  margin-bottom: 16px;
}

.plugin-alert-action {
  margin-top: 8px;
}

.card {
  border-radius: 12px;
}

.toolbar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 16px;
}

.filters {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.toolbar-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.muted-text {
  color: #94a3b8;
  font-size: 12px;
}

.pagination {
  margin-top: 16px;
  display: flex;
  justify-content: flex-end;
}

.editor-toolbar {
  width: 100%;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 8px;
  flex-wrap: wrap;
}

.editor-tip {
  font-size: 12px;
  color: #64748b;
}

.editor-body {
  width: 100%;
  display: grid;
  gap: 12px;
}

.editor-body--split {
  grid-template-columns: 1fr 1fr;
}

.markdown-preview {
  border: 1px solid #e2e8f0;
  border-radius: 8px;
  background: #f8fafc;
  padding: 12px 14px;
  font-size: 13px;
  line-height: 1.7;
  color: #1e293b;
  min-height: 264px;
  max-height: 360px;
  overflow-y: auto;
  word-break: break-word;
}

.markdown-preview--drawer {
  min-height: 200px;
  max-height: calc(100vh - 280px);
}

.markdown-preview :deep(h1),
.markdown-preview :deep(h2),
.markdown-preview :deep(h3) {
  margin: 10px 0 6px;
  font-weight: 600;
  color: #0f172a;
}

.markdown-preview :deep(p) {
  margin: 0 0 8px;
}

.markdown-preview :deep(ul),
.markdown-preview :deep(ol) {
  padding-left: 20px;
  margin: 0 0 8px;
}

.markdown-preview :deep(pre) {
  background: #0f172a;
  color: #e2e8f0;
  padding: 10px;
  border-radius: 6px;
  overflow-x: auto;
}

.markdown-preview :deep(.md-empty) {
  color: #94a3b8;
}

.preview-meta {
  margin-bottom: 14px;
}

.preview-actions {
  display: flex;
  gap: 8px;
  margin-bottom: 14px;
}
</style>
