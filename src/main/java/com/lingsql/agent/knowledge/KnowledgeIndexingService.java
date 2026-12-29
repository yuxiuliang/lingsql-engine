package com.lingsql.agent.knowledge;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 知识文档向量化入库服务：把已发布文档切块后写入向量库，并支持按文档标识清理旧分块。
 *
 * <p>切块策略固定为按字符窗口重叠切分，保证同一段落在边界处不丢语义；
 * 每个分块强制携带 {@code tenant_id}、{@code status} 与 {@code document_id} 元数据，
 * 这样检索侧的租户过滤、引用溯源以及文档修订/归档/删除时的旧分块清理都能生效。</p>
 *
 * <p>未装配向量库时本服务不会被创建，避免应用在没有 ES 时启动失败。</p>
 *
 * @author 余炘洋
 * @date 2026-10-05
 */
@Slf4j
@Service
@ConditionalOnBean(VectorStore.class)
@RequiredArgsConstructor
public class KnowledgeIndexingService {

    public static final String METADATA_DOCUMENT_ID = "document_id";

    private static final int CHUNK_SIZE = 800;
    private static final int CHUNK_OVERLAP = 120;
    private static final int MAX_CHUNKS_PER_DOCUMENT = 200;

    private final VectorStore vectorStore;

    /**
     * 将已发布文档写入向量库（兼容无文档主键的既有调用）。
     *
     * @param tenantId 租户标识
     * @param title    标题
     * @param content  正文
     * @param version  版本
     * @return 实际写入的分块数
     */
    public int indexPublished(String tenantId, String title, String content, String version) {
        return indexPublished(null, tenantId, title, content, version);
    }

    /**
     * 将已发布文档写入向量库，并为每个分块写入 {@code document_id} 元数据。
     *
     * @param documentId 文档主键，可为空
     * @param tenantId   租户标识
     * @param title      标题
     * @param content    正文
     * @param version    版本
     * @return 实际写入的分块数
     * @author 余炘洋
     * @date 2026-10-28
     */
    public int indexPublished(Long documentId, String tenantId, String title, String content, String version) {
        if (!StringUtils.hasText(tenantId) || !StringUtils.hasText(content)) {
            return 0;
        }
        List<Document> chunks = split(documentId, tenantId.trim(), title, content, version);
        if (chunks.isEmpty()) {
            return 0;
        }
        vectorStore.add(chunks);
        log.info("知识文档已向量化: tenantId={}, documentId={}, title={}, chunks={}",
                tenantId.trim(), documentId, title, chunks.size());
        return chunks.size();
    }

    /**
     * 按租户与文档主键清理向量库中的旧分块（用于文档更新重建、归档或删除）。
     *
     * @param tenantId   租户标识
     * @param documentId 文档主键
     * @author 余炘洋
     * @date 2026-10-28
     */
    public void removeDocument(String tenantId, Long documentId) {
        if (!StringUtils.hasText(tenantId) || documentId == null) {
            return;
        }
        FilterExpressionBuilder builder = new FilterExpressionBuilder();
        Filter.Expression filter = builder.and(
                        builder.eq("tenant_id", tenantId.trim()),
                        builder.eq(METADATA_DOCUMENT_ID, String.valueOf(documentId)))
                .build();
        vectorStore.delete(filter);
        log.info("已清理知识文档向量分块: tenantId={}, documentId={}", tenantId.trim(), documentId);
    }

    /**
     * 切块并注入租户与文档元数据。
     */
    List<Document> split(String tenantId, String title, String content, String version) {
        return split(null, tenantId, title, content, version);
    }

    /**
     * 切块并注入租户与文档元数据。
     */
    List<Document> split(Long documentId, String tenantId, String title, String content, String version) {
        List<Document> chunks = new ArrayList<>();
        int start = 0;
        int length = content.length();
        while (start < length && chunks.size() < MAX_CHUNKS_PER_DOCUMENT) {
            int end = Math.min(start + CHUNK_SIZE, length);
            String text = content.substring(start, end);
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("tenant_id", tenantId);
            metadata.put("status", "PUBLISHED");
            if (documentId != null) {
                metadata.put(METADATA_DOCUMENT_ID, String.valueOf(documentId));
            }
            metadata.put("title", title == null ? "" : title);
            metadata.put("version", version == null ? "" : version);
            metadata.put("chunk_index", chunks.size());
            chunks.add(new Document(text, metadata));
            if (end == length) {
                break;
            }
            start = end - CHUNK_OVERLAP;
            if (start < 0) {
                start = 0;
            }
        }
        return chunks;
    }
}