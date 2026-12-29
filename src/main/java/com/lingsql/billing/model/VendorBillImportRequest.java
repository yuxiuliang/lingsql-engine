package com.lingsql.billing.model;

import com.lingsql.billing.service.VendorBillImportService;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 供应商账单导入请求。
 *
 * @param csv 受控 CSV 文本
 * @author 余炘洋
 * @date 2026-10-17
 */
public record VendorBillImportRequest(
        @NotBlank(message = "供应商账单 CSV 内容不能为空")
        @Size(max = VendorBillImportService.MAX_CSV_LENGTH, message = "供应商账单 CSV 长度超过上限")
        String csv
) {
}
