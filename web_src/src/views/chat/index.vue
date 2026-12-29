<script setup lang="ts">
import {computed, nextTick, onBeforeUnmount, onMounted, ref, shallowRef, watch} from 'vue';
import {useRouter} from 'vue-router';
import {ElMessage, ElMessageBox} from 'element-plus';
import {
  askQuestion,
  ChatHistoryDetail,
  ChatHistoryItem,
  ChatHistoryMessage,
  ChatResult,
  ChatRunStatus,
  ChatTraceStep,
  deleteChatHistory,
  fetchChatHistory,
  fetchChatHistoryDetail,
  renameChatHistory
} from '@/api/chat';
import {fetchChatRuntimeConfig} from '@/api/config';
import {useAuthStore} from '@/store/auth';
import {useChatStore} from '@/store/chat';
import {collectAllColumns, formatCellValue} from '@/utils/chat-result-insight';
import {toCustomerFacingError} from '@/utils/customer-facing-error';
import {isAbortError} from '@/utils/request';
import ResultInsightPanel from '@/views/chat/ResultInsightPanel.vue';
import {renderSafeMarkdown} from '@/views/chat/markdown';

/**
 * 对话消息定义。
 *
 * @author 余炘洋
 * @date 2026-01-23
 */
interface ChatMessage {
  id: number;
  role: 'user' | 'assistant';
  content: string;
  sql?: string;
  data?: Array<Record<string, unknown>>;
  trace?: ChatTraceStep[];
  executionId?: string;
  runStatus?: ChatRunStatus;
  failureCode?: string;
  chartOption?: Record<string, unknown> | null;
  isError?: boolean;
  isNotice?: boolean;
  retryQuestion?: string;
}

const SAMPLE_QUESTIONS = [
  '统计近 30 天各业务分类的订单总量与金额排行',
  '查看本月每日核心指标趋势，并总结变化亮点',
  '对比各区域或渠道的数据分布，找出前 5 名',
  '汇总本周异常或待处理记录并按类型统计数量'
];

const ROLE_DISPLAY_MAP: Record<string, string> = {
  ARCHITECT: 'SQL 架构师',
  SQL_ARCHITECT: 'SQL 架构师',
  AUDITOR: '合规审计员',
  COMPLIANCE_AUDITOR: '合规审计员',
  ANALYST: '业务分析师',
  BUSINESS_ANALYST: '业务分析师',
  SYSTEM: '系统',
  ORCHESTRATOR: '系统编排'
};

const router = useRouter();
const authStore = useAuthStore();
const chatStore = useChatStore();

const question = shallowRef('');
const loading = shallowRef(false);
const historyLoading = shallowRef(false);
const messages = ref<ChatMessage[]>([]);
const messageSeed = shallowRef(1);
const drawerVisible = shallowRef(false);
const drawerSql = shallowRef('');
const sqlWrap = shallowRef(true);
const messageContainerRef = ref<HTMLDivElement | null>(null);
const questionInputRef = ref<{focus?: () => void} | null>(null);
const activeConversationId = shallowRef<string | null>(null);
const currentConversationId = shallowRef<string | null>(null);
const historyKeyword = shallowRef(chatStore.keyword || '');
const historyPage = shallowRef(chatStore.page || 1);
const historySize = shallowRef(chatStore.size || 10);
const isNarrowScreen = shallowRef(false);
const historyRequestSeq = shallowRef(0);
const sendRequestSeq = shallowRef(0);
const approvalRequired = shallowRef(false);
const expandedTraceMessageIds = ref<number[]>([]);
const pendingQuestionText = shallowRef('');

let activeAskController: AbortController | null = null;
let activeHistoryController: AbortController | null = null;

/**
 * 租户上下文与权限派生状态。
 */
const isSysAdmin = computed(() => authStore.isSysAdmin);
const effectiveTenantId = computed(() => (isSysAdmin.value ? authStore.activeTenantId : authStore.tenantId));
const tenantSelectionRequired = computed(() => isSysAdmin.value && !authStore.activeTenantId);
const canOpenApprovalWorkbench = computed(() => {
  return authStore.isSysAdmin && authStore.hasPermission('ADMIN:APPROVAL:READ');
});

/**
 * 问题最大长度。
 *
 * @author 余炘洋
 * @date 2026-01-23
 */
const resolveMaxQuestionLength = () => {
  const rawValue = Number(import.meta.env.VITE_CHAT_MAX_QUESTION_LENGTH);
  if (Number.isFinite(rawValue) && rawValue > 0) {
    return Math.floor(rawValue);
  }
  return 2000;
};
const maxQuestionLength = shallowRef(resolveMaxQuestionLength());

/**
 * 问题输入提示文案。
 *
 * @author 余炘洋
 * @date 2026-01-23
 */
const questionPlaceholder = computed(() => {
  if (tenantSelectionRequired.value) {
    return '请先在页面右上角选择目标租户后再发起问数';
  }
  return `请输入你的业务问题，回车发送，Shift+Enter 换行（最多${maxQuestionLength.value}字）`;
});

/**
 * 加载聊天运行时配置（失败静默使用默认值，不打扰业务用户）。
 *
 * @author 余炘洋
 * @date 2026-01-23
 */
const loadChatRuntimeConfig = async () => {
  try {
    const config = await fetchChatRuntimeConfig();
    if (config?.maxQuestionLength && config.maxQuestionLength > 0) {
      maxQuestionLength.value = config.maxQuestionLength;
    }
  } catch {
    // 静默降级至默认输入上限
  }
};

/**
 * 生成唯一消息ID。
 *
 * @return 消息ID
 * @author 余炘洋
 * @date 2026-01-23
 */
const nextMessageId = () => {
  const value = messageSeed.value;
  messageSeed.value += 1;
  return value;
};

/**
 * 中止当前正在等待的问答请求，防止会话串线或卸载后回调污染状态。
 *
 * @param invalidateSeq 是否推进请求序号以丢弃过期回调
 * @author 余炘洋
 * @date 2026-12-29
 */
const abortPendingAsk = (invalidateSeq = true) => {
  if (invalidateSeq) {
    sendRequestSeq.value += 1;
  }
  if (activeAskController) {
    activeAskController.abort();
    activeAskController = null;
  }
  loading.value = false;
};

/**
 * 中止在途的历史详情请求。
 */
const abortPendingHistoryDetail = () => {
  if (activeHistoryController) {
    activeHistoryController.abort();
    activeHistoryController = null;
  }
};

/**
 * 判断消息是否处于等待人工审批状态（避免将已续跑完成的审批历史误判为待审批）。
 */
const isAwaitingApproval = (message: Pick<ChatMessage, 'runStatus' | 'trace' | 'sql' | 'data'>): boolean => {
  const status = (message.runStatus || '').toUpperCase();
  if (status === 'AWAITING_APPROVAL' || status === 'PENDING_APPROVAL') {
    return true;
  }
  if (status) {
    return false;
  }
  if (shouldShowSql(message.sql) || (message.data && message.data.length > 0)) {
    return false;
  }
  const finalStep = resolveFinalTraceStep(message.trace);
  if (!finalStep) {
    return false;
  }
  const stepStatus = (finalStep.status || '').toUpperCase();
  const title = finalStep.title || '';
  return (
    stepStatus === 'AWAITING_APPROVAL' ||
    stepStatus === 'PENDING_APPROVAL' ||
    stepStatus === 'PENDING' ||
    title.includes('已提交人工审批') ||
    title.includes('等待人工审批')
  );
};

/**
 * 判断消息是否为降级完成状态。
 */
const isDegradedMessage = (message: Pick<ChatMessage, 'runStatus'>): boolean => {
  const status = (message.runStatus || '').toUpperCase();
  return status === 'DEGRADED' || status === 'SUCCEEDED_WITH_DEGRADATION';
};

