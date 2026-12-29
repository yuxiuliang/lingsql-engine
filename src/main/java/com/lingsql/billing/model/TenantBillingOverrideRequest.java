package com.lingsql.billing.model;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;

/**
 * 租户计费覆盖请求。
 *
 * @author 余炘洋
 * @date 2026-01-27
 */
@Data
public class TenantBillingOverrideRequest {

    /**
     * 加价倍率。
     *
     * @author 余炘洋
     * @date 2026-01-27
     */
    @DecimalMin(value = "0.0001", message = "加价倍率必须大于0")
    @DecimalMax(value = "1000", message = "加价倍率不能超过1000")
    private BigDecimal priceMultiplier;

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
     * 备注。
     *
     * @author 余炘洋
     * @date 2026-01-27
     */
    @Size(max = 255, message = "备注长度不能超过255")
    private String remark;
}
