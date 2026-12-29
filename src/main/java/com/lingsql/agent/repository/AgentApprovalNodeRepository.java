package com.lingsql.agent.repository;

import com.lingsql.agent.entity.AgentApprovalNode;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 人工审批节点仓储。
 *
 * @author 余炘洋
 * @date 2026-10-05
 */
public interface AgentApprovalNodeRepository extends JpaRepository<AgentApprovalNode, Long> {

    /**
     * 按主键倒序查询最新审批节点，避免秒级时间同秒排序不确定。
     *
     * @param tenantId    租户标识
     * @param executionId 执行标识
     * @return 最新审批节点
     */
    Optional<AgentApprovalNode> findTopByTenantIdAndExecutionIdOrderByIdDesc(String tenantId, String executionId);

    /**
     * 最新审批节点（兼容旧查询签名）。
     *
     * @param tenantId    租户标识
     * @param executionId 执行标识
     * @return 最新审批节点
     */
    default Optional<AgentApprovalNode> findTopByTenantIdAndExecutionIdOrderByCreatedAtDesc(
            String tenantId, String executionId) {
        return findTopByTenantIdAndExecutionIdOrderByIdDesc(tenantId, executionId);
    }

    /**
     * 原子条件更新：仅当节点处于待审批状态时完成裁决，防止并发重复审批。
     *
     * @param id             节点主键
     * @param expectedStatus 期望原状态（PENDING）
     * @param newStatus      目标状态（APPROVED / REJECTED）
     * @param approverId     审批人标识
     * @param decidedAt      裁决时间
     * @param comment        审批意见
     * @return 受影响行数（1 表示抢占成功，0 表示已被其他请求裁决）
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update AgentApprovalNode n
            set n.status = :newStatus,
                n.approverId = :approverId,
                n.decidedAt = :decidedAt,
                n.comment = :comment
            where n.id = :id
              and n.status = :expectedStatus
            """)
    int decideIfPending(@Param("id") Long id,
                        @Param("expectedStatus") String expectedStatus,
                        @Param("newStatus") String newStatus,
                        @Param("approverId") String approverId,
                        @Param("decidedAt") LocalDateTime decidedAt,
                        @Param("comment") String comment);

    /**
     * 原子条件更新：仅当节点已审批通过且仍处于待续跑阶段时抢占续跑权，防止并发双计费与双执行。
     *
     * @param id             节点主键
     * @param tenantId       租户标识
     * @param approvedStatus 期望审批状态（APPROVED）
     * @param expectedStage  期望阶段（APPROVAL_REQUESTED）
     * @param resumedStage   目标阶段（RESUME_COMPLETED）
     * @return 受影响行数（1 表示抢占成功，0 表示已发起过续跑或状态不符）
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update AgentApprovalNode n
            set n.stage = :resumedStage
            where n.id = :id
              and n.tenantId = :tenantId
              and n.status = :approvedStatus
              and n.stage = :expectedStage
            """)
    int claimForResume(@Param("id") Long id,
                       @Param("tenantId") String tenantId,
                       @Param("approvedStatus") String approvedStatus,
                       @Param("expectedStage") String expectedStage,
                       @Param("resumedStage") String resumedStage);

    List<AgentApprovalNode> findTop100ByOrderByCreatedAtDesc();

    List<AgentApprovalNode> findTop100ByTenantIdOrderByCreatedAtDesc(String tenantId);

    List<AgentApprovalNode> findTop100ByStatusOrderByCreatedAtDesc(String status);

    List<AgentApprovalNode> findTop100ByTenantIdAndStatusOrderByCreatedAtDesc(String tenantId, String status);
}
