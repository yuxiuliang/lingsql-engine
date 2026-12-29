<script setup lang="ts">
import {computed, reactive, ref, shallowRef, watch} from 'vue';
import {ElMessage} from 'element-plus';
import {useAuthStore} from '@/store/auth';
import {AuditLogView, fetchAuditLogs, PageResult} from '@/api/audit';

const authStore = useAuthStore();
const logs = ref<AuditLogView[]>([]);
const loading = shallowRef(false);
const total = shallowRef(0);
const page = shallowRef(1);
const size = shallowRef(10);
const detailDrawerVisible = shallowRef(false);
const activeLog = ref<AuditLogView | null>(null);

const searchForm = reactive({
  userId: '',
  action: '',
  dateRange: [] as [Date, Date] | []
});

/**
 * 判断是否系统管理员。
 *
 * @author 余炘洋
 * @date 2026-01-26
 */
const isSysAdmin = computed(() => authStore.isSysAdmin);

/**
 * 当前选中租户ID。
 *
 * @author 余炘洋
 * @date 2026-01-26
 */
const activeTenantId = computed(() => {
  return isSysAdmin.value ? authStore.activeTenantId : authStore.tenantId;
});

/**
 * 当前租户范围展示文本。
 *
 * @author 余炘洋
 * @date 2026-01-26
 */
const tenantScopeLabel = computed(() => {
  if (isSysAdmin.value) {
    if (!activeTenantId.value) {
      return '全部';
    }
    return authStore.activeTenantName || activeTenantId.value;
  }
  return authStore.tenantName || authStore.tenantId || '当前租户';
});

/**
 * 格式化日期。
 *
 * @param value 日期
 * @return 格式化字符串
 * @author 余炘洋
 * @date 2026-01-26
 */
const formatDateTime = (value: Date): string => {
  const pad = (num: number) => String(num).padStart(2, '0');
  const year = value.getFullYear();
  const month = pad(value.getMonth() + 1);
  const day = pad(value.getDate());
  const hour = pad(value.getHours());
  const minute = pad(value.getMinutes());
  const second = pad(value.getSeconds());
  return `${year}-${month}-${day} ${hour}:${minute}:${second}`;
};

/**
 * 校验并解析正整数用户ID，避免非法输入发送 NaN 导致接口 400。
 *
 * @param raw 原始输入
 * @return 正整数、undefined（未填写）或 null（非法输入）
 */
const parsePositiveUserId = (raw: string): number | undefined | null => {
  const trimmed = raw.trim();
  if (!trimmed) {
    return undefined;
  }
  if (!/^[1-9]\d*$/.test(trimmed)) {
    return null;
  }
  const parsed = Number(trimmed);
  return Number.isSafeInteger(parsed) && parsed > 0 ? parsed : null;
};

/**
 * 获取查询时间范围。
 *
 * @return 起止时间
 * @author 余炘洋
 * @date 2026-01-26
 */
const resolveTimeRange = () => {
  if (searchForm.dateRange && searchForm.dateRange.length === 2) {
    const [start, end] = searchForm.dateRange as [Date, Date];
    return {
      startTime: formatDateTime(start),
      endTime: formatDateTime(end)
    };
  }
  return {startTime: undefined, endTime: undefined};
};

/**
 * 加载审计日志。
 *
 * @author 余炘洋
 * @date 2026-01-26
 */
const loadLogs = async () => {
  const parsedUserId = parsePositiveUserId(searchForm.userId);
  if (parsedUserId === null) {
    ElMessage.warning('用户ID必须为正整数');
    return;
  }
  loading.value = true;
  try {
    const {startTime, endTime} = resolveTimeRange();
    const result: PageResult<AuditLogView> = await fetchAuditLogs({
      tenantId: isSysAdmin.value ? activeTenantId.value || undefined : undefined,
      userId: parsedUserId,
      action: searchForm.action.trim() || undefined,
      startTime,
      endTime,
      page: page.value,
      size: size.value
    });
    logs.value = result.list || [];
    total.value = result.total || 0;
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '加载审计日志失败');
  } finally {
    loading.value = false;
  }
};

