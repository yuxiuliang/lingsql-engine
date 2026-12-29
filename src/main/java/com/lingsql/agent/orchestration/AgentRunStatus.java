package com.lingsql.agent.orchestration;

/**
 * Agent 运行状态。
 *
 * @author 余炘洋
 * @date 2026-08-15
 */
public enum AgentRunStatus {
    /** 全部受控阶段成功。 */
    SUCCEEDED,
    /** 核心查询成功，非核心分析阶段使用了降级结果。 */
    SUCCEEDED_WITH_DEGRADATION,
    /** 已提交人工审批，审批通过并续跑前不产生模型调用与 SQL 执行。 */
    PENDING_APPROVAL,
    /** 核心查询未成功。 */
    FAILED;

    /**
     * 映射为面向前端问答响应的公开运行状态码。
     *
     * @return 公开运行状态（COMPLETED / DEGRADED / AWAITING_APPROVAL / FAILED）
     */
    public String toPublicRunStatus() {
        return switch (this) {
            case SUCCEEDED -> "COMPLETED";
            case SUCCEEDED_WITH_DEGRADATION -> "DEGRADED";
            case PENDING_APPROVAL -> "AWAITING_APPROVAL";
            case FAILED -> "FAILED";
        };
    }
}