/**
 * 判断消息是否为未完成/失败状态。
 */
const isFailedMessage = (message: Pick<ChatMessage, 'runStatus' | 'trace' | 'isError' | 'sql'>): boolean => {
  if (message.isError) {
    return true;
  }
  const status = (message.runStatus || '').toUpperCase();
  if (status === 'FAILED') {
    return true;
  }
  if (isErrorSql(message.sql)) {
    return true;
  }
  const finalStep = resolveFinalTraceStep(message.trace);
  return (finalStep?.status || '').toUpperCase() === 'FAILURE';
};

/**
 * 统一判断轨迹是否应默认展开：仅发生自愈重试、未完成异常或等待审批时展开；
 * 正常首轮完成时保持折叠，突出答复正文、指标与图表。
 */
const shouldAutoExpandTrace = (message: ChatMessage): boolean => {
  if (!shouldShowTrace(message.trace)) {
    return false;
  }
  return hasSelfHealing(message.trace) || isFailedMessage(message) || isAwaitingApproval(message);
};

/**
 * 将历史详情转换为前端消息列表。
 *
 * @param detail 历史详情
 * @return 消息列表
 * @author 余炘洋
 * @date 2026-04-10
 */
const buildMessagesFromDetail = (detail: ChatHistoryDetail): ChatMessage[] => {
  const historyMessages = detail.messages || [];
  if (historyMessages.length > 0) {
    return historyMessages.map((message: ChatHistoryMessage) => ({
      id: nextMessageId(),
      role: message.role,
      content: message.content,
      sql: message.sql,
      data: message.data || [],
      trace: message.trace || [],
      executionId: message.executionId,
      runStatus: message.runStatus,
      failureCode: message.failureCode,
      chartOption: message.chartOption ?? null
    }));
  }
  return [
    {id: nextMessageId(), role: 'user', content: detail.question},
    {
      id: nextMessageId(),
      role: 'assistant',
      content: detail.answer,
      sql: detail.sql,
      data: detail.data || [],
      trace: detail.trace || [],
      executionId: detail.executionId,
      runStatus: detail.runStatus,
      failureCode: detail.failureCode,
      chartOption: detail.chartOption ?? null
    }
  ];
};

/**
 * 历史回放时按统一策略决定最后一条带轨迹助手消息是否展开。
 *
 * @author 余炘洋
 * @date 2026-04-10
 */
const syncHistoryTraceExpansion = () => {
  const target = [...messages.value]
    .reverse()
    .find((message) => message.role === 'assistant' && shouldShowTrace(message.trace));
  expandedTraceMessageIds.value = target && shouldAutoExpandTrace(target) ? [target.id] : [];
};

/**
 * 判断是否需要展示 SQL 入口。
 *
 * @param sql SQL 文本
 * @return 是否展示
 * @author 余炘洋
 * @date 2026-01-23
 */
const shouldShowSql = (sql?: string) => {
  return !!sql && sql !== 'ERROR:NO_SCHEMA_MATCH' && !sql.startsWith('ERROR:');
};

/**
 * 判断是否展示「0 行空结果」提示。
 */
const shouldShowZeroRowNotice = (message: ChatMessage): boolean => {
  return (
    message.role === 'assistant' &&
    !message.isError &&
    !message.isNotice &&
    !isAwaitingApproval(message) &&
    !isFailedMessage(message) &&
    shouldShowSql(message.sql) &&
    (!message.data || message.data.length === 0)
  );
};

/**
 * 判断是否为异常记录。
 *
 * @param sql SQL 文本
 * @return 是否异常
 * @author 余炘洋
 * @date 2026-01-23
 */
const isErrorSql = (sql?: string) => {
  return !!sql && sql.startsWith('ERROR:');
};

/**
 * 打开 SQL 抽屉展示。
 *
 * @param sql SQL 文本
 * @author 余炘洋
 * @date 2026-01-23
 */
const openSqlDrawer = (sql?: string) => {
  if (!sql) {
    return;
  }
  drawerSql.value = sql;
  drawerVisible.value = true;
};

/**
 * 复制文本至剪贴板（含非安全上下文兜底）。
 */
const copyText = async (text: string, successTip: string) => {
  if (!text) {
    return;
  }
  try {
    if (navigator.clipboard && typeof navigator.clipboard.writeText === 'function') {
      await navigator.clipboard.writeText(text);
      ElMessage.success(successTip);
      return;
    }
  } catch {
    // 走 textarea 兜底复制
  }
  try {
    const textarea = document.createElement('textarea');
    textarea.value = text;
    textarea.setAttribute('readonly', 'true');
    textarea.style.position = 'fixed';
    textarea.style.opacity = '0';
    document.body.appendChild(textarea);
    textarea.select();
    const ok = document.execCommand('copy');
    document.body.removeChild(textarea);
    if (ok) {
      ElMessage.success(successTip);
      return;
    }
  } catch {
    // ignore
  }
  ElMessage.warning('浏览器未授权剪贴板，请手动选中复制');
};

/**
 * 判断是否存在执行轨迹。
 *
 * @param trace 执行轨迹
 * @return 是否存在
 * @author 余炘洋
 * @date 2026-04-07
 */
const shouldShowTrace = (trace?: ChatTraceStep[]) => {
  return !!trace && trace.length > 0;
};

/**
 * 获取最大尝试轮次。
 */
const resolveMaxAttempt = (trace?: ChatTraceStep[]): number => {
  return (trace || []).reduce((max, step) => Math.max(max, step.attempt || 1), 1);
};

/**
 * 判断是否触发自愈重试。
 *
 * @param trace 执行轨迹
 * @return 是否触发
 * @author 余炘洋
 * @date 2026-04-07
 */
const hasSelfHealing = (trace?: ChatTraceStep[]) => {
  return resolveMaxAttempt(trace) > 1;
};

/**
 * 判断轨迹是否展开。
 *
 * @param messageId 消息ID
 * @return 是否展开
 * @author 余炘洋
 * @date 2026-04-07
 */
const isTraceExpanded = (messageId: number) => {
  return expandedTraceMessageIds.value.includes(messageId);
};

/**
 * 展开执行轨迹。
 *
 * @param messageId 消息ID
 * @author 余炘洋
 * @date 2026-04-07
 */
const expandTrace = (messageId: number) => {
  if (isTraceExpanded(messageId)) {
    return;
  }
  expandedTraceMessageIds.value = [...expandedTraceMessageIds.value, messageId];
};

/**
 * 切换执行轨迹面板。
 *
 * @param messageId 消息ID
 * @author 余炘洋
 * @date 2026-04-07
 */
const toggleTrace = (messageId: number) => {
  if (isTraceExpanded(messageId)) {
    expandedTraceMessageIds.value = expandedTraceMessageIds.value.filter((id) => id !== messageId);
    return;
  }
  expandTrace(messageId);
};

/**
 * 获取最终轨迹步骤。
 *
 * @param trace 执行轨迹
 * @return 最终步骤
 * @author 余炘洋
 * @date 2026-04-07
 */
const resolveFinalTraceStep = (trace?: ChatTraceStep[]) => {
  return [...(trace || [])].reverse().find((step) => step.type === 'FINAL');
};

/**
 * 解析轨迹摘要（准确区分待审批、降级、多轮自愈、失败与首轮完成）。
 */