/**
 * 处理分页大小变化。
 *
 * @param val 新大小
 * @author 余炘洋
 * @date 2026-01-26
 */
const handleSizeChange = (val: number) => {
  page.value = 1;
  size.value = val;
  void loadLogs();
};

/**
 * 处理页码变化。
 *
 * @param val 新页码
 * @author 余炘洋
 * @date 2026-01-26
 */
const handlePageChange = (val: number) => {
  page.value = val;
  void loadLogs();
};

/**
 * 执行查询。
 *
 * @author 余炘洋
 * @date 2026-01-26
 */
const handleSearch = () => {
  page.value = 1;
  void loadLogs();
};

/**
 * 重置查询条件。
 */
const handleReset = () => {
  searchForm.userId = '';
  searchForm.action = '';
  searchForm.dateRange = [];
  handleSearch();
};

/**
 * 打开审计详情抽屉。
 *
 * @param row 审计日志记录
 */
const openDetailDrawer = (row: AuditLogView) => {
  activeLog.value = row;
  detailDrawerVisible.value = true;
};

/**
 * 美化展示审计详情 JSON，非 JSON 文本原样输出。
 */
const formattedDetail = computed(() => {
  const raw = activeLog.value?.detail;
  if (!raw || !raw.trim()) {
    return '（无详情）';
  }
  try {
    const parsed = JSON.parse(raw);
    return JSON.stringify(parsed, null, 2);
  } catch {
    return raw;
  }
});

/**
 * 复制详情文本。
 */
const handleCopyDetail = async () => {
  const raw = formattedDetail.value;
  if (!raw || raw === '（无详情）') {
    return;
  }
  try {
    await navigator.clipboard.writeText(raw);
    ElMessage.success('审计详情已复制');
  } catch {
    ElMessage.warning('当前环境不支持自动复制，请手动选择复制');
  }
};

watch(activeTenantId, () => {
  if (isSysAdmin.value) {
    handleSearch();
  }
});

void loadLogs();
</script>

