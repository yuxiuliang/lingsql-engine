import {useAuthStore} from '@/store/auth';
import {pinia} from '@/store';

/**
 * 统一请求响应结构定义。
 *
 * @author 余炘洋
 * @date 2026-01-23
 */
export interface ApiResponse<T> {
  code: number;
  message: string;
  data: T;
}

/**
 * 二进制响应定义。
 *
 * @author 余炘洋
 * @date 2026-04-07
 */
export interface BlobResponse {
  blob: Blob;
  filename?: string;
  contentType?: string;
}

export interface RequestOptions extends RequestInit {
  skipAuthRefresh?: boolean;
  /**
   * 请求兜底超时时间（毫秒）。未指定时不强制中止，由具体长请求按需设置。
   */
  timeoutMs?: number;
}

/**
 * 请求被主动取消异常。
 *
 * @author 余炘洋
 * @date 2026-12-29
 */
export class RequestAbortError extends Error {
  constructor(message = '请求已取消') {
    super(message);
    this.name = 'AbortError';
  }
}

/**
 * 请求等待超时异常。
 *
 * @author 余炘洋
 * @date 2026-12-29
 */
export class RequestTimeoutError extends Error {
  constructor(message = '请求等待超时，请稍后重试') {
    super(message);
    this.name = 'RequestTimeoutError';
  }
}

/**
 * 判断异常是否为主动取消（非超时）。
 *
 * @param error 捕获的异常对象
 * @return 是否主动取消
 * @author 余炘洋
 * @date 2026-12-29
 */
export const isAbortError = (error: unknown): boolean => {
  if (!error || typeof error !== 'object') {
    return false;
  }
  if (error instanceof RequestTimeoutError) {
    return false;
  }
  return (error as {name?: string}).name === 'AbortError';
};

interface RefreshPayload {
  token: string;
  refreshToken?: string;
}

/**
 * 构建请求基础地址。
 *
 * @return 基础地址
 * @author 余炘洋
 * @date 2026-01-23
 */
const resolveBaseUrl = (): string => {
  const baseUrl = import.meta.env.VITE_API_BASE_URL;
  return baseUrl ? String(baseUrl).replace(/\/$/, '') : '';
};

const BASE_URL = resolveBaseUrl();
const LOGIN_PATH = '/api/v1/auth/login';
const REFRESH_PATH = '/api/v1/auth/refresh';
const REFRESH_TOKEN_HEADER = 'X-Refresh-Token';
const TOKEN_EXPIRED_MARK = 'TOKEN_EXPIRED';
const PASSWORD_CHANGE_REQUIRED_MARK = 'PASSWORD_CHANGE_REQUIRED';
const REFRESH_LOG_INTERVAL_MS = 60000;
const REFRESH_METRIC_EVENT = 'lingsql:auth-refresh';

let refreshPromise: Promise<RefreshPayload | null> | null = null;
let lastRefreshMetricAt = 0;
let redirectingToPasswordChange = false;
let redirectingToLogin = false;

const isPasswordChangeRequired = (payload: ApiResponse<unknown> | null): boolean => {
  return payload?.message?.trim().toUpperCase() === PASSWORD_CHANGE_REQUIRED_MARK;
};

const redirectToPasswordChange = () => {
  if (typeof window === 'undefined' || window.location.pathname === '/password-change' || redirectingToPasswordChange) {
    return;
  }
  redirectingToPasswordChange = true;
  window.setTimeout(() => {
    redirectingToPasswordChange = false;
  }, 3000);
  window.location.assign('/password-change');
};

const buildHeaders = (options: RequestOptions, includeJsonContentType: boolean): Headers => {
  const authStore = useAuthStore(pinia);
  const tenantId = authStore.isSysAdmin
    ? (authStore.activeTenantId || '')
    : (authStore.activeTenantId || authStore.tenantId || '');
  const headers = new Headers(options.headers || {});
  if (includeJsonContentType && !headers.has('Content-Type')) {
    headers.set('Content-Type', 'application/json');
  }
  if (authStore.token && !headers.has('Authorization')) {
    headers.set('Authorization', `Bearer ${authStore.token}`);
  }
  if (tenantId) {
    headers.set('X-Tenant-Id', encodeURIComponent(tenantId));
  }
  return headers;
};

const parseJsonSafely = async <T>(response: Response): Promise<T | null> => {
  const contentType = response.headers.get('Content-Type') || '';
  if (!contentType.includes('application/json')) {
    return null;
  }
  try {
    return (await response.json()) as T;
  } catch {
    return null;
  }
};

const shouldAttemptRefresh = (
  path: string,
  options: RequestOptions,
  status: number,
  payload: ApiResponse<unknown> | null
): boolean => {
  if (options.skipAuthRefresh) {
    return false;
  }
  if (path.startsWith(LOGIN_PATH) || path.startsWith(REFRESH_PATH)) {
    return false;
  }
  const isUnauthorized = status === 401 || payload?.code === 401;
  if (!isUnauthorized) {
    return false;
  }
  if (!payload?.message) {
    return false;
  }
  return payload.message.trim().toUpperCase() === TOKEN_EXPIRED_MARK;
};

