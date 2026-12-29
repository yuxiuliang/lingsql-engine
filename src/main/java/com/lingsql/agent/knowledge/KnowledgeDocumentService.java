package com.lingsql.agent.knowledge;

import com.lingsql.agent.knowledge.model.KnowledgeDocumentCreateRequest;
import com.lingsql.agent.knowledge.model.KnowledgeDocumentUpdateRequest;
import com.lingsql.agent.knowledge.model.KnowledgeDocumentView;
import com.lingsql.agent.memory.MemoryContentGuard;
import com.lingsql.common.exception.BizException;
import com.lingsql.common.exception.ErrorCode;
import com.lingsql.common.pagination.PageParam;
import com.lingsql.common.pagination.PageParamResolver;
import com.lingsql.common.result.PageResult;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 知识文档管理服务：提供租户隔离的草稿录入、编辑、发布、归档、删除与向量索引同步闭环。
 *
 * <p>受控边界：</p>
 * <ul>
 *     <li>所有写操作在落库前经 {@link MemoryContentGuard} 拦截疑似 Prompt 注入与明显敏感信息；</li>
 *     <li>仅 {@code PUBLISHED} 状态且带非空版本号的文档可进入 {@code knowledge_retrieve} 检索；</li>
 *     <li>更新已发布文档时保留 {@code PUBLISHED} 状态并立即同步重建向量分块（未启用向量库时安全跳过）；</li>
 *     <li>归档与删除时先清理该文档对应的向量分块，确保下线文档不再被语义召回。</li>
 * </ul>
 *
 * @author 余炘洋
 * @date 2026-10-28
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KnowledgeDocumentService {

    public static final String STATUS_DRAFT = "DRAFT";
    public static final String STATUS_PUBLISHED = "PUBLISHED";
    public static final String STATUS_ARCHIVED = "ARCHIVED";

    private static final int MAX_TITLE_LENGTH = 256;
    private static final int MAX_CONTENT_LENGTH = 20_000;
    private static final int MAX_VERSION_LENGTH = 32;
    private static final Set<String> VALID_STATUSES = Set.of(STATUS_DRAFT, STATUS_PUBLISHED, STATUS_ARCHIVED);

    private final KnowledgeDocumentRepository repository;
    private final MemoryContentGuard memoryContentGuard;
    private final PageParamResolver pageParamResolver;
    private final ObjectProvider<KnowledgeIndexingService> indexingServiceProvider;

    /**
     * 分页查询知识文档列表。
     *
     * @param tenantId 租户标识（非平台超管必须指定，平台超管为空时查全量）
     * @param status   状态过滤（可选：DRAFT/PUBLISHED/ARCHIVED）
     * @param keyword  关键词过滤（匹配标题或正文，自动转义 LIKE 通配符）
     * @param page     页码（从 1 开始）
     * @param size     每页条数
     * @return 分页视图
     * @author 余炘洋
     * @date 2026-10-28
     */
    public PageResult<KnowledgeDocumentView> list(String tenantId,
                                                  String status,
                                                  String keyword,
                                                  int page,
                                                  int size) {
        String normalizedTenantId = normalizeOptional(tenantId);
        String normalizedStatus = normalizeStatusFilter(status);
        String normalizedKeyword = normalizeOptional(keyword);
        PageParam param = pageParamResolver.resolve(page, size);

        Specification<KnowledgeDocument> spec = (root, query, cb) -> {
            var predicate = cb.conjunction();
            if (normalizedTenantId != null) {
                predicate = cb.and(predicate, cb.equal(root.get("tenantId"), normalizedTenantId));
            }
            if (normalizedStatus != null) {
                predicate = cb.and(predicate, cb.equal(root.get("status"), normalizedStatus));
            }
            if (normalizedKeyword != null) {
                String pattern = "%" + DbKnowledgeCorpusProvider.escapeLike(normalizedKeyword.toLowerCase(Locale.ROOT)) + "%";
                var titleLike = cb.like(cb.lower(cb.coalesce(root.get("title"), "")), pattern, '\\');
                var contentLike = cb.like(cb.lower(cb.coalesce(root.get("content"), "")), pattern, '\\');
                predicate = cb.and(predicate, cb.or(titleLike, contentLike));
            }
            return predicate;
        };

        PageRequest pageable = PageRequest.of(
                Math.max(param.page() - 1, 0),
                param.size(),
                Sort.by(Sort.Direction.DESC, "createdAt").and(Sort.by(Sort.Direction.DESC, "id"))
        );
        Page<KnowledgeDocument> resultPage = repository.findAll(spec, pageable);
        List<KnowledgeDocumentView> views = resultPage.getContent().stream()
                .map(KnowledgeDocumentView::from)
                .toList();
        return new PageResult<>(views, resultPage.getTotalElements(), param.page(), param.size());
    }

    /**
     * 创建知识文档草稿。
     *
     * @param tenantId 归属租户标识
     * @param request  创建请求
     * @param operator 操作人标识
     * @return 新建文档视图
     * @author 余炘洋
     * @date 2026-10-28
     */
    @Transactional
    public KnowledgeDocumentView create(String tenantId,
                                        KnowledgeDocumentCreateRequest request,
                                        String operator) {
        String safeTenantId = requireTenantId(tenantId);
        if (request == null) {
            throw new BizException(ErrorCode.INVALID_PARAM, "知识文档请求体不能为空");
        }
        String title = validateAndNormalizeTitle(request.getTitle());
        String content = validateAndNormalizeContent(request.getContent());
        String version = normalizeVersion(request.getVersion());

        LocalDateTime now = LocalDateTime.now();
        KnowledgeDocument document = new KnowledgeDocument();
        document.setTenantId(safeTenantId);
        document.setTitle(title);
        document.setContent(content);
        document.setVersion(version);
        document.setStatus(STATUS_DRAFT);
        document.setCreatedAt(now);
        KnowledgeDocument saved = repository.save(document);
        log.info("创建知识文档草稿: tenantId={}, documentId={}, version={}",
                safeTenantId, saved.getId(), saved.getVersion());
        return KnowledgeDocumentView.from(saved, request.getSource(), operator, now);
    }

    /**
     * 更新知识文档。
     *
     * <p>若原文档已处于 {@code PUBLISHED} 状态，保持 {@code PUBLISHED}、强制非空版本号并同步重建向量索引；
     * {@code DRAFT} 与 {@code ARCHIVED} 文档仅更新数据库内容，不写入向量库。</p>
     *
     * @param id       文档主键
     * @param tenantId 租户范围（非平台超管必填，平台超管为空时按主键定位）
     * @param sysAdmin 是否平台超管
     * @param request  更新请求
     * @param operator 操作人标识
     * @return 更新后文档视图
     * @author 余炘洋
     * @date 2026-10-28
     */
    @Transactional
    public KnowledgeDocumentView update(Long id,
                                        String tenantId,
                                        boolean sysAdmin,
                                        KnowledgeDocumentUpdateRequest request,
                                        String operator) {
        if (request == null) {
            throw new BizException(ErrorCode.INVALID_PARAM, "知识文档请求体不能为空");
        }
        KnowledgeDocument document = loadScoped(id, tenantId, sysAdmin);
        String title = validateAndNormalizeTitle(request.getTitle());
        String content = validateAndNormalizeContent(request.getContent());
        String updatedVersion = request.getVersion() == null
                ? document.getVersion()
                : normalizeVersion(request.getVersion());
        if (STATUS_PUBLISHED.equals(document.getStatus()) && !StringUtils.hasText(updatedVersion)) {
            throw new BizException(ErrorCode.INVALID_PARAM, "已发布知识文档版本号不能为空");
        }

        document.setTitle(title);
        document.setContent(content);
        document.setVersion(updatedVersion);
        KnowledgeDocument saved = repository.save(document);
        if (STATUS_PUBLISHED.equals(saved.getStatus())) {
            syncPublishedVectorIndex(saved);
        }
        log.info("更新知识文档: tenantId={}, documentId={}, status={}, version={}",
                saved.getTenantId(), saved.getId(), saved.getStatus(), saved.getVersion());
        return KnowledgeDocumentView.from(saved, request.getSource(), operator, LocalDateTime.now());
    }

    /**
     * 发布知识文档：强制非空版本号与正文安全校验，并将文档同步向量化。
     *
     * @param id       文档主键
     * @param tenantId 租户范围
     * @param sysAdmin 是否平台超管
     * @param operator 操作人标识
     * @return 发布后文档视图
     * @author 余炘洋
     * @date 2026-10-28
     */
    @Transactional
    public KnowledgeDocumentView publish(Long id, String tenantId, boolean sysAdmin, String operator) {
        KnowledgeDocument document = loadScoped(id, tenantId, sysAdmin);
        if (!StringUtils.hasText(document.getVersion())) {
            throw new BizException(ErrorCode.INVALID_PARAM, "发布知识文档前必须填写版本号");
        }
        validateAndNormalizeTitle(document.getTitle());
        validateAndNormalizeContent(document.getContent());

        document.setStatus(STATUS_PUBLISHED);
        KnowledgeDocument saved = repository.save(document);
        syncPublishedVectorIndex(saved);
        log.info("发布知识文档: tenantId={}, documentId={}, version={}",
                saved.getTenantId(), saved.getId(), saved.getVersion());
        return KnowledgeDocumentView.from(saved, KnowledgeDocumentView.DEFAULT_SOURCE, operator, LocalDateTime.now());
    }

    /**
     * 归档下线知识文档：标记 {@code ARCHIVED} 并清理向量分块。
     *
     * @param id       文档主键
     * @param tenantId 租户范围
     * @param sysAdmin 是否平台超管
     * @param operator 操作人标识
     * @return 归档后文档视图
     * @author 余炘洋
     * @date 2026-10-28
     */
    @Transactional
    public KnowledgeDocumentView archive(Long id, String tenantId, boolean sysAdmin, String operator) {
        KnowledgeDocument document = loadScoped(id, tenantId, sysAdmin);
        document.setStatus(STATUS_ARCHIVED);
        KnowledgeDocument saved = repository.save(document);
        removeVectorIndex(saved.getTenantId(), saved.getId());
        log.info("归档知识文档: tenantId={}, documentId={}, version={}",
                saved.getTenantId(), saved.getId(), saved.getVersion());
        return KnowledgeDocumentView.from(saved, KnowledgeDocumentView.DEFAULT_SOURCE, operator, LocalDateTime.now());
    }

    /**
     * 删除知识文档：先清理向量分块再删除数据库记录，返回被删文档摘要供审计。
     *
     * @param id       文档主键
     * @param tenantId 租户范围
     * @param sysAdmin 是否平台超管
     * @return 已删除的文档快照
     * @author 余炘洋
     * @date 2026-10-28
     */
    @Transactional
    public KnowledgeDocument delete(Long id, String tenantId, boolean sysAdmin) {
        KnowledgeDocument document = loadScoped(id, tenantId, sysAdmin);
        removeVectorIndex(document.getTenantId(), document.getId());
        repository.delete(document);
        log.info("删除知识文档: tenantId={}, documentId={}, status={}",
                document.getTenantId(), document.getId(), document.getStatus());
        return document;
    }

    private KnowledgeDocument loadScoped(Long id, String tenantId, boolean sysAdmin) {
        if (id == null) {
            throw new BizException(ErrorCode.INVALID_PARAM, "知识文档标识不能为空");
        }
        String normalizedTenant = normalizeOptional(tenantId);
        if (normalizedTenant != null) {
            return repository.findByIdAndTenantId(id, normalizedTenant)
                    .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "知识文档不存在"));
        }
        if (!sysAdmin) {
            throw new BizException(ErrorCode.INVALID_PARAM, "租户标识不能为空");
        }
        return repository.findById(id)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "知识文档不存在"));
    }

    private void syncPublishedVectorIndex(KnowledgeDocument document) {
        KnowledgeIndexingService indexingService = indexingServiceProvider == null
                ? null : indexingServiceProvider.getIfAvailable();
        if (indexingService == null) {
            return;
        }
        indexingService.removeDocument(document.getTenantId(), document.getId());
        indexingService.indexPublished(
                document.getId(),
                document.getTenantId(),
                document.getTitle(),
                document.getContent(),
                document.getVersion()
        );
    }

    private void removeVectorIndex(String tenantId, Long documentId) {
        KnowledgeIndexingService indexingService = indexingServiceProvider == null
                ? null : indexingServiceProvider.getIfAvailable();
        if (indexingService == null) {
            return;
        }
        indexingService.removeDocument(tenantId, documentId);
    }

    private String validateAndNormalizeTitle(String rawTitle) {
        if (!StringUtils.hasText(rawTitle)) {
            throw new BizException(ErrorCode.INVALID_PARAM, "文档标题不能为空");
        }
        String normalized = rawTitle.trim();
        if (normalized.length() > MAX_TITLE_LENGTH) {
            throw new BizException(ErrorCode.INVALID_PARAM, "文档标题长度不能超过 " + MAX_TITLE_LENGTH + " 个字符");
        }
        validateGuard(normalized, "文档标题");
        return normalized;
    }

    private String validateAndNormalizeContent(String rawContent) {
        if (!StringUtils.hasText(rawContent)) {
            throw new BizException(ErrorCode.INVALID_PARAM, "文档正文不能为空");
        }
        String normalized = rawContent.trim();
        if (normalized.length() > MAX_CONTENT_LENGTH) {
            throw new BizException(ErrorCode.INVALID_PARAM, "文档正文长度不能超过 " + MAX_CONTENT_LENGTH + " 个字符");
        }
        validateGuard(normalized, "文档正文");
        return normalized;
    }

    private void validateGuard(String text, String fieldLabel) {
        if (memoryContentGuard.containsInjection(text)) {
            throw new BizException(ErrorCode.SECURITY_VIOLATION, fieldLabel + "包含疑似 Prompt 注入指令，已拒绝保存");
        }
        if (memoryContentGuard.containsSensitive(text)) {
            throw new BizException(ErrorCode.SECURITY_VIOLATION, fieldLabel + "包含敏感信息，已拒绝保存");
        }
    }

    private String normalizeVersion(String version) {
        String normalized = normalizeOptional(version);
        if (normalized != null && normalized.length() > MAX_VERSION_LENGTH) {
            throw new BizException(ErrorCode.INVALID_PARAM, "文档版本号长度不能超过 " + MAX_VERSION_LENGTH + " 个字符");
        }
        return normalized;
    }

    private String normalizeStatusFilter(String status) {
        String normalized = normalizeOptional(status);
        if (normalized == null) {
            return null;
        }
        String upper = normalized.toUpperCase(Locale.ROOT);
        if (!VALID_STATUSES.contains(upper)) {
            throw new BizException(ErrorCode.INVALID_PARAM, "知识文档状态取值非法");
        }
        return upper;
    }

    private String requireTenantId(String tenantId) {
        String normalized = normalizeOptional(tenantId);
        if (normalized == null) {
            throw new BizException(ErrorCode.INVALID_PARAM, "租户标识不能为空");
        }
        return normalized;
    }

    private String normalizeOptional(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }
}
