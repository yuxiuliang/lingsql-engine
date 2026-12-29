package com.lingsql.agent.knowledge.model;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 知识文档创建请求：创建后默认处于草稿（DRAFT）状态，需显式发布后方进入受控检索。
 *
 * @author 余炘洋
 * @date 2026-10-28
 */
@Data
public class KnowledgeDocumentCreateRequest {

    /**
     * 租户标识（平台超管可指定目标租户，租户管理员仅限本租户）。
     */
    @Size(max = 64, message = "租户标识长度不能超过 64 个字符")
    private String tenantId;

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
     * 文档来源说明（可为空，默认 MANUAL）。
     */
    @Size(max = 128, message = "文档来源长度不能超过 128 个字符")
    private String source;

    /**
     * 文档版本号（草稿阶段可为空，发布前必填）。
     */
    @Size(max = 32, message = "文档版本号长度不能超过 32 个字符")
    private String version;
}