const resolveTraceSummary = (message: ChatMessage) => {
  if (!shouldShowTrace(message.trace)) {
    return '';
  }
  if (isAwaitingApproval(message)) {
    return '待审批';
  }
  const maxAttempt = resolveMaxAttempt(message.trace);
  if (isFailedMessage(message)) {
    return maxAttempt > 1 ? `重试未通过（${maxAttempt}轮）` : '未完成';
  }
  if (isDegradedMessage(message)) {
    return maxAttempt > 1 ? `已自愈·降级（${maxAttempt}轮）` : '已降级完成';
  }
  if (maxAttempt > 1) {
    return `已自愈（${maxAttempt}轮）`;
  }
  return '首轮完成';
};

/**
 * 解析轨迹摘要样式类。
 */
const resolveTraceChipClass = (message: ChatMessage) => {
  if (isAwaitingApproval(message) || isDegradedMessage(message)) {
    return 'warning';
  }
  if (isFailedMessage(message)) {
    return 'failure';
  }
  return 'success';
};

/**
 * 解析轨迹面板副标题。
 */
const resolveTraceCaption = (message: ChatMessage) => {
  if (!shouldShowTrace(message.trace)) {
    return '';
  }
  if (isAwaitingApproval(message)) {
    return '已提交人工审批，审批通过并续跑前不调用模型、不执行 SQL';
  }
  const maxAttempt = resolveMaxAttempt(message.trace);
  if (isFailedMessage(message)) {
    return maxAttempt > 1
      ? `已自动纠错尝试 ${maxAttempt} 轮，仍未能通过校验或执行`
      : '首轮安全校验或查询执行未完成，请按提示调整问法';
  }
  if (isDegradedMessage(message)) {
    return '核心查询已完成，分析解读阶段使用了安全降级答复';
  }
  if (maxAttempt > 1) {
    return `经过 ${maxAttempt - 1} 次自动纠错后已完成查询`;
  }
  return '首轮链路已直接完成';
};

/**
 * 解析步骤类型标签。
 *
 * @param type 步骤类型
 * @return 标签
 * @author 余炘洋
 * @date 2026-04-07
 */
const resolveTraceTypeLabel = (type?: string) => {
  if (type === 'THOUGHT') {
    return '规划';
  }
  if (type === 'ACTION') {
    return '执行';
  }
  if (type === 'OBSERVATION') {
    return '校验';
  }
  if (type === 'FINAL') {
    return '结果';
  }
  return '阶段';
};

/**
 * 解析公开角色展示名。
 */
const resolveTraceRoleLabel = (role?: string): string => {
  if (!role || !role.trim()) {
    return '';
  }
  const normalized = role.trim().toUpperCase();
  return ROLE_DISPLAY_MAP[normalized] || role.trim();
};

/**
 * 格式化公开步骤耗时。
 */
const formatTraceDuration = (durationMs?: number): string => {
  if (typeof durationMs !== 'number' || !Number.isFinite(durationMs) || durationMs < 0) {
    return '';
  }
  if (durationMs >= 1000) {
    return `${(durationMs / 1000).toFixed(1)} s`;
  }
  return `${Math.round(durationMs)} ms`;
};

/**
 * 解析步骤状态标签。
 *
 * @param status 状态
 * @return 标签
 * @author 余炘洋
 * @date 2026-04-07
 */
const resolveTraceStatusLabel = (status?: string) => {
  const normalized = (status || '').toUpperCase();
  if (normalized === 'SUCCESS') {
    return '完成';
  }
  if (normalized === 'FAILURE') {
    return '异常';
  }
  if (normalized === 'PENDING' || normalized === 'PENDING_APPROVAL' || normalized === 'AWAITING_APPROVAL') {
    return '待审批';
  }
  if (normalized === 'DEGRADED' || normalized === 'SUCCEEDED_WITH_DEGRADATION') {
    return '已降级';
  }
  if (normalized === 'SKIPPED') {
    return '已跳过';
  }
  if (normalized === 'INFO') {
    return '记录';
  }
  return '已记录';
};

/**
 * 解析步骤状态样式类。
 *
 * @param status 状态
 * @return 样式类
 * @author 余炘洋
 * @date 2026-04-07
 */
const resolveTraceStatusClass = (status?: string) => {
  const normalized = (status || '').toUpperCase();
  if (normalized === 'FAILURE') {
    return 'failure';
  }
  if (normalized === 'SUCCESS') {
    return 'success';
  }
  if (
    normalized === 'PENDING' ||
    normalized === 'PENDING_APPROVAL' ||
    normalized === 'AWAITING_APPROVAL' ||
    normalized === 'DEGRADED'
  ) {
    return 'warning';
  }
  return 'info';
};

/**
 * 解析步骤类型样式类。
 *
 * @param type 类型
 * @return 样式类
 * @author 余炘洋
 * @date 2026-04-07
 */
const resolveTraceTypeClass = (type?: string) => {
  return (type || 'TRACE').toLowerCase();
};

/**
 * 解析轮次标签。
 *
 * @param attempt 轮次
 * @return 标签
 * @author 余炘洋
 * @date 2026-04-07
 */
const resolveAttemptLabel = (attempt?: number) => {
  if (!attempt || attempt <= 1) {
    return '首轮';
  }
  return `纠错第${attempt}轮`;
};

/**
 * 解析表格全量列名（合并稀疏行键集合）。
 */
const resolveColumns = (rows?: Array<Record<string, unknown>>): string[] => {
  return collectAllColumns(rows);
};

/**
 * 格式化结果表格单元格。
 */
const formatTableCell = (_row: Record<string, unknown>, _column: unknown, cellValue: unknown): string => {
  return formatCellValue(cellValue);
};

/**
 * 滚动到最新消息。
 *
 * @author 余炘洋
 * @date 2026-01-23
 */
const scrollToBottom = async () => {
  await nextTick();
  const container = messageContainerRef.value;
  if (container) {
    container.scrollTop = container.scrollHeight;
  }
};

/**
 * 初始化历史记录。
 *
 * @author 余炘洋
 * @date 2026-01-23
 */
const loadHistory = async () => {
  if (tenantSelectionRequired.value) {
    chatStore.reset();
    return;
  }
  try {
    const history = await fetchChatHistory({
      page: historyPage.value,
      size: historySize.value,
      keyword: historyKeyword.value.trim()
    });
    chatStore.setHistoryPage({
      list: history.list,
      total: history.total,
      page: history.page,
      size: history.size,
      keyword: historyKeyword.value.trim()
    });
  } catch (error) {
    if (isAbortError(error)) {
      return;
    }
    ElMessage.error(toCustomerFacingError(error instanceof Error ? error.message : '加载历史记录失败'));
  }
};

/**
 * 创建新对话。
 *
 * @author 余炘洋
 * @date 2026-01-23
 */
const startNewChat = () => {
  abortPendingAsk(true);
  abortPendingHistoryDetail();
  historyRequestSeq.value += 1;
  historyLoading.value = false;
  messages.value = [];
  expandedTraceMessageIds.value = [];
  question.value = '';
  pendingQuestionText.value = '';
  activeConversationId.value = null;
  currentConversationId.value = null;
  drawerVisible.value = false;
  drawerSql.value = '';
};

/**
 * 加载历史记录详情。
 *
 * @param item 历史记录
 * @author 余炘洋
 * @date 2026-01-23
 */
