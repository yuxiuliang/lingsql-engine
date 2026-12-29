package com.lingsql.billing.model;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 关闭计费验收会话请求。
 *
 * @param requestIds 会话开启后产生的精确工作流请求ID
 * @author 余炘洋
 * @date 2026-08-15
 */
public record BillingAcceptanceCloseRequest(
        @NotEmpty(message = "请求ID列表不能为空")
        @Size(max = 100, message = "单次验收最多包含100个请求ID")
        List<String> requestIds
) {
}
