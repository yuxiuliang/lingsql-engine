package com.lingsql.billing.model;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;
import java.util.Map;

/**
 * 计费策略版本请求。
 *
 * @author 余炘洋
 * @date 2026-01-27
 */
@Data
public class BillingPolicyVersionRequest {

    /**
     * 版本号。
     *
     * @author 余炘洋
     * @date 2026-01-27
     */
    @Size(max = 64, message = "计费版本号长度不能超过64")
    private String versionCode;

    /**
     * 状态: 1-生效, 0-停用。
     *
     * @author 余炘洋
     * @date 2026-01-27
     */
    @Min(value = 0, message = "状态值非法")
    @Max(value = 1, message = "状态值非法")
    private Integer status;

    /**
     * 生效时间(ISO格式)。
     *
     * @author 余炘洋
     * @date 2026-01-27
     */
    @Size(max = 64, message = "生效时间格式过长")
    private String effectiveTime;

    /**
     * 模型单价配置。
     *
     * @author 余炘洋
     * @date 2026-01-27
     */
    private Map<String, Long> modelUnitCost;

    /**
     * 服务等级限额配置。
     *
     * @author 余炘洋
     * @date 2026-01-27
     */
    private Map<String, BillingLimit> serviceLevelLimit;

    /**
     * 租户类型权重。
     *
     * @author 余炘洋
     * @date 2026-01-27
     */
    private Map<String, BigDecimal> tenantTypeWeight;

    /**
     * 默认单价(点/Token)。
     *
     * @author 余炘洋
     * @date 2026-01-27
     */
    @Min(value = 0, message = "默认单价不能为负数")
    private Long defaultUnitCost;

    /**
     * 默认每日调用上限。
     *
     * @author 余炘洋
     * @date 2026-01-27
     */
    @Min(value = 0, message = "默认每日调用上限不能为负数")
    private Integer defaultDailyLimit;

    /**
     * 默认每日 Token 上限。
     *
     * @author 余炘洋
     * @date 2026-01-27
     */
    @Min(value = 0, message = "默认每日Token上限不能为负数")
    private Long defaultDailyTokenLimit;

    /**
     * 默认租户权重。
     *
     * @author 余炘洋
     * @date 2026-01-27
     */
    @DecimalMin(value = "0.0001", message = "默认租户权重必须大于0")
    private BigDecimal defaultTenantWeight;

    /**
     * 说明。
     *
     * @author 余炘洋
     * @date 2026-01-27
     */
    @Size(max = 500, message = "说明长度不能超过500")
    private String description;
}