const loadHistoryDetail = async (item: ChatHistoryItem) => {
  abortPendingAsk(true);
  abortPendingHistoryDetail();
  const requestSeq = historyRequestSeq.value + 1;
  historyRequestSeq.value = requestSeq;
  historyLoading.value = true;
  activeConversationId.value = item.conversationId;
  const controller = new AbortController();
  activeHistoryController = controller;
  try {
    const detail: ChatHistoryDetail = await fetchChatHistoryDetail(item.id, {signal: controller.signal});
    if (requestSeq !== historyRequestSeq.value || activeConversationId.value !== item.conversationId) {
      return;
    }
    currentConversationId.value = detail.conversationId || item.conversationId;
    messages.value = buildMessagesFromDetail(detail);
    syncHistoryTraceExpansion();
    await scrollToBottom();
  } catch (error) {
    if (isAbortError(error)) {
      return;
    }
    if (requestSeq === historyRequestSeq.value) {
      ElMessage.error(toCustomerFacingError(error instanceof Error ? error.message : '加载历史详情失败'));
    }
  } finally {
    if (activeHistoryController === controller) {
      activeHistoryController = null;
    }
    if (requestSeq === historyRequestSeq.value) {
      historyLoading.value = false;
    }
  }
};

/**
 * 停止当前页面等待。
 */
const handleStopWaiting = () => {
  if (!loading.value) {
    return;
  }
  const stoppedQuestion = pendingQuestionText.value;
  abortPendingAsk(true);
  messages.value.push({
    id: nextMessageId(),
    role: 'assistant',
    content: '已停止页面等待（仅结束前端等待状态；如问题已送达服务端，可稍后刷新左侧会话历史查看处理结果）。',
    isNotice: true,
    retryQuestion: stoppedQuestion || undefined
  });
  scrollToBottom();
};

/**
 * 将示例问题或失败问题填回输入框并聚焦。
 */
const fillQuestionInput = async (text: string) => {
  if (!text) {
    return;
  }
  question.value = text;
  await nextTick();
  questionInputRef.value?.focus?.();
};

/**
 * 输入框键盘事件：严格过滤中文 IME 组合输入态，防止确认候选词时误发送。
 */
const handleInputKeydown = (rawEvent: KeyboardEvent | Event) => {
  const event = rawEvent as KeyboardEvent;
  if (event.key !== 'Enter') {
    return;
  }
  if (event.shiftKey || event.ctrlKey || event.metaKey || event.altKey) {
    return;
  }
  if (event.isComposing || event.keyCode === 229) {
    return;
  }
  event.preventDefault();
  handleSend();
};

/**
 * 发送问题并追加对话结果。
 *
 * @param overrideQuestion 可选重试问题内容
 * @author 余炘洋
 * @date 2026-01-23
 */
const handleSend = async (overrideQuestion?: string) => {
  if (loading.value) {
    return;
  }
  if (tenantSelectionRequired.value) {
    ElMessage.warning('请先在页面右上角选择目标租户');
    return;
  }
  const content = (typeof overrideQuestion === 'string' ? overrideQuestion : question.value).trim();
  if (!content) {
    ElMessage.warning('请输入问题');
    return;
  }
  if (content.length > maxQuestionLength.value) {
    ElMessage.warning(`问题长度不能超过${maxQuestionLength.value}字`);
    return;
  }

  const reqSeq = sendRequestSeq.value + 1;
  sendRequestSeq.value = reqSeq;
  const controller = new AbortController();
  activeAskController = controller;
  pendingQuestionText.value = content;

  messages.value.push({id: nextMessageId(), role: 'user', content});
  if (typeof overrideQuestion !== 'string') {
    question.value = '';
  }
  loading.value = true;
  await scrollToBottom();

  try {
    const result: ChatResult = await askQuestion(
      {
        question: content,
        conversationId: currentConversationId.value || undefined,
        approvalRequired: approvalRequired.value ? true : undefined
      },
      {
        signal: controller.signal
      }
    );
    if (reqSeq !== sendRequestSeq.value) {
      return;
    }
    const assistantMessage: ChatMessage = {
      id: nextMessageId(),
      role: 'assistant',
      content: result.answer,
      sql: result.sql,
      data: result.data || [],
      trace: result.trace || [],
      executionId: result.executionId,
      runStatus: result.runStatus,
      failureCode: result.failureCode,
      chartOption: result.chartOption ?? null
    };
    messages.value.push(assistantMessage);
    currentConversationId.value = result.conversationId || currentConversationId.value;
    activeConversationId.value = currentConversationId.value;
    if (shouldAutoExpandTrace(assistantMessage)) {
      expandTrace(assistantMessage.id);
    }
    await loadHistory();
  } catch (error) {
    if (reqSeq !== sendRequestSeq.value || isAbortError(error)) {
      return;
    }
    const rawMessage = error instanceof Error ? error.message : '请求失败';
    messages.value.push({
      id: nextMessageId(),
      role: 'assistant',
      content: toCustomerFacingError(rawMessage),
      isError: true,
      retryQuestion: content
    });
  } finally {
    if (activeAskController === controller) {
      activeAskController = null;
    }
    if (reqSeq === sendRequestSeq.value) {
      loading.value = false;
      pendingQuestionText.value = '';
      await scrollToBottom();
    }
  }
};

/**
 * 跳转至人工审批工作台。
 */
const goApprovalWorkbench = () => {
  router.push('/approval');
};

/**
 * 重命名历史记录。
 *
 * @param item 历史记录
 * @author 余炘洋
 * @date 2026-01-23
 */
const handleRename = async (item: ChatHistoryItem) => {
  try {
    const {value} = await ElMessageBox.prompt('请输入新的标题', '重命名历史记录', {
      confirmButtonText: '保存',
      cancelButtonText: '取消',
      inputValue: item.question || '',
      inputPlaceholder: '输入新标题'
    }) as {value: string};
    if (!value || !value.trim()) {
      ElMessage.warning('标题不能为空');
      return;
    }
    const updated = await renameChatHistory(item.id, value.trim());
    chatStore.renameHistory(item.id, updated.question);
    ElMessage.success('历史记录已更新');
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') {
      ElMessage.error(toCustomerFacingError(error instanceof Error ? error.message : '更新失败'));
    }
  }
};

/**
 * 删除历史记录。
 *
 * @param item 历史记录
 * @author 余炘洋
 * @date 2026-01-23
 */
const handleDelete = async (item: ChatHistoryItem) => {
  try {
    await ElMessageBox.confirm('确认删除该历史记录？', '提示', {type: 'warning'});
    await deleteChatHistory(item.id);
    chatStore.removeHistory(item.id);
    if (activeConversationId.value === item.conversationId) {
      startNewChat();
    }
    if (chatStore.historyList.length === 0 && historyPage.value > 1) {
      historyPage.value -= 1;
      await loadHistory();
    }
    ElMessage.success('历史记录已删除');
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') {
      ElMessage.error(toCustomerFacingError(error instanceof Error ? error.message : '删除失败'));
    }
  }
};

/**
 * 截断问题文本。
 *
 * @param text 文本
 * @return 截断文本
 * @author 余炘洋
 * @date 2026-01-23
 */
const truncateQuestion = (text: string) => {
  if (!text) {
    return '';
  }
  return text.length > 15 ? `${text.slice(0, 15)}...` : text;
};

/**
 * 执行历史搜索。
 *
 * @author 余炘洋
 * @date 2026-01-23
 */
const handleSearch = async () => {
  historyPage.value = 1;
  await loadHistory();
};

/**
 * 切换分页。
 *
 * @param page 页码
 * @author 余炘洋
 * @date 2026-01-23
 */
const handlePageChange = async (page: number) => {
  historyPage.value = page;
  await loadHistory();
};

/**
 * 历史记录项键盘交互处理。
 *
 * @param event 键盘事件
 * @param item 历史记录
 * @author 余炘洋
 * @date 2026-02-28
 */
const handleHistoryItemKeydown = (event: KeyboardEvent, item: ChatHistoryItem) => {
  if (event.key === 'Enter' || event.key === ' ') {
    event.preventDefault();
    loadHistoryDetail(item);
  }
};

/**
 * 同步视口状态。
 *
 * @author 余炘洋
 * @date 2026-02-28
 */
