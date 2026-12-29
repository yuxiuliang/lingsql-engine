package com.lingsql.agent.repository;

import com.lingsql.agent.entity.AgentCheckpoint;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * Agent 检查点仓储。
 *
 * @author 余炘洋
 * @date 2026-10-05
 */
public interface AgentCheckpointRepository extends JpaRepository<AgentCheckpoint, Long> {

    /**
     * 按自增主键倒序读取最新检查点，避免 MySQL 秒级 datetime 同秒写入造成排序不确定。
     *
     * @param tenantId    租户标识
     * @param executionId 执行标识
     * @return 最新检查点
     */
    Optional<AgentCheckpoint> findTopByTenantIdAndExecutionIdOrderByIdDesc(String tenantId, String executionId);

    /**
     * 兼容旧方法名：统一委托至主键倒序查询，避免秒级时间戳同秒撞车。
     *
     * @param tenantId    租户标识
     * @param executionId 执行标识
     * @return 最新检查点
     */
    default Optional<AgentCheckpoint> findTopByTenantIdAndExecutionIdOrderByCreatedAtDesc(
            String tenantId, String executionId) {
        return findTopByTenantIdAndExecutionIdOrderByIdDesc(tenantId, executionId);
    }

    /**
     * 查询指定执行在某一阶段的最新检查点。
     *
     * @param tenantId    租户标识
     * @param executionId 执行标识
     * @param stage       阶段编码
     * @return 检查点
     */
    Optional<AgentCheckpoint> findTopByTenantIdAndExecutionIdAndStageOrderByIdDesc(
            String tenantId, String executionId, String stage);

    /**
     * 批量读取多个执行的检查点（按主键倒序），用于审批工作台回填脱敏摘要与续跑状态。
     *
     * @param executionIds 执行标识集合
     * @return 检查点列表
     */
    List<AgentCheckpoint> findByExecutionIdInOrderByIdDesc(Collection<String> executionIds);
}
