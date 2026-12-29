package com.lingsql.employee;

import com.lingsql.agent.plugin.AgentPluginException;
import com.lingsql.billing.invocation.PhysicalBillingException;
import com.lingsql.common.exception.BizException;
import com.lingsql.common.exception.ErrorCode;
import com.lingsql.employee.entity.DigitalEmployee;
import com.lingsql.employee.entity.DigitalEmployeeRunLog;
import com.lingsql.employee.repository.DigitalEmployeeRepository;
import com.lingsql.employee.repository.DigitalEmployeeRunLogRepository;
import java.time.LocalDateTime;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * 数字员工执行失败记账。
 *
 * <p>使用独立短事务（{@code REQUIRES_NEW}）落地失败运行日志并推进定时游标，
 * 并对异常原因统一归类脱敏，禁止将底层数据库、JPA 或堆栈细节写入运行日志或暴露到管理端。</p>
 *
 * @author 余炘洋
 * @date 2026-10-26
 */
@Component
public class DigitalEmployeeRunRecorder {

    private static final String TRIGGER_SOURCE_SCHEDULED = "SCHEDULED";
    private static final String TRIGGER_SOURCE_MANUAL = "MANUAL";
    private static final int FAILURE_STATUS = 0;
    private static final int MAX_ERROR_LENGTH = 256;
    private static final String EMPTY_ERROR_MESSAGE = "执行失败，未返回具体原因";
    private static final String GENERIC_ERROR_MESSAGE = "数字员工执行失败，请检查任务配置";
    private static final String TENANT_DB_MISSING_MESSAGE = "租户数据源配置不存在";
    private static final String MODEL_UNAVAILABLE_MESSAGE = "当前无可用模型配置，请检查租户模型授权与健康状态";
    private static final String BILLING_ERROR_MESSAGE = "模型计费或配额校验未完成，请核对租户余额与计费状态";
    private static final String SECURITY_BLOCKED_MESSAGE = "查询未通过安全合规校验，已拦截执行";
    private static final String DEADLINE_EXCEEDED_MESSAGE = "数字员工执行超时，请缩小查询范围或稍后重试";
    private static final String BUDGET_EXHAUSTED_MESSAGE = "数字员工运行预算超限";
    private static final String POLICY_DENIED_MESSAGE = "插件策略未授权本次执行";

    private static final Pattern INTERNAL_ERROR_PATTERN = Pattern.compile(
            "(?i)(exception|rollback|jdbc|sqlstate|hibernate|jpa|org\\.springframework|com\\.mysql|"
                    + "statementcallback|bad sql|cannot acquire|doesn't exist|unknown column|unknown table|"
                    + "syntax error|stacktrace|duplicate entry|constraintviolation|\\bselect\\s+|\\bfrom\\s+|\\r|\\n)"
    );

    private final DigitalEmployeeRepository employeeRepository;
    private final DigitalEmployeeRunLogRepository runLogRepository;

    public DigitalEmployeeRunRecorder(DigitalEmployeeRepository employeeRepository,
                                      DigitalEmployeeRunLogRepository runLogRepository) {
        this.employeeRepository = employeeRepository;
        this.runLogRepository = runLogRepository;
    }

    /**
     * 记录一次定时执行失败，并推进游标（接收受控异常，自动归类脱敏）。
     *
     * @param employeeId           员工ID
     * @param expectedScheduleTime 本次计划触发时间
     * @param cause                原始异常
     * @return 新增运行日志ID；员工不存在时返回 null
     * @author 余炘洋
     * @date 2026-10-28
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Long recordScheduledFailureCause(Long employeeId, LocalDateTime expectedScheduleTime, Throwable cause) {
        return record(employeeId, TRIGGER_SOURCE_SCHEDULED, expectedScheduleTime, classifyFailure(cause));
    }

    /**
     * 记录一次定时执行失败，并推进游标。
     *
     * <p>独立事务：即使调用方事务已回滚，本方法的写入仍然提交。</p>
     *
     * @param employeeId           员工ID
     * @param expectedScheduleTime 本次计划触发时间；推进游标后调度器才不会重复重试
     * @param errorMessage         失败原因
     * @return 新增运行日志ID；员工不存在时返回 null
     * @author 余炘洋
     * @date 2026-10-26
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Long recordScheduledFailure(Long employeeId, LocalDateTime expectedScheduleTime, String errorMessage) {
        return record(employeeId, TRIGGER_SOURCE_SCHEDULED, expectedScheduleTime, sanitizeMessage(errorMessage));
    }

    /**
     * 记录一次手动执行失败（接收受控异常，自动归类脱敏，不推进定时游标）。
     *
     * @param employeeId 员工ID
     * @param cause      原始异常
     * @return 新增运行日志ID；员工不存在时返回 null
     * @author 余炘洋
     * @date 2026-10-28
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Long recordManualFailureCause(Long employeeId, Throwable cause) {
        return record(employeeId, TRIGGER_SOURCE_MANUAL, null, classifyFailure(cause));
    }

    /**
     * 记录一次手动执行失败。
     *
     * <p>手动执行不影响定时游标，因此不推进 {@code lastScheduleTime}——否则一次后台点错
     * 就会把当天的定时任务“顶掉”。</p>
     *
     * @param employeeId   员工ID
     * @param errorMessage 失败原因
     * @return 新增运行日志ID；员工不存在时返回 null
     * @author 余炘洋
     * @date 2026-10-26
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Long recordManualFailure(Long employeeId, String errorMessage) {
        return record(employeeId, TRIGGER_SOURCE_MANUAL, null, sanitizeMessage(errorMessage));
    }

    /**
     * 对异常原因链进行受控归类与脱敏，禁止将底层数据库或框架异常原文落库。
     *
     * @param cause 原始异常
     * @return 脱敏后的受控失败原因
     * @author 余炘洋
     * @date 2026-10-28
     */
    public String classifyFailure(Throwable cause) {
        if (cause == null) {
            return EMPTY_ERROR_MESSAGE;
        }
        Throwable current = cause;
        while (current != null) {
            if (current instanceof PhysicalBillingException) {
                return BILLING_ERROR_MESSAGE;
            }
            if (current instanceof BizException bizException) {
                return classifyBizException(bizException);
            }
            if (current instanceof AgentPluginException pluginException) {
                return switch (pluginException.getReason()) {
                    case DEADLINE_EXCEEDED -> DEADLINE_EXCEEDED_MESSAGE;
                    case BUDGET_EXHAUSTED -> BUDGET_EXHAUSTED_MESSAGE;
                    case POLICY_DENIED -> POLICY_DENIED_MESSAGE;
                    case CONTRACT_VIOLATION, PLUGIN_FAILED -> GENERIC_ERROR_MESSAGE;
                };
            }
            current = current.getCause();
        }
        return GENERIC_ERROR_MESSAGE;
    }