const syncViewport = () => {
  isNarrowScreen.value = window.innerWidth <= 980;
};

const drawerSize = computed(() => (isNarrowScreen.value ? '92%' : '40%'));

watch(
  () => messages.value.length,
  () => {
    scrollToBottom();
  }
);

watch(effectiveTenantId, (nextTenantId, previousTenantId) => {
  if (nextTenantId === previousTenantId) {
    return;
  }
  startNewChat();
  chatStore.reset();
  historyPage.value = 1;
  historyKeyword.value = '';
  if (nextTenantId) {
    loadHistory();
  }
});

onMounted(() => {
  if (!tenantSelectionRequired.value) {
    loadHistory();
  }
  loadChatRuntimeConfig();
  syncViewport();
  window.addEventListener('resize', syncViewport);
});

onBeforeUnmount(() => {
  abortPendingAsk(true);
  abortPendingHistoryDetail();
  window.removeEventListener('resize', syncViewport);
});
</script>

<template>
  <div class="chat-shell">
    <aside class="history-panel">
      <div class="history-header">
        <div>
          <div class="history-title">最近会话</div>
          <div class="history-subtitle">按对话归档</div>
        </div>
        <el-button class="new-chat-button" :disabled="tenantSelectionRequired" @click="startNewChat">
          + 开启新对话
        </el-button>
      </div>
      <div class="history-search">
        <el-input
          v-model="historyKeyword"
          size="small"
          clearable
          :disabled="tenantSelectionRequired"
          placeholder="搜索会话标题"
          @keyup.enter="handleSearch"
          @clear="handleSearch"
        />
        <el-button size="small" class="search-button" :disabled="tenantSelectionRequired" @click="handleSearch">
          搜索
        </el-button>
      </div>
      <div class="history-list">
        <div
          v-for="item in chatStore.historyList"
          :key="item.conversationId"
          class="history-item"
          :class="{active: item.conversationId === activeConversationId}"
          role="button"
          tabindex="0"
          :aria-current="item.conversationId === activeConversationId ? 'true' : 'false'"
          :aria-label="`打开历史记录：${truncateQuestion(item.question)}`"
          @click="loadHistoryDetail(item)"
          @keydown="handleHistoryItemKeydown($event, item)"
        >
          <div class="history-text" :title="item.question">{{ truncateQuestion(item.question) }}</div>
          <el-tag v-if="isErrorSql(item.sql)" size="small" type="danger" effect="dark">异常</el-tag>
          <div class="history-actions">
            <button
              class="icon-button"
              type="button"
              title="重命名"
              aria-label="重命名历史记录"
              @click.stop="handleRename(item)"
            >
              <svg viewBox="0 0 24 24" aria-hidden="true">
                <path
                  d="M4 17.25V20h2.75L19.81 6.94l-2.75-2.75L4 17.25zm15.71-9.04a1 1 0 0 0 0-1.41l-2.5-2.5a1 1 0 0 0-1.41 0l-1.83 1.83 3.91 3.91 1.83-1.83z"
                />
              </svg>
            </button>
            <button
              class="icon-button danger"
              type="button"
              title="删除"
              aria-label="删除历史记录"
              @click.stop="handleDelete(item)"
            >
              <svg viewBox="0 0 24 24" aria-hidden="true">
                <path d="M6 7h12l-1 13H7L6 7zm3-3h6l1 2H8l1-2z"/>
              </svg>
            </button>
          </div>
        </div>
        <el-empty
          v-if="!chatStore.historyList.length"
          :description="tenantSelectionRequired ? '请先选择租户' : '暂无会话记录'"
        />
      </div>
      <el-pagination
        v-if="chatStore.total > 0"
        class="history-pagination"
        size="small"
        :total="chatStore.total"
        :page-size="historySize"
        :current-page="historyPage"
        layout="prev, pager, next"
        @current-change="handlePageChange"
      />
    </aside>

    <section class="chat-panel">
      <el-alert
        v-if="tenantSelectionRequired"
        class="tenant-guide-alert"
        type="warning"
        show-icon
        :closable="false"
        title="当前尚未选择目标租户"
        description="系统管理员请先在顶部右侧下拉框中选择要问数的租户，选择后将自动加载对应租户的历史会话。"
      />

      <div ref="messageContainerRef" class="chat-messages">
        <div v-for="message in messages" :key="message.id" class="bubble-row" :class="message.role">
          <div class="bubble-avatar">
            <div class="avatar-circle" :class="message.role">{{ message.role === 'user' ? 'U' : '语' }}</div>
          </div>
          <div
            class="bubble"
            :class="{
              'error-bubble': message.isError,
              'notice-bubble': message.isNotice,
              'approval-bubble': message.role === 'assistant' && isAwaitingApproval(message)
            }"
          >
            <div class="bubble-role-row">
              <span class="bubble-role">{{ message.role === 'user' ? '用户' : '语数' }}</span>
              <span v-if="message.isError" class="bubble-badge error">查询未完成</span>
              <span v-else-if="message.isNotice" class="bubble-badge info">已停止等待</span>
              <span v-else-if="message.role === 'assistant' && isAwaitingApproval(message)" class="bubble-badge warning">
                等待人工审批
              </span>
              <span v-else-if="message.role === 'assistant' && isDegradedMessage(message)" class="bubble-badge warning">
                降级答复
              </span>
            </div>

            <div v-if="message.role === 'user'" class="bubble-content plain-text">{{ message.content }}</div>
            <div v-else class="bubble-content markdown-body" v-html="renderSafeMarkdown(message.content)"></div>

            <div v-if="message.role === 'assistant' && isAwaitingApproval(message)" class="approval-status-card">
              <div class="approval-status-title">当前提问已提交人工审批</div>
              <div class="approval-status-desc">
                审批通过并续跑前不会调用模型，也不会执行任何 SQL。
                <span v-if="message.executionId" class="approval-exec-id">执行编号：{{ message.executionId }}</span>
              </div>
              <div v-if="canOpenApprovalWorkbench" class="approval-status-actions">
                <el-button size="small" type="warning" plain @click="goApprovalWorkbench">
                  前往人工审批工作台
                </el-button>
              </div>
            </div>

            <div v-if="message.role === 'assistant' && (message.isError || message.isNotice) && message.retryQuestion" class="retry-actions">
              <el-button size="small" type="primary" plain :disabled="loading" @click="handleSend(message.retryQuestion)">
                重新发送
              </el-button>
              <el-button size="small" text @click="fillQuestionInput(message.retryQuestion)">
                填回输入框修改
              </el-button>
            </div>

            <div
              v-if="message.role === 'assistant' && !message.isError && !message.isNotice"
              class="assistant-actions"
            >
              <button
                v-if="shouldShowSql(message.sql)"
                type="button"
                class="action-link"
                @click="openSqlDrawer(message.sql)"
              >
                查看执行 SQL
              </button>
              <button
                v-if="shouldShowTrace(message.trace)"
                type="button"
                class="action-link"
                @click="toggleTrace(message.id)"
              >
                {{ isTraceExpanded(message.id) ? '收起执行轨迹' : '查看执行轨迹' }}
              </button>
              <button
                v-if="message.content"
                type="button"
                class="action-link"
                @click="copyText(message.content, '答复内容已复制')"
              >
                复制答复
              </button>
              <span
                v-if="shouldShowTrace(message.trace)"
                class="trace-chip"
                :class="resolveTraceChipClass(message)"
              >
                {{ resolveTraceSummary(message) }}
              </span>
            </div>

            <div
              v-if="message.role === 'assistant' && shouldShowTrace(message.trace) && isTraceExpanded(message.id)"
              class="trace-section"
            >
              <div class="trace-panel-header">
                <div>
                  <div class="trace-panel-title">智能链路</div>
                  <div class="trace-panel-caption">{{ resolveTraceCaption(message) }}</div>
                </div>
              </div>
              <div class="trace-timeline">
                <div
                  v-for="(step, index) in message.trace"
                  :key="`${message.id}-${index}-${step.title}`"
                  class="trace-step"
                  :class="[resolveTraceStatusClass(step.status), resolveTraceTypeClass(step.type)]"
                >
                  <div class="trace-marker"></div>
                  <div class="trace-card">
                    <div class="trace-card-header">
                      <span class="trace-type">{{ resolveTraceTypeLabel(step.type) }}</span>
                      <span class="trace-title">{{ step.title }}</span>
                      <span v-if="resolveTraceRoleLabel(step.role)" class="trace-role">
                        {{ resolveTraceRoleLabel(step.role) }}
                      </span>
                      <span class="trace-attempt">{{ resolveAttemptLabel(step.attempt) }}</span>
                      <span v-if="formatTraceDuration(step.durationMs)" class="trace-duration">
                        {{ formatTraceDuration(step.durationMs) }}
                      </span>
                      <span class="trace-status" :class="resolveTraceStatusClass(step.status)">
                        {{ resolveTraceStatusLabel(step.status) }}
                      </span>
                    </div>
                    <div class="trace-content">{{ step.content }}</div>
                  </div>
                </div>
              </div>
            </div>

            <div v-if="shouldShowZeroRowNotice(message)" class="zero-row-notice">
              查询已安全执行完成，当前筛选条件下未命中匹配数据（0 行）。您可以放宽时间范围或调整筛选口径后再试。
            </div>

            <template v-if="message.role === 'assistant' && message.data && message.data.length">
              <div class="table-section">
                <ResultInsightPanel :rows="message.data" :chart-option="message.chartOption"/>
                <div class="table-header-row">
                  <div class="table-title">查询结果（共 {{ message.data.length }} 行）</div>
                </div>
                <el-table class="result-table" :data="message.data" border :max-height="360">
                  <el-table-column
                    v-for="column in resolveColumns(message.data)"
                    :key="column"
                    :prop="column"
                    :label="column"
                    min-width="130"
                    show-overflow-tooltip
                    :formatter="formatTableCell"
                  />
                </el-table>
              </div>
            </template>
          </div>
        </div>

        <div v-if="!messages.length && !loading" class="onboarding-empty">
          <div class="onboarding-badge">语数 LingSQL 智能问数</div>
          <h2 class="onboarding-title">用自然语言直接向业务数据提问</h2>
          <p class="onboarding-desc">
            支持多轮上下文追问，所有查询自动经过只读安全校验与租户数据隔离，并自动生成图表洞察与 CSV 导出。
          </p>
          <div class="onboarding-features">
            <span class="feature-pill">只读 SQL 安全校验</span>
            <span class="feature-pill">多轮上下文记忆</span>
            <span class="feature-pill">自动图表与 CSV 导出</span>
          </div>
          <div class="sample-section">
            <div class="sample-title">试试这样提问（点击填入输入框）：</div>
            <div class="sample-grid">
              <button
                v-for="sample in SAMPLE_QUESTIONS"
                :key="sample"
                type="button"
                class="sample-chip"
                :disabled="tenantSelectionRequired"
                @click="fillQuestionInput(sample)"
              >
                {{ sample }}
              </button>
            </div>
          </div>
        </div>
      </div>

      <div class="chat-input-wrapper">
        <div v-if="loading" class="loading-tip">
          <span class="loading-spinner"></span>
          <span>语数正在解析问题并安全检索数据库...</span>
          <el-button size="small" text type="danger" class="stop-button" @click="handleStopWaiting">
            停止等待
          </el-button>
        </div>
        <el-card class="chat-input-card" shadow="never">
          <el-input
            ref="questionInputRef"
            v-model="question"
            type="textarea"
            :autosize="{minRows: 2, maxRows: 6}"
            :maxlength="maxQuestionLength"
            :disabled="tenantSelectionRequired"
            show-word-limit
            :placeholder="questionPlaceholder"
            @keydown="handleInputKeydown"
          />
          <div class="chat-input-actions">
            <div class="input-options">
              <el-tooltip
                content="开启后本次提问仅提交人工审批节点，审批通过并续跑前不会调用模型或执行 SQL"
                placement="top"
              >
                <el-checkbox v-model="approvalRequired" :disabled="loading || tenantSelectionRequired">
                  需要人工审批
                </el-checkbox>
              </el-tooltip>
            </div>
            <el-button
              type="primary"
              :loading="loading"
              :disabled="loading || tenantSelectionRequired || !question.trim()"
              @click="handleSend()"
            >
              发送
            </el-button>
          </div>
        </el-card>
      </div>

      <div v-if="historyLoading" class="history-mask">
        <div class="history-mask-card">正在加载历史记录...</div>
      </div>

      <el-drawer v-model="drawerVisible" direction="rtl" :size="drawerSize" :with-header="true" title="执行 SQL">
        <div class="sql-drawer">
          <div class="sql-drawer-toolbar">
            <el-switch v-model="sqlWrap" active-text="自动换行" inactive-text="横向滚动"/>
            <el-button size="small" type="primary" plain @click="copyText(drawerSql, 'SQL 已复制到剪贴板')">
              复制 SQL
            </el-button>
          </div>
          <pre class="sql-block" :class="{'wrap-lines': sqlWrap}">{{ drawerSql }}</pre>
        </div>
      </el-drawer>
    </section>
  </div>
