package com.lingsql.employee.repository;

import com.lingsql.employee.entity.DigitalEmployee;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 数字员工仓库。
 *
 * @author 余炘洋
 * @date 2026-02-28
 */
public interface DigitalEmployeeRepository extends JpaRepository<DigitalEmployee, Long> {

    /**
     * 按删除状态查询数字员工列表。
     *
     * @param isDeleted 删除标记
     * @return 数字员工列表
     * @author 余炘洋
     * @date 2026-02-28
     */
    List<DigitalEmployee> findByIsDeleted(Integer isDeleted);

    /**
     * 按删除状态与租户查询数字员工列表。
     *
     * @param isDeleted 删除标记
     * @param tenantId  租户ID
     * @return 数字员工列表
     * @author 余炘洋
     * @date 2026-10-28
     */
    List<DigitalEmployee> findByIsDeletedAndTenantId(Integer isDeleted, String tenantId);

    /**
     * 在数据库侧按租户、状态与关键词过滤数字员工列表，避免全表拉入内存。
     *
     * @param isDeleted 删除标记
     * @param tenantId  租户ID（可为空）
     * @param status    状态（可为空）
     * @param keyword   已转义 LIKE 通配符的关键词（可为空）
     * @return 数字员工列表
     * @author 余炘洋
     * @date 2026-10-28
     */
    @Query("""
            select e from DigitalEmployee e
            where e.isDeleted = :isDeleted
              and (:tenantId is null or e.tenantId = :tenantId)
              and (:status is null or e.status = :status)
              and (:keyword is null
                   or lower(coalesce(e.employeeCode, '')) like lower(concat('%', :keyword, '%')) escape '\\'
                   or lower(coalesce(e.employeeName, '')) like lower(concat('%', :keyword, '%')) escape '\\'
                   or lower(coalesce(e.roleName, '')) like lower(concat('%', :keyword, '%')) escape '\\'
                   or lower(coalesce(e.scenario, '')) like lower(concat('%', :keyword, '%')) escape '\\')
            order by e.updateTime desc, e.id desc
            """)
    List<DigitalEmployee> searchEmployees(@Param("isDeleted") Integer isDeleted,
                                          @Param("tenantId") String tenantId,
                                          @Param("status") Integer status,
                                          @Param("keyword") String keyword);

    /**
     * 原子抢占定时执行时间槽：多实例调度器并发扫描时仅允许一个实例成功推进游标并执行。
     *
     * @param id        员工ID
     * @param dueTime   本次计划触发时间
     * @param claimTime 抢占时间
     * @return 受影响行数（1 表示抢占成功，0 表示已被其他实例抢占或员工状态变化）
     * @author 余炘洋
     * @date 2026-10-28
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional
    @Query("""
            update DigitalEmployee e
            set e.lastScheduleTime = :dueTime,
                e.updateTime = :claimTime
            where e.id = :id
              and e.isDeleted = 0
              and e.status = 1
              and e.scheduleEnabled = 1
              and (e.lastScheduleTime is null or e.lastScheduleTime < :dueTime)
            """)
    int claimScheduleSlot(@Param("id") Long id,
                          @Param("dueTime") LocalDateTime dueTime,
                          @Param("claimTime") LocalDateTime claimTime);

    /**
     * 查询启用且已开启定时的数字员工。
     *
     * @param isDeleted       删除标记
     * @param status          状态
     * @param scheduleEnabled 定时开关
     * @return 数字员工列表
     * @author 余炘洋
     * @date 2026-04-14
     */
    List<DigitalEmployee> findByIsDeletedAndStatusAndScheduleEnabled(Integer isDeleted, Integer status, Integer scheduleEnabled);

    /**
     * 按主键与删除状态查询数字员工。
     *
     * @param id        主键ID
     * @param isDeleted 删除标记
     * @return 数字员工
     * @author 余炘洋
     * @date 2026-02-28
     */
    Optional<DigitalEmployee> findByIdAndIsDeleted(Long id, Integer isDeleted);

    /**
     * 判断同租户员工编码是否重复。
     *
     * @param tenantId     租户ID
     * @param employeeCode 员工编码
     * @param isDeleted    删除标记
     * @return 是否存在
     * @author 余炘洋
     * @date 2026-02-28
     */
    boolean existsByTenantIdAndEmployeeCodeAndIsDeleted(String tenantId, String employeeCode, Integer isDeleted);
}