<template>
  <div class="page">
    <div class="page-title">审计日志</div>
    <div class="page-desc">检索管理操作日志并查看结构化审计详情。</div>

    <el-card class="card" shadow="never">
      <div class="toolbar">
        <div class="filters">
          <div class="tenant-scope">
            当前范围：
            <el-tag size="small" :type="activeTenantId ? 'success' : 'info'">{{ tenantScopeLabel }}</el-tag>
          </div>
          <el-input
            v-model="searchForm.userId"
            placeholder="用户ID（正整数）"
            clearable
            style="width: 150px"
            @keyup.enter="handleSearch"
          />
          <el-input
            v-model="searchForm.action"
            placeholder="动作关键词"
            clearable
            style="width: 170px"
            @keyup.enter="handleSearch"
          />
          <el-date-picker
            v-model="searchForm.dateRange"
            type="datetimerange"
            range-separator="至"
            start-placeholder="开始时间"
            end-placeholder="结束时间"
          />
          <el-button type="primary" @click="handleSearch">查询</el-button>
          <el-button @click="handleReset">重置</el-button>
          <el-button @click="loadLogs">刷新</el-button>
        </div>
      </div>

      <el-table :data="logs" border v-loading="loading" empty-text="当前条件下暂无审计日志">
        <el-table-column prop="createTime" label="时间" min-width="160"/>
        <el-table-column prop="tenantId" label="租户" min-width="120"/>
        <el-table-column prop="username" label="账号" min-width="120"/>
        <el-table-column prop="action" label="动作" min-width="150"/>
        <el-table-column prop="resource" label="资源" min-width="120"/>
        <el-table-column prop="summary" label="摘要" min-width="240" show-overflow-tooltip/>
        <el-table-column prop="success" label="结果" width="90">
          <template #default="scope">
            <el-tag :type="scope.row.success === 1 ? 'success' : 'danger'">
              {{ scope.row.success === 1 ? '成功' : '失败' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="errorMessage" label="错误信息" min-width="180" show-overflow-tooltip/>
        <el-table-column prop="detail" label="详情" min-width="240" show-overflow-tooltip/>
        <el-table-column label="操作" width="110" fixed="right">
          <template #default="scope">
            <el-button link type="primary" @click="openDetailDrawer(scope.row)">查看详情</el-button>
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

    <el-drawer
      v-model="detailDrawerVisible"
      title="审计日志详情"
      size="620px"
      destroy-on-close
    >
      <template v-if="activeLog">
        <el-descriptions :column="2" border size="small" class="detail-descriptions">
          <el-descriptions-item label="日志 ID">{{ activeLog.id }}</el-descriptions-item>
          <el-descriptions-item label="执行结果">
            <el-tag size="small" :type="activeLog.success === 1 ? 'success' : 'danger'">
              {{ activeLog.success === 1 ? '成功' : '失败' }}
            </el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="租户">{{ activeLog.tenantId || '-' }}</el-descriptions-item>
          <el-descriptions-item label="操作时间">{{ activeLog.createTime || '-' }}</el-descriptions-item>
          <el-descriptions-item label="操作账号">{{ activeLog.username || '-' }}</el-descriptions-item>
          <el-descriptions-item label="用户 ID">{{ activeLog.userId ?? '-' }}</el-descriptions-item>
          <el-descriptions-item label="真实操作人 ID">{{ activeLog.realUserId ?? '-' }}</el-descriptions-item>
          <el-descriptions-item label="请求 IP">{{ activeLog.requestIp || '-' }}</el-descriptions-item>
          <el-descriptions-item label="操作动作">{{ activeLog.action || '-' }}</el-descriptions-item>
          <el-descriptions-item label="操作资源">{{ activeLog.resource || '-' }}</el-descriptions-item>
          <el-descriptions-item label="User-Agent" :span="2">
            {{ activeLog.userAgent || '-' }}
          </el-descriptions-item>
          <el-descriptions-item label="摘要" :span="2">
            {{ activeLog.summary || '-' }}
          </el-descriptions-item>
          <el-descriptions-item v-if="activeLog.errorMessage" label="错误信息" :span="2">
            <span class="error-text">{{ activeLog.errorMessage }}</span>
          </el-descriptions-item>
        </el-descriptions>

        <div class="detail-json-block">
          <div class="detail-json-header">
            <span class="detail-json-title">结构化详情（JSON）</span>
            <el-button link type="primary" :disabled="!activeLog.detail" @click="handleCopyDetail">
              复制详情
            </el-button>
          </div>
          <pre class="detail-json-body">{{ formattedDetail }}</pre>
        </div>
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

.card {
  border-radius: 12px;
}

.toolbar {
  margin-bottom: 16px;
}

.filters {
  display: flex;
  gap: 12px;
  flex-wrap: wrap;
  align-items: center;
}

.tenant-scope {
  display: flex;
  align-items: center;
  gap: 6px;
  color: #64748b;
}

.pagination {
  margin-top: 16px;
  display: flex;
  justify-content: flex-end;
}

.detail-descriptions {
  margin-bottom: 16px;
}

.error-text {
  color: #dc2626;
  word-break: break-word;
}

.detail-json-block {
  border: 1px solid #e2e8f0;
  border-radius: 10px;
  background: #f8fafc;
  overflow: hidden;
}

.detail-json-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 10px 14px;
  border-bottom: 1px solid #e2e8f0;
  background: #ffffff;
}

.detail-json-title {
  font-size: 13px;
  font-weight: 600;
  color: #0f172a;
}

.detail-json-body {
  margin: 0;
  padding: 14px;
  font-size: 12px;
  line-height: 1.6;
  color: #1e293b;
  white-space: pre-wrap;
  word-break: break-all;
  max-height: 420px;
  overflow-y: auto;
}
</style>
