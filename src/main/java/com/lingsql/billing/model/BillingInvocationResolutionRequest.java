package com.lingsql.billing.model;

import com.lingsql.billing.invocation.PhysicalBillingResolutionType;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 物理调用资金裁决管理请求。
 *
 * @param evidenceHash 外部证据的 SHA-256 摘要
 * @param providerRequestId 供应商请求ID
 * @param resolutionType 裁决类型
 * @param actualTokens 已确认的实际 Token 数
 * @author 余炘洋
 * @date 2026-08-15
 */
public record BillingInvocationResolutionRequest(
        @NotBlank(message = "外部证据哈希不能为空")
        @Pattern(regexp = "[0-9a-fA-F]{64}", message = "外部证据哈希必须为64位SHA-256")
        String evidenceHash,
        @NotBlank(message = "供应商请求标识不能为空")
        @Size(max = 128, message = "供应商请求标识长度不能超过128")
        String providerRequestId,
        @NotNull(message = "裁决类型不能为空")
        PhysicalBillingResolutionType resolutionType,
        @Min(value = 0, message = "实际Token数不能为负数")
        Integer actualTokens
) {
}
