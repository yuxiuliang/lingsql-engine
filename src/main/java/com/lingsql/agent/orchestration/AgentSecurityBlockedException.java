package com.lingsql.agent.orchestration;

import com.lingsql.chat.model.ChatTraceStep;
import com.lingsql.common.exception.BizException;
import com.lingsql.common.exception.ErrorCode;

import java.util.List;

/**
 * 携带已脱敏公开执行轨迹的安全拦截异常。
 *
 * <p>继承 {@link BizException} 以保持上游调用方按业务异常捕获的兼容性，同时向受控编排器保留
 * 合规审计拒绝等公开阶段轨迹，避免失败时被兜底启动异常轨迹覆盖。</p>
 *
 * @author 余炘洋
 * @date 2026-10-26
 */
public class AgentSecurityBlockedException extends BizException {

    private final List<ChatTraceStep> trace;

    public AgentSecurityBlockedException(ErrorCode errorCode, String message, List<ChatTraceStep> trace, Throwable cause) {
        super(errorCode, message, cause);
        this.trace = trace == null ? List.of() : List.copyOf(trace);
    }

    /**
     * 返回已脱敏的公开轨迹步骤。
     *
     * @return 轨迹列表
     */
    public List<ChatTraceStep> getTrace() {
        return trace;
    }
}