</template>

<style scoped>
.chat-shell {
  height: 100%;
  min-height: 0;
  box-sizing: border-box;
  display: grid;
  grid-template-columns: 260px 1fr;
  gap: 14px;
  padding: 12px;
  background: linear-gradient(180deg, #f8fafc 0%, #f1f5f9 100%);
  border-radius: 16px;
  overflow: hidden;
}

.history-panel {
  background: #ffffff;
  border-radius: 14px;
  padding: 14px;
  box-shadow: 0 4px 12px rgba(15, 23, 42, 0.05);
  display: flex;
  flex-direction: column;
  gap: 10px;
  min-height: 0;
  overflow: hidden;
}

.history-header {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.history-title {
  font-size: 14px;
  font-weight: 600;
  color: #1f2937;
}

.history-subtitle {
  font-size: 12px;
  color: #64748b;
}

.new-chat-button {
  width: 100%;
  border: none;
  background: #2563eb;
  color: #fff;
  box-shadow: 0 4px 12px rgba(37, 99, 235, 0.2);
}

.new-chat-button:hover {
  background: #1d4ed8;
  color: #fff;
}

.history-search {
  display: flex;
  gap: 6px;
}

.history-search :deep(.el-input__wrapper) {
  background: #f1f5f9;
  border: 1px solid #e2e8f0;
  box-shadow: none;
}

.history-search :deep(.el-input__inner) {
  color: #1f2937;
}

.search-button {
  border: none;
  background: #e2e8f0;
  color: #334155;
}

.history-list {
  flex: 1;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding-right: 4px;
  min-height: 0;
}

.history-pagination {
  margin-top: 2px;
  display: flex;
  justify-content: center;
}

.history-pagination :deep(.btn-prev),
.history-pagination :deep(.btn-next),
.history-pagination :deep(.el-pager li) {
  background: #f1f5f9;
  border: none;
  color: #475569;
}

.history-pagination :deep(.el-pager li.is-active) {
  background: #2563eb;
  color: #fff;
}

.history-item {
  background: #f8fafc;
  border-radius: 10px;
  border: 1px solid transparent;
  padding: 9px 10px;
  display: flex;
  align-items: center;
  gap: 8px;
  color: #334155;
  cursor: pointer;
  transition: transform 0.18s ease, box-shadow 0.18s ease;
  position: relative;
}

.history-item:hover {
  transform: translateY(-1px);
  box-shadow: 0 4px 12px rgba(15, 23, 42, 0.08);
}

.history-item:focus-visible {
  border-color: #3b82f6;
  box-shadow: 0 0 0 3px rgba(59, 130, 246, 0.22);
}

.history-item.active {
  background: rgba(37, 99, 235, 0.1);
  border-color: rgba(37, 99, 235, 0.32);
}

.history-text {
  flex: 1;
  font-size: 12px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.history-actions {
  display: flex;
  gap: 5px;
  opacity: 0;
  transition: opacity 0.2s ease;
}

.history-item:hover .history-actions,
.history-item:focus-within .history-actions {
  opacity: 1;
}

.icon-button {
  width: 24px;
  height: 24px;
  border-radius: 7px;
  border: none;
  background: #e2e8f0;
  color: #475569;
  display: flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  transition: background 0.2s ease;
}

.icon-button:hover {
  background: #cbd5e1;
}

.icon-button svg {
  width: 13px;
  height: 13px;
  fill: currentColor;
}

.icon-button.danger {
  color: #ef4444;
}

.chat-panel {
  position: relative;
  background: #ffffff;
  border-radius: 14px;
  display: flex;
  flex-direction: column;
  padding: 12px;
  min-height: 0;
  min-width: 0;
  overflow: hidden;
  box-shadow: 0 4px 12px rgba(15, 23, 42, 0.05);
}

.tenant-guide-alert {
  margin-bottom: 10px;
  flex-shrink: 0;
}

.chat-messages {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 8px 10px 20px;
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.bubble-row {
  display: flex;
  gap: 12px;
  min-width: 0;
}

.bubble-row.user {
  flex-direction: row-reverse;
}

.bubble-avatar {
  display: flex;
  align-items: flex-start;
  flex-shrink: 0;
}

.avatar-circle {
  width: 34px;
  height: 34px;
  border-radius: 50%;
  display: flex;
  align-items: center;
  justify-content: center;
  font-weight: 600;
  font-size: 13px;
  color: #fff;
  background: #4f46e5;
  box-shadow: 0 6px 14px rgba(15, 23, 42, 0.14);
}

.avatar-circle.assistant {
  background: #0ea5e9;
}

.avatar-circle.user {
  background: #2563eb;
}

.bubble {
  max-width: min(82%, 920px);
  min-width: 0;
  background: #ffffff;
  border: 1px solid #e2e8f0;
  padding: 13px 16px;
  border-radius: 14px;
  box-shadow: 0 6px 18px rgba(15, 23, 42, 0.06);
}

.bubble-row.user .bubble {
  background: #eff6ff;
  border-color: #bfdbfe;
}

.bubble.error-bubble {
  background: #fff7f7;
  border-color: #fecaca;
}

.bubble.notice-bubble {
  background: #f8fafc;
  border-color: #cbd5e1;
}

.bubble.approval-bubble {
  border-color: #fcd34d;
  background: #fffbeb;
}

.bubble-role-row {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 6px;
}

.bubble-role {
  font-size: 12px;
  font-weight: 600;
  color: #64748b;
}

.bubble-badge {
  display: inline-flex;
  align-items: center;
  height: 20px;
  padding: 0 8px;
  border-radius: 999px;
  font-size: 11px;
  font-weight: 600;
}

.bubble-badge.error {
  background: #fee2e2;
  color: #b91c1c;
}

.bubble-badge.warning {
  background: #fef3c7;
  color: #92400e;
}

.bubble-badge.info {
  background: #e2e8f0;
  color: #475569;
}

.bubble-content {
  font-size: 14px;
  line-height: 1.7;
  color: #1e293b;
  word-break: break-word;
}

.bubble-content.plain-text {
  white-space: pre-wrap;
}

.markdown-body :deep(p) {
  margin: 0 0 8px;
}

.markdown-body :deep(p:last-child) {
  margin-bottom: 0;
}

.markdown-body :deep(h1),
.markdown-body :deep(h2),
.markdown-body :deep(h3),
.markdown-body :deep(h4) {
  margin: 10px 0 6px;
  font-weight: 700;
  color: #0f172a;
  line-height: 1.45;
}

.markdown-body :deep(h1) {
  font-size: 17px;
}

.markdown-body :deep(h2) {
  font-size: 15px;
}

.markdown-body :deep(h3),
.markdown-body :deep(h4) {
  font-size: 14px;
}

.markdown-body :deep(ul),
.markdown-body :deep(ol) {
  margin: 6px 0 8px;
  padding-left: 20px;
}

.markdown-body :deep(li) {
  margin-bottom: 4px;
}

.markdown-body :deep(code) {
  padding: 1px 5px;
  border-radius: 5px;
  background: #f1f5f9;
  color: #0f172a;
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 12.5px;
}

.markdown-body :deep(pre) {
  margin: 8px 0;
  padding: 10px 12px;
  border-radius: 10px;
  background: #0f172a;
  color: #e2e8f0;
  overflow-x: auto;
}

.markdown-body :deep(pre code) {
  padding: 0;
  background: transparent;
  color: inherit;
}

.markdown-body :deep(blockquote) {
  margin: 8px 0;
  padding: 6px 12px;
  border-left: 3px solid #38bdf8;
  background: #f8fafc;
  color: #475569;
}

.markdown-body :deep(table) {
  width: 100%;
  border-collapse: collapse;
  margin: 8px 0;
  font-size: 13px;
}

.markdown-body :deep(th),
.markdown-body :deep(td) {
  border: 1px solid #e2e8f0;
  padding: 6px 8px;
  text-align: left;
}

.markdown-body :deep(th) {
  background: #f8fafc;
  font-weight: 600;
}

.approval-status-card {
  margin-top: 12px;
  padding: 12px 14px;
  border-radius: 12px;
  background: rgba(254, 243, 199, 0.55);
  border: 1px solid rgba(245, 158, 11, 0.35);
}

.approval-status-title {
  font-size: 13px;
  font-weight: 700;
  color: #92400e;
}

.approval-status-desc {
  margin-top: 4px;
  font-size: 12px;
  line-height: 1.6;
  color: #78350f;
}

.approval-exec-id {
  display: inline-block;
  margin-left: 6px;
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
}

.approval-status-actions {
  margin-top: 10px;
}

.retry-actions {
  margin-top: 10px;
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.assistant-actions {
  margin-top: 10px;
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
}

.action-link {
  appearance: none;
  border: none;
  background: transparent;
  padding: 0;
  font-size: 12px;
  color: #2563eb;
  cursor: pointer;
  text-decoration: underline;
  text-underline-offset: 2px;
}

.action-link:hover {
  color: #1d4ed8;
}

.trace-chip {
  display: inline-flex;
  align-items: center;
  height: 22px;
  padding: 0 9px;
  border-radius: 999px;
  font-size: 11px;
  font-weight: 600;
  background: #e0f2fe;
  color: #0369a1;
}

.trace-chip.success {
  background: #dcfce7;
  color: #166534;
}

.trace-chip.warning {
  background: #fef3c7;
  color: #92400e;
}

.trace-chip.failure {
  background: #fee2e2;
  color: #b91c1c;
}

.trace-section {
  margin-top: 12px;
  padding: 12px 14px;
  border-radius: 12px;
  background: linear-gradient(135deg, rgba(14, 165, 233, 0.08) 0%, rgba(255, 255, 255, 0.96) 100%);
  border: 1px solid rgba(125, 211, 252, 0.5);
}

.trace-panel-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 10px;
}

.trace-panel-title {
  font-size: 13px;
  font-weight: 700;
  color: #0f172a;
}

.trace-panel-caption {
  margin-top: 3px;
  font-size: 12px;
  color: #475569;
}

.trace-timeline {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.trace-step {
  display: grid;
  grid-template-columns: 14px 1fr;
  gap: 10px;
  align-items: start;
}

.trace-marker {
  width: 10px;
  height: 10px;
  margin-top: 12px;
  border-radius: 50%;
  background: #38bdf8;
  box-shadow: 0 0 0 4px rgba(125, 211, 252, 0.22);
}

.trace-step.failure .trace-marker {
  background: #f87171;
  box-shadow: 0 0 0 4px rgba(248, 113, 113, 0.18);
}

.trace-step.warning .trace-marker {
  background: #f59e0b;
  box-shadow: 0 0 0 4px rgba(245, 158, 11, 0.18);
}

.trace-step.final.success .trace-marker {
  background: #22c55e;
}

.trace-card {
  position: relative;
  padding: 10px 12px;
  border-radius: 10px;
  background: rgba(255, 255, 255, 0.94);
  border: 1px solid rgba(203, 213, 225, 0.72);
}

.trace-card::before {
  content: '';
  position: absolute;
  left: -18px;
  top: 16px;
  width: 2px;
  height: calc(100% + 10px);
  background: linear-gradient(180deg, rgba(125, 211, 252, 0.72), rgba(148, 163, 184, 0));
}

.trace-step:last-child .trace-card::before {
  display: none;
}

.trace-card-header {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.trace-type {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 40px;
  height: 20px;
  padding: 0 7px;
  border-radius: 999px;
  background: #dbeafe;
  color: #1d4ed8;
  font-size: 11px;
  font-weight: 700;
}

.trace-title {
  font-size: 13px;
  font-weight: 600;
  color: #1e293b;
}

.trace-role {
  display: inline-flex;
  align-items: center;
  height: 20px;
  padding: 0 7px;
  border-radius: 6px;
  background: #f1f5f9;
  color: #334155;
  font-size: 11px;
  font-weight: 600;
}

.trace-attempt,
.trace-duration {
  font-size: 11px;
  color: #64748b;
}

.trace-status {
  margin-left: auto;
  font-size: 11px;
  font-weight: 700;
  color: #0284c7;
}

.trace-status.success {
  color: #15803d;
}

.trace-status.warning {
  color: #b45309;
}

.trace-status.failure {
  color: #dc2626;
}

.trace-content {
  margin-top: 6px;
  font-size: 12px;
  line-height: 1.65;
  color: #334155;
  white-space: pre-wrap;
}

.zero-row-notice {
  margin-top: 12px;
  padding: 10px 12px;
  border-radius: 10px;
  background: #f8fafc;
  border: 1px dashed #cbd5e1;
  font-size: 12px;
  color: #475569;
  line-height: 1.6;
}

.table-section {
  margin-top: 12px;
}

.table-header-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 6px;
}

.table-title {
  font-size: 12px;
  font-weight: 600;
  color: #64748b;
}

.result-table {
  border-radius: 10px;
  overflow: hidden;
  border: 1px solid #e2e8f0;
}

.result-table :deep(.el-table__header th) {
  background: #f8fafc;
  color: #334155;
  font-weight: 600;
}

.onboarding-empty {
  margin: auto;
  max-width: 680px;
  padding: 28px 24px;
  border-radius: 16px;
  background: linear-gradient(180deg, #f8fafc 0%, #ffffff 100%);
  border: 1px solid #e2e8f0;
  text-align: center;
}

.onboarding-badge {
  display: inline-flex;
  align-items: center;
  height: 26px;
  padding: 0 12px;
  border-radius: 999px;
  background: #dbeafe;
  color: #1d4ed8;
  font-size: 12px;
  font-weight: 600;
}

.onboarding-title {
  margin: 12px 0 8px;
  font-size: 20px;
  font-weight: 700;
  color: #0f172a;
}

.onboarding-desc {
  margin: 0;
  font-size: 13px;
  line-height: 1.7;
  color: #475569;
}

.onboarding-features {
  margin-top: 14px;
  display: flex;
  justify-content: center;
  flex-wrap: wrap;
  gap: 8px;
}

.feature-pill {
  padding: 4px 10px;
  border-radius: 999px;
  background: #f1f5f9;
  color: #334155;
  font-size: 12px;
}

.sample-section {
  margin-top: 18px;
  text-align: left;
}

.sample-title {
  font-size: 12px;
  font-weight: 600;
  color: #64748b;
  margin-bottom: 8px;
}

.sample-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px;
}

.sample-chip {
  appearance: none;
  border: 1px solid #dbeafe;
  border-radius: 10px;
  padding: 10px 12px;
  background: #ffffff;
  color: #1e293b;
  font-size: 12.5px;
  line-height: 1.5;
  text-align: left;
  cursor: pointer;
  transition: border-color 0.18s ease, background 0.18s ease, transform 0.18s ease;
}

.sample-chip:hover:not(:disabled) {
  border-color: #3b82f6;
  background: #eff6ff;
  transform: translateY(-1px);
}

.sample-chip:disabled {
  opacity: 0.55;
  cursor: not-allowed;
}

.loading-tip {
  display: flex;
  align-items: center;
  gap: 8px;
  color: #475569;
  font-size: 13px;
  padding: 4px 6px 8px;
}

.stop-button {
  margin-left: auto;
}

.loading-spinner {
  width: 14px;
  height: 14px;
  border-radius: 50%;
  border: 2px solid #cbd5e1;
  border-top-color: #2563eb;
  animation: spin 1s linear infinite;
}

.chat-input-wrapper {
  flex-shrink: 0;
  padding-top: 10px;
  border-top: 1px solid #f1f5f9;
  background: #ffffff;
}

.chat-input-card {
  background: #f8fafc;
  border-radius: 12px;
  border: 1px solid #e2e8f0;
}

.chat-input-card :deep(.el-card__body) {
  padding: 12px;
}

.chat-input-actions {
  margin-top: 8px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.input-options {
  display: flex;
  align-items: center;
  gap: 12px;
}

.history-mask {
  position: absolute;
  inset: 0;
  background: rgba(15, 23, 42, 0.1);
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: 14px;
}

.history-mask-card {
  padding: 12px 20px;
  border-radius: 12px;
  background: #ffffff;
  color: #1f2937;
  box-shadow: 0 4px 12px rgba(0, 0, 0, 0.08);
}

.sql-drawer {
  height: 100%;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.sql-drawer-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.sql-block {
  flex: 1;
  margin: 0;
  background: #0f172a;
  color: #e2e8f0;
  padding: 14px;
  border-radius: 12px;
  font-size: 12.5px;
  line-height: 1.65;
  overflow: auto;
  white-space: pre;
}

.sql-block.wrap-lines {
  white-space: pre-wrap;
  word-break: break-word;
}

@keyframes spin {
  to {
    transform: rotate(360deg);
  }
}

@media (max-width: 980px) {
  .chat-shell {
    grid-template-columns: 1fr;
    grid-template-rows: 1fr auto;
    padding: 8px;
  }

  .history-panel {
    order: 2;
    max-height: 30vh;
  }

  .chat-panel {
    order: 1;
  }

  .history-actions {
    opacity: 1;
  }

  .bubble {
    max-width: 90%;
  }

  .sample-grid {
    grid-template-columns: 1fr;
  }
}

@media (max-width: 640px) {
  .chat-shell {
    gap: 8px;
  }

  .history-panel,
  .chat-panel {
    border-radius: 12px;
    padding: 10px;
  }

  .onboarding-empty {
    padding: 18px 14px;
  }
}
</style>
