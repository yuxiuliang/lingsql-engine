package com.lingsql.agent.knowledge.model;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 知识文档更新请求。
 *
 * @author 余炘洋
 * @date 2026-10-28
 */
@Data
public class KnowledgeDocumentUpdateRequest {

    /**
     * 文档标题。
     */
    @NotBlank(message = "文档标题不能为空")
    @Size(max = 256, message = "文档标题长度不能超过 256 个字符")
    private String title;

    /**
     * 文档正文（纯文本或 Markdown 业务口径说明）。
     */
    @NotBlank(message = "文档正文不能为空")
    @Size(max = 20000, message = "文档正文长度不能超过 20000 个字符")
    private String content;

    /**
     * 文档来源说明（可为空）。
     */
    @Size(max = 128, message = "文档来源长度不能超过 128 个字符")
    private String source;

    /**
     * 文档版本号（更新已发布文档时不可清空版本号）。
     */
    @Size(max = 32, message = "文档版本号长度不能超过 32 个字符")
    private String version;
}
