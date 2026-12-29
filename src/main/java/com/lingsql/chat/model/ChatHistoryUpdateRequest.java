package com.lingsql.chat.model;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 聊天历史更新请求体。
 *
 * @author 余炘洋
 * @date 2026-01-23
 */
@Data
public class ChatHistoryUpdateRequest {

    /**
     * 历史问题标题。
     *
     * @author 余炘洋
     * @date 2026-01-23
     */
    @NotBlank(message = "标题不能为空")
    @Size(max = 255, message = "标题长度不能超过255个字符")
    private String question;
}
