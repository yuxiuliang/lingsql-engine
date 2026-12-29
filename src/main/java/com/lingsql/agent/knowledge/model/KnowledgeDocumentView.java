package com.lingsql.agent.knowledge.model;

import com.lingsql.agent.knowledge.KnowledgeDocument;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;

/**
 * 知识文档管理视图。
 *
 * <p>基于现有 {@code t_lingsql_engine_knowledge_document} 表结构投影：
 * 不新增数据库列，{@code source} 默认返回受控来源标识，{@code updatedAt} 默认回退创建时间。</p>
 *
 * @author 余炘洋
 * @date 2026-10-28
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class KnowledgeDocumentView {

    /**
     * 默认手工录入来源标识。
     */
    public static final String DEFAULT_SOURCE = "MANUAL";

    private Long id;

    private String tenantId;

    private String title;

    private String content;

    private String source;

    private String version;

    private String status;

    private String createdBy;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    /**
     * 由持久化实体构建视图。
     *
     * @param document 知识文档实体
     * @return 文档视图
     * @author 余炘洋
     * @date 2026-10-28
     */
    public static KnowledgeDocumentView from(KnowledgeDocument document) {
        return from(document, DEFAULT_SOURCE, null, document == null ? null : document.getCreatedAt());
    }

    /**
     * 由持久化实体与本次操作上下文构建视图。
     *
     * @param document  知识文档实体
     * @param source    来源标识（为空时回退默认值）
     * @param createdBy 操作人标识（可为空）
     * @param updatedAt 更新时间（为空时回退创建时间）
     * @return 文档视图
     * @author 余炘洋
     * @date 2026-10-28
     */
    public static KnowledgeDocumentView from(KnowledgeDocument document,
                                             String source,
                                             String createdBy,
                                             LocalDateTime updatedAt) {
        if (document == null) {
            return null;
        }
        String resolvedSource = StringUtils.hasText(source) ? source.trim() : DEFAULT_SOURCE;
        LocalDateTime resolvedUpdatedAt = updatedAt != null ? updatedAt : document.getCreatedAt();
        return new KnowledgeDocumentView(
                document.getId(),
                document.getTenantId(),
                document.getTitle(),
                document.getContent(),
                resolvedSource,
                document.getVersion(),
                document.getStatus(),
                StringUtils.hasText(createdBy) ? createdBy.trim() : null,
                document.getCreatedAt(),
                resolvedUpdatedAt
        );
    }
}
