package com.lingsql.employee.model;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

/**
 * 数字员工创建请求。
 *
 * @author 余炘洋
 * @date 2026-02-28
 */
@Data
public class DigitalEmployeeCreateRequest {

    /**
     * 目标租户ID（执行 SQL 的租户）。
     */
    @NotBlank(message = "租户ID不能为空")
    @Size(max = 64, message = "租户ID长度不能超过64")
    private String tenantId;

    /**
     * 员工编码（可为空，系统自动生成）。
     */
    @Size(max = 64, message = "员工编码长度不能超过64")
    private String employeeCode;

    /**
     * 员工名称。
     */
    @NotBlank(message = "员工名称不能为空")
    @Size(max = 128, message = "员工名称长度不能超过128")
    private String employeeName;

    /**
     * 岗位角色。
     */
    @Size(max = 128, message = "岗位角色长度不能超过128")
    private String roleName;

    /**
     * 业务场景。
     */
    @Size(max = 255, message = "业务场景长度不能超过255")
    private String scenario;

    /**
     * 提示词模板。
     */
    @Size(max = 4000, message = "提示词模板长度不能超过4000")
    private String promptTemplate;

    /**
     * 默认执行问题。
     */
    @NotBlank(message = "默认执行问题不能为空")
    @Size(max = 2000, message = "默认执行问题长度不能超过2000")
    private String defaultQuestion;

    /**
     * 是否启用定时执行: 1-启用, 0-停用。
     */
    @Min(value = 0, message = "定时开关取值非法")
    @Max(value = 1, message = "定时开关取值非法")
    private Integer scheduleEnabled;

    /**
     * 定时执行 Cron。
     */
    @Size(max = 64, message = "定时执行 Cron 长度不能超过64")
    private String scheduleCron;

    /**
     * 是否启用告警: 1-启用, 0-停用。
     */
    @Min(value = 0, message = "告警开关取值非法")
    @Max(value = 1, message = "告警开关取值非法")
    private Integer alertEnabled;

    /**
     * 告警规则类型。
     */
    @Size(max = 32, message = "告警规则类型长度不能超过32")
    private String alertRuleType;

    /**
     * 结果行数阈值。
     */
    @Min(value = 0, message = "结果行数阈值不能小于0")
    private Integer alertThreshold;

    /**
     * 是否启用结果推送: 1-启用, 0-停用。
     */
    @Min(value = 0, message = "结果推送开关取值非法")
    @Max(value = 1, message = "结果推送开关取值非法")
    private Integer pushEnabled;

    /**
     * 结果推送通道列表。
     */
    @Size(max = 10, message = "结果推送通道数量不能超过10")
    private List<@Size(max = 32, message = "推送通道标识长度不能超过32") String> pushChannels;

    /**
     * 推送时附带的结果预览最大行数。
     */
    @Min(value = 0, message = "结果推送预览行数不能小于0")
    @Max(value = 100, message = "结果推送预览行数不能大于100")
    private Integer pushMaxRows;

    /**
     * 推送标题模板。
     */
    @Size(max = 255, message = "结果推送标题模板长度不能超过255")
    private String pushTitleTemplate;

    /**
     * 推送摘要模板。
     */
    @Size(max = 2000, message = "结果推送摘要模板长度不能超过2000")
    private String pushMessageTemplate;

    /**
     * 状态: 1-启用, 0-停用。
     */
    @Min(value = 0, message = "状态取值非法")
    @Max(value = 1, message = "状态取值非法")
    private Integer status;

    /**
     * 备注。
     */
    @Size(max = 255, message = "备注长度不能超过255")
    private String remark;
}

