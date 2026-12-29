package com.lingsql.agent.model;

import java.time.LocalDateTime;

/**
 * 人工审批节点视图。
 *
 * @param id              审批节点主键
 * @param tenantId        租户标识
 * @param executionId     执行标识
 * @param stage           恢复点阶段
 * @param status          审批状态
 * @param approverId      审批人
 * @param comment         审批意见
 * @param createdAt       发起时间
 * @param decidedAt       裁决时间
 * @param questionSummary 脱敏且截断至 120 字符的用户提问摘要
 * @param resumed         是否已发起/完成续跑
 * @param resumedAt       续跑完成时间（可空）
 * @author 余炘洋
 * @date 2026-10-17
 */
public record AgentApprovalView(
        Long id,
        String tenantId,
        String executionId,
        String stage,
        String status,
        String approverId,
        String comment,
        LocalDateTime createdAt,
        LocalDateTime decidedAt,
        String questionSummary,
        boolean resumed,
        LocalDateTime resumedAt
) {

    /**
     * 兼容构造：不含扩展摘要与续跑态。
     */
    public AgentApprovalView(
            Long id,
            String tenantId,
            String executionId,
            String stage,
            String status,
            String approverId,
            String comment,
            LocalDateTime createdAt,
            LocalDateTime decidedAt
    ) {
        this(id, tenantId, executionId, stage, status, approverId, comment, createdAt, decidedAt, null, false, null);
    }
}