const reportRefreshMetric = (success: boolean, durationMs: number, reason?: string) => {
  const now = Date.now();
  if (now - lastRefreshMetricAt < REFRESH_LOG_INTERVAL_MS) {
    return;
  }
  lastRefreshMetricAt = now;
  const detail = {
    success,
    durationMs,
    reason: reason || '',
    timestamp: now
  };
  if (import.meta.env.DEV) {
    console.info('[auth-refresh]', detail);
  }
  if (typeof window !== 'undefined' && typeof window.dispatchEvent === 'function') {
    try {
      window.dispatchEvent(new CustomEvent(REFRESH_METRIC_EVENT, {detail}));
    } catch {
      // 忽略自定义事件派发异常
    }
  }
};

const refreshSessionOnce = async (refreshToken = ''): Promise<RefreshPayload | null> => {
  if (!refreshPromise) {
    refreshPromise = (async () => {
      const startedAt = Date.now();
      try {
        const headers = new Headers();
        headers.set('Content-Type', 'application/json');
        if (refreshToken) {
          headers.set(REFRESH_TOKEN_HEADER, refreshToken);
        }
        const response = await fetch(`${BASE_URL}${REFRESH_PATH}`, {
          method: 'POST',
          headers,
          credentials: 'include'
        });
        const payload = await parseJsonSafely<ApiResponse<RefreshPayload>>(response);
        if (!response.ok) {
          reportRefreshMetric(false, Date.now() - startedAt, `http_${response.status}`);
          return null;
        }
        if (!payload || payload.code !== 200 || !payload.data?.token) {
          reportRefreshMetric(false, Date.now() - startedAt, 'payload_invalid');
          return null;
        }
        reportRefreshMetric(true, Date.now() - startedAt);
        return payload.data;
      } catch (error: unknown) {
        const reason = error instanceof Error ? error.message : 'network_error';
        reportRefreshMetric(false, Date.now() - startedAt, reason);
        return null;
      }
    })().finally(() => {
      refreshPromise = null;
    });
  }
  return refreshPromise;
};

/**
 * 执行带可选外部中止信号与兜底超时的 fetch 请求。
 *
 * @param url 请求地址
 * @param options 请求配置
 * @param headers 请求头
 * @return 响应对象
 * @author 余炘洋
 * @date 2026-12-29
 */
const fetchWithControl = async (
  url: string,
  options: RequestOptions,
  headers: Headers
): Promise<Response> => {
  const {skipAuthRefresh: _skip, timeoutMs, signal: externalSignal, ...fetchInit} = options;
  if (externalSignal?.aborted) {
    throw new RequestAbortError();
  }
  const hasTimeout = typeof timeoutMs === 'number' && Number.isFinite(timeoutMs) && timeoutMs > 0;
  if (!externalSignal && !hasTimeout) {
    return fetch(url, {
      ...fetchInit,
      headers,
      credentials: fetchInit.credentials || 'include'
    });
  }
  const controller = new AbortController();
  let timedOut = false;
  let timerId: ReturnType<typeof setTimeout> | null = null;
  const onExternalAbort = () => {
    controller.abort();
  };
  if (externalSignal) {
    externalSignal.addEventListener('abort', onExternalAbort, {once: true});
  }
  if (hasTimeout) {
    timerId = setTimeout(() => {
      timedOut = true;
      controller.abort();
    }, timeoutMs);
  }
  try {
    return await fetch(url, {
      ...fetchInit,
      headers,
      signal: controller.signal,
      credentials: fetchInit.credentials || 'include'
    });
  } catch (error) {
    if (timedOut) {
      throw new RequestTimeoutError();
    }
    if (externalSignal?.aborted || isAbortError(error)) {
      throw new RequestAbortError();
    }
    throw error;
  } finally {
    if (timerId !== null) {
      clearTimeout(timerId);
    }
    if (externalSignal) {
      externalSignal.removeEventListener('abort', onExternalAbort);
    }
  }
};

/**
 * 发起标准化请求并解析业务结果。
 *
 * @param path 请求路径
 * @param options 请求配置
 * @return 业务数据
 * @author 余炘洋
 * @date 2026-01-23
 */
