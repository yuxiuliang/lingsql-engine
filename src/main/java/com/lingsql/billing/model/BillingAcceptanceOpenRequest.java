package com.lingsql.billing.model;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 开启计费验收会话请求。
 *
 * @param tenantId 试点租户ID
 * @author 余炘洋
 * @date 2026-08-15
 */
public record BillingAcceptanceOpenRequest(
        @NotBlank(message = "租户ID不能为空")
        @Size(max = 64, message = "租户ID长度不能超过64")
        String tenantId
) {
}
