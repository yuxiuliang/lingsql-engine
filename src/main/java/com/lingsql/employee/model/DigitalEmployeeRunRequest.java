package com.lingsql.employee.model;

import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 数字员工执行请求。
 *
 * @author 余炘洋
 * @date 2026-02-28
 */
@Data
public class DigitalEmployeeRunRequest {

    /**
     * 本次执行问题（可覆盖默认问题）。
     */
    @Size(max = 2000, message = "执行问题长度不能超过2000")
    private String question;

    /**
     * 触发来源（手动运行接口恒由服务端固定为 MANUAL，保留该字段仅作向后兼容）。
     */
    @Size(max = 32, message = "触发来源长度不能超过32")
    private String triggerSource;
}

