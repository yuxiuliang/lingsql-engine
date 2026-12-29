/**
 * 面向客户的错误文案映射。
 *
 * 背景：后端或浏览器网络层返回的 message 可能夹带计费、网关、驱动或内部实现细节
 * （账本、预留、物理调用、数据源配置、熔断、JDBC/SQL/5xx 等）。
 * 这些内容直接显示给客户，会暴露内部实现并造成困惑。
 *
 * 使用范围：**只用于业务用户可见的界面**（聊天、仪表盘、登录网络异常等）。
 * 管理控制台应保留后端原文以便操作员定位问题。
 *
 * @author 余炘洋
 * @date 2026-10-25
 */
const NETWORK_ERROR_PATTERN =
  /failed to fetch|networkerror|load failed|err_network|network request failed|fetch failed|econnrefused|econnreset/i;

const TIMEOUT_ERROR_PATTERN =
  /timeout|timed out|请求超时|等待超时|gateway timeout|sockettimeout/i;

const INTERNAL_ERROR_PATTERN =
  /账本|结算|预留|物理调用|数据源配置|模型已返回|计费|熔断|路由计划|限流阈值|反序列化|空指针|堆栈|invocation|jdbc|sqlstate|sqlexception|nullpointer|hikari|redis|circuit|exception|bad gateway|service unavailable|接口请求失败:\s*5\d{2}|接口返回异常/i;

/**
 * 命中内部术语时使用的兜底文案。
 *
 * @author 余炘洋
 * @date 2026-10-25
 */
export const CUSTOMER_SAFE_ERROR =
  '这次没能算出结果，可以换一种问法再试一次；如果反复出现，请把提问时间告诉我们，我们会去查。';

/**
 * 网络连接异常提示文案。
 *
 * @author 余炘洋
 * @date 2026-12-29
 */
export const CUSTOMER_NETWORK_ERROR =
  '网络连接不稳定，请稍后重试；如果持续无法连接，请检查网络环境或联系管理员。';

/**
 * 查询等待超时提示文案。
 *
 * @author 余炘洋
 * @date 2026-12-29
 */
export const CUSTOMER_TIMEOUT_ERROR =
  '本次查询等待时间较长，已停止页面等待；您可以缩小查询范围或稍后重试。';

/**
 * 把后端或网络层错误翻译成客户看得懂的话：
 * - 网络错误与超时错误给出明确引导；
 * - 命中内部技术术语换成安全兜底文案；
 * - 其余明确的可操作业务提示保持原样。
 *
 * @param raw 后端或前端抛出的原始错误消息
 * @return 可直接展示给客户的文案
 * @author 余炘洋
 * @date 2026-10-25
 */
export const toCustomerFacingError = (raw: string): string => {
  const normalized = (raw || '').trim();
  if (!normalized) {
    return CUSTOMER_SAFE_ERROR;
  }
  if (NETWORK_ERROR_PATTERN.test(normalized)) {
    return CUSTOMER_NETWORK_ERROR;
  }
  if (TIMEOUT_ERROR_PATTERN.test(normalized)) {
    return CUSTOMER_TIMEOUT_ERROR;
  }
  return INTERNAL_ERROR_PATTERN.test(normalized) ? CUSTOMER_SAFE_ERROR : normalized;
};
