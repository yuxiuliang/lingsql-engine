package com.lingsql.billing.model;

import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 对账处理请求。
 *
 * @author 余炘洋
 * @date 2026-01-29
 */
@Data
public class BillingReconcileResolveRequest {

    /**
     * 处理备注。
     *
     * @author 余炘洋
     * @date 2026-01-29
     */
    @Size(max = 500, message = "处理备注长度不能超过500")
    private String note;
}
