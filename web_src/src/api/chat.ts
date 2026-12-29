import {request} from '@/utils/request';

/**
 * 问答请求体定义。
 *
 * @author 余炘洋
 * @date 2026-01-23
 */
export interface ChatRequest {
  question: string;
  conversationId?: string;
  /** 是否要求先经人工审批后再执行 */
  approvalRequired?: boolean;
}

/**
 * 问答执行状态枚举（兼容编排器与接口层返回）。
 *
 * @author 余炘洋
 * @date 2026-12-29
 */
export type ChatRunStatus =
  | 'COMPLETED'
  | 'SUCCEEDED'
  | 'DEGRADED'
  | 'SUCCEEDED_WITH_DEGRADATION'
  | 'AWAITING_APPROVAL'
  | 'PENDING_APPROVAL'
  | 'FAILED'
  | string;

/**
 * 问答结果定义。
 *
 * @author 余炘洋
 * @date 2026-01-23
 */
export interface ChatResult {
  answer: string;
  data: Array<Record<string, unknown>>;
  sql: string;
  historyId?: number;
  trace?: ChatTraceStep[];
  conversationId?: string;
  executionId?: string;
  runStatus?: ChatRunStatus;
  failureCode?: string;
  chartOption?: Record<string, unknown> | null;
}

/**
 * 问答执行轨迹步骤定义。
 *
 * @author 余炘洋
 * @date 2026-04-07
 */
export interface ChatTraceStep {
  type: string;
  title: string;
  content: string;
  status: string;
  attempt?: number;
  role?: string;
  durationMs?: number;
}

/**
 * 历史记录定义。
 *
 * @author 余炘洋
 * @date 2026-01-23
 */
export interface ChatHistoryItem {
  id: number;
  conversationId: string;
  question: string;
  answer: string;
  sql?: string;
  createTime?: string;
  data?: Array<Record<string, unknown>>;
}

/**
 * 历史消息定义。
 *
 * @author 余炘洋
 * @date 2026-04-10
 */
export interface ChatHistoryMessage {
  role: 'user' | 'assistant';
  content: string;
  sql?: string;
  data?: Array<Record<string, unknown>>;
  trace?: ChatTraceStep[];
  createTime?: string;
  executionId?: string;
  runStatus?: ChatRunStatus;
  failureCode?: string;
  chartOption?: Record<string, unknown> | null;
}

/**
 * 分页结果定义。
 *
 * @author 余炘洋
 * @date 2026-01-23
 */
export interface PageResult<T> {
  list: T[];
  total: number;
  page: number;
  size: number;
}

/**
 * 历史记录详情定义。
 *
 * @author 余炘洋
 * @date 2026-01-23
 */
export interface ChatHistoryDetail {
  id: number;
  conversationId: string;
  question: string;
  answer: string;
  sql?: string;
  data: Array<Record<string, unknown>>;
  trace?: ChatTraceStep[];
  createTime?: string;
  executionId?: string;
  runStatus?: ChatRunStatus;
  failureCode?: string;
  chartOption?: Record<string, unknown> | null;
  messages?: ChatHistoryMessage[];
}

/**
 * 问答请求控制项。
 *
 * @author 余炘洋
 * @date 2026-12-29
 */
export interface AskQuestionOptions {
  signal?: AbortSignal;
  timeoutMs?: number;
}

const DEFAULT_ASK_TIMEOUT_MS = 90000;

/**
 * 发送问答请求。
 *
 * @param payload 问答请求体
 * @param options 中止信号与超时控制
 * @return 问答结果
 * @author 余炘洋
 * @date 2026-01-23
 */
export const askQuestion = async (
  payload: ChatRequest,
  options: AskQuestionOptions = {}
): Promise<ChatResult> => {
  return request<ChatResult>('/api/v1/chat/ask', {
    method: 'POST',
    body: JSON.stringify(payload),
    signal: options.signal,
    timeoutMs: options.timeoutMs ?? DEFAULT_ASK_TIMEOUT_MS
  });
};

/**
 * 查询历史记录。
 *
 * @return 历史记录列表
 * @author 余炘洋
 * @date 2026-01-23
 */
export const fetchChatHistory = async (
  params: {page: number; size: number; keyword?: string},
  options: {signal?: AbortSignal} = {}
): Promise<PageResult<ChatHistoryItem>> => {
  const query = new URLSearchParams({
    page: String(params.page),
    size: String(params.size),
    keyword: params.keyword ? params.keyword : ''
  });
  return request<PageResult<ChatHistoryItem>>(`/api/v1/chat/history?${query.toString()}`, {
    signal: options.signal
  });
};

/**
 * 查询历史记录详情。
 *
 * @param id 记录ID
 * @return 历史详情
 * @author 余炘洋
 * @date 2026-01-23
 */
export const fetchChatHistoryDetail = async (
  id: number,
  options: {signal?: AbortSignal} = {}
): Promise<ChatHistoryDetail> => {
  return request<ChatHistoryDetail>(`/api/v1/chat/history/${id}`, {
    signal: options.signal
  });
};

/**
 * 重命名历史记录。
 *
 * @param id 记录ID
 * @param question 新标题
 * @return 更新结果
 * @author 余炘洋
 * @date 2026-01-23
 */
export const renameChatHistory = async (id: number, question: string): Promise<ChatHistoryItem> => {
  return request<ChatHistoryItem>(`/api/v1/chat/history/${id}`, {
    method: 'PUT',
    body: JSON.stringify({question})
  });
};

/**
 * 删除历史记录。
 *
 * @param id 记录ID
 * @return 删除结果
 * @author 余炘洋
 * @date 2026-01-23
 */
export const deleteChatHistory = async (id: number): Promise<string> => {
  return request<string>(`/api/v1/chat/history/${id}`, {
    method: 'DELETE'
  });
};