export const request = async <T>(path: string, options: RequestOptions = {}): Promise<T> => {
  const authStore = useAuthStore(pinia);
  const hadToken = Boolean(authStore.token);
  const headers = buildHeaders(options, true);
  const response = await fetchWithControl(`${BASE_URL}${path}`, options, headers);
  const payload = await parseJsonSafely<ApiResponse<T>>(response);
  if (isPasswordChangeRequired(payload as ApiResponse<unknown> | null)) {
    authStore.requirePasswordChange();
    redirectToPasswordChange();
    throw new Error('请先修改初始密码');
  }
  if (shouldAttemptRefresh(path, options, response.status, payload as ApiResponse<unknown> | null)) {
    const refreshed = await refreshSessionOnce(authStore.refreshToken);
    if (refreshed) {
      authStore.updateToken(refreshed.token, refreshed.refreshToken || '');
      const retryOptions: RequestOptions = {...options, skipAuthRefresh: true};
      if (retryOptions.headers) {
        const retryHeaders = new Headers(retryOptions.headers);
        retryHeaders.delete('Authorization');
        retryOptions.headers = retryHeaders;
      }
      return request<T>(path, retryOptions);
    }
  }
  if (!response.ok) {
    if (response.status === 401) {
      authStore.logout();
      redirectToLogin(hadToken ? 'expired' : undefined);
      throw new Error(payload?.message || '未登录或登录已过期');
    }
    if (response.status === 403) {
      throw new Error(payload?.message || '无权限访问');
    }
    throw new Error(payload?.message || `接口请求失败: ${response.status}`);
  }
  if (!payload) {
    throw new Error('接口返回异常');
  }
  if (payload.code === 401) {
    authStore.logout();
    redirectToLogin(hadToken ? 'expired' : undefined);
    throw new Error(payload.message || '未登录或登录已过期');
  }
  if (payload.code === 403) {
    throw new Error(payload.message || '无权限访问');
  }
  if (payload.code !== 200) {
    throw new Error(payload.message || '接口返回失败');
  }
  return payload.data;
};

/**
 * 请求二进制文件。
 *
 * @param path 请求路径
 * @param options 请求配置
 * @return 二进制响应
 * @author 余炘洋
 * @date 2026-04-07
 */
export const requestBlob = async (path: string, options: RequestOptions = {}): Promise<BlobResponse> => {
  const authStore = useAuthStore(pinia);
  const hadToken = Boolean(authStore.token);
  const headers = buildHeaders(options, false);
  const response = await fetchWithControl(`${BASE_URL}${path}`, options, headers);
  const payload = await parseJsonSafely<ApiResponse<unknown>>(response);
  if (isPasswordChangeRequired(payload)) {
    authStore.requirePasswordChange();
    redirectToPasswordChange();
    throw new Error('请先修改初始密码');
  }
  if (shouldAttemptRefresh(path, options, response.status, payload as ApiResponse<unknown> | null)) {
    const refreshed = await refreshSessionOnce(authStore.refreshToken);
    if (refreshed) {
      authStore.updateToken(refreshed.token, refreshed.refreshToken || '');
      const retryOptions: RequestOptions = {...options, skipAuthRefresh: true};
      if (retryOptions.headers) {
        const retryHeaders = new Headers(retryOptions.headers);
        retryHeaders.delete('Authorization');
        retryOptions.headers = retryHeaders;
      }
      return requestBlob(path, retryOptions);
    }
  }
  if (!response.ok) {
    if (response.status === 401) {
      authStore.logout();
      redirectToLogin(hadToken ? 'expired' : undefined);
      throw new Error(payload?.message || '未登录或登录已过期');
    }
    if (response.status === 403) {
      throw new Error(payload?.message || '无权限访问');
    }
    throw new Error(payload?.message || `接口请求失败: ${response.status}`);
  }
  if (payload?.code === 401) {
    authStore.logout();
    redirectToLogin(hadToken ? 'expired' : undefined);
    throw new Error(payload.message || '未登录或登录已过期');
  }
  if (payload?.code === 403) {
    throw new Error(payload.message || '无权限访问');
  }
  const blob = await response.blob();
  return {
    blob,
    filename: resolveFilename(response.headers.get('Content-Disposition')),
    contentType: response.headers.get('Content-Type') || blob.type
  };
};

const resolveFilename = (contentDisposition: string | null): string | undefined => {
  if (!contentDisposition) {
    return undefined;
  }
  const utf8Match = contentDisposition.match(/filename\*=UTF-8''([^;]+)/i);
  if (utf8Match?.[1]) {
    try {
      return decodeURIComponent(utf8Match[1]);
    } catch {
      return utf8Match[1];
    }
  }
  const plainMatch = contentDisposition.match(/filename="?([^"]+)"?/i);
  if (plainMatch?.[1]) {
    return plainMatch[1];
  }
  return undefined;
};

const redirectToLogin = (reason?: 'expired') => {
  if (typeof window === 'undefined' || window.location.pathname === '/login' || redirectingToLogin) {
    return;
  }
  redirectingToLogin = true;
  window.setTimeout(() => {
    redirectingToLogin = false;
  }, 3000);
  const params = new URLSearchParams();
  const currentTarget = `${window.location.pathname}${window.location.search}${window.location.hash}`;
  if (
    currentTarget &&
    currentTarget.startsWith('/') &&
    !currentTarget.startsWith('//') &&
    !currentTarget.startsWith('/login') &&
    !currentTarget.startsWith('/password-change')
  ) {
    params.set('redirect', currentTarget);
  }
  if (reason) {
    params.set('reason', reason);
  }
  const query = params.toString();
  window.location.assign(query ? `/login?${query}` : '/login');
};