    private String classifyBizException(BizException bizException) {
        ErrorCode code = bizException.getErrorCode();
        if (code == null) {
            return GENERIC_ERROR_MESSAGE;
        }
        return switch (code) {
            case TENANT_DB_CONFIG_NOT_FOUND -> TENANT_DB_MISSING_MESSAGE;
            case MODEL_UNAVAILABLE, MODEL_NOT_FOUND -> MODEL_UNAVAILABLE_MESSAGE;
            case BILLING_BALANCE_INSUFFICIENT, BILLING_QUOTA_EXCEEDED, BILLING_INVALID, BILLING_PLAN_CONFLICT -> BILLING_ERROR_MESSAGE;
            case SECURITY_WRITE_BLOCKED, SECURITY_TENANT_SCOPE_BLOCKED, SECURITY_ALLOWLIST_BLOCKED, SECURITY_VIOLATION -> SECURITY_BLOCKED_MESSAGE;
            case INVALID_PARAM, NOT_FOUND, CONFLICT, CONFIG_INVALID -> sanitizeMessage(bizException.getMessage());
            default -> GENERIC_ERROR_MESSAGE;
        };
    }

    private Long record(Long employeeId, String triggerSource, LocalDateTime expectedScheduleTime, String safeMessage) {
        if (employeeId == null) {
            return null;
        }
        DigitalEmployee employee = employeeRepository.findById(employeeId).orElse(null);
        if (employee == null) {
            return null;
        }
        LocalDateTime now = LocalDateTime.now();

        DigitalEmployeeRunLog runLog = new DigitalEmployeeRunLog();
        runLog.setEmployeeId(employeeId);
        runLog.setTenantId(employee.getTenantId());
        runLog.setTriggerSource(triggerSource);
        runLog.setQuestion(employee.getDefaultQuestion());
        runLog.setSuccess(FAILURE_STATUS);
        runLog.setErrorMessage(safeMessage);
        runLog.setResultRows(0);
        runLog.setDurationMs(0L);
        runLog.setCreateTime(now);
        Long runLogId = runLogRepository.save(runLog).getId();

        long runCount = employee.getRunCount() == null ? 0L : employee.getRunCount();
        employee.setRunCount(runCount + 1);
        employee.setLastRunStatus(FAILURE_STATUS);
        employee.setLastRunTime(now);
        employee.setLastErrorMessage(safeMessage);
        if (expectedScheduleTime != null
                && (employee.getLastScheduleTime() == null || employee.getLastScheduleTime().isBefore(expectedScheduleTime))) {
            employee.setLastScheduleTime(expectedScheduleTime);
        }
        employee.setUpdateTime(now);
        employeeRepository.save(employee);
        return runLogId;
    }

    private String sanitizeMessage(String message) {
        if (!StringUtils.hasText(message)) {
            return EMPTY_ERROR_MESSAGE;
        }
        String trimmed = message.trim();
        if (INTERNAL_ERROR_PATTERN.matcher(trimmed).find()) {
            return GENERIC_ERROR_MESSAGE;
        }
        return trimmed.length() <= MAX_ERROR_LENGTH ? trimmed : trimmed.substring(0, MAX_ERROR_LENGTH);
    }
}
