package com.lingsql.web;

import com.lingsql.agent.knowledge.KnowledgeDocument;
import com.lingsql.agent.knowledge.KnowledgeDocumentService;
import com.lingsql.agent.knowledge.model.KnowledgeDocumentCreateRequest;
import com.lingsql.agent.knowledge.model.KnowledgeDocumentUpdateRequest;
import com.lingsql.agent.knowledge.model.KnowledgeDocumentView;
import com.lingsql.audit.service.AuditOperationExecutor;
import com.lingsql.common.result.ApiResponse;
import com.lingsql.common.result.PageResult;
import com.lingsql.rbac.security.RbacSecurityUtils;
import com.lingsql.rbac.security.RbacUserSession;
import com.lingsql.rbac.security.SecureTenantResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 知识库文档管理接口：按租户隔离维护业务口径文档的草稿、发布、归档与删除。
 *
 * <p>写操作统一经 {@link AuditOperationExecutor} 留痕（仅记录结构化摘要，不写入大段文档正文），
 * 租户归属由 {@link SecureTenantResolver} 强制校验，防止跨租户越权访问。</p>
 *
 * @author 余炘洋
 * @date 2026-10-28
 */
@RestController
@RequestMapping("/api/v1/admin/knowledge-documents")
@RequiredArgsConstructor
public class KnowledgeDocumentAdminController {

    private final KnowledgeDocumentService knowledgeDocumentService;
    private final AuditOperationExecutor auditOperationExecutor;

    /**
     * 分页查询知识文档列表。
     *
     * @param tenantId 租户标识（平台超管可指定目标租户，租户管理员仅限本租户）
     * @param status   文档状态（DRAFT/PUBLISHED/ARCHIVED）
     * @param keyword  标题/正文关键词
     * @param page     页码
     * @param size     每页大小
     * @return 分页结果
     * @author 余炘洋
     * @date 2026-10-28
     */
    @GetMapping
    @PreAuthorize("hasAuthority('ADMIN:KNOWLEDGE:READ')")
    public ApiResponse<PageResult<KnowledgeDocumentView>> list(
            @RequestParam(required = false) String tenantId,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        String secureTenantId = resolveListTenantId(tenantId);
        return ApiResponse.success(knowledgeDocumentService.list(secureTenantId, status, keyword, page, size));
    }

    /**
     * 新建知识文档草稿。
     *
     * @param request 创建请求
     * @param http    HTTP 请求
     * @return 新建文档视图
     * @author 余炘洋
     * @date 2026-10-28
     */
    @PostMapping
    @PreAuthorize("hasAuthority('ADMIN:KNOWLEDGE:WRITE')")
    public ApiResponse<KnowledgeDocumentView> create(
            @Valid @RequestBody KnowledgeDocumentCreateRequest request,
            HttpServletRequest http
    ) {
        String secureTenantId = SecureTenantResolver.resolveSecureTenantId(request.getTenantId());
        String operator = currentOperator();
        Map<String, Object> requestSummary = buildSummary(null, secureTenantId, request.getTitle(), request.getVersion(), KnowledgeDocumentService.STATUS_DRAFT);
        return auditOperationExecutor.execute(
                "KNOWLEDGE_DOCUMENT_CREATE",
                "KNOWLEDGE_DOCUMENT",
                requestSummary,
                http,
                () -> knowledgeDocumentService.create(secureTenantId, request, operator),
                this::viewSummary
        );
    }

    /**
     * 更新知识文档。
     *
     * @param id       文档主键
     * @param tenantId 租户标识（可选）
     * @param request  更新请求
     * @param http     HTTP 请求
     * @return 更新后文档视图
     * @author 余炘洋
     * @date 2026-10-28
     */
    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('ADMIN:KNOWLEDGE:WRITE')")
    public ApiResponse<KnowledgeDocumentView> update(
            @PathVariable Long id,
            @RequestParam(required = false) String tenantId,
            @Valid @RequestBody KnowledgeDocumentUpdateRequest request,
            HttpServletRequest http
    ) {
        boolean sysAdmin = isSysAdmin();
        String scopedTenantId = resolveScopedTenantId(tenantId, sysAdmin);
        String operator = currentOperator();
        Map<String, Object> requestSummary = buildSummary(id, scopedTenantId, request.getTitle(), request.getVersion(), null);
        return auditOperationExecutor.execute(
                "KNOWLEDGE_DOCUMENT_UPDATE",
                "KNOWLEDGE_DOCUMENT",
                requestSummary,
                http,
                () -> knowledgeDocumentService.update(id, scopedTenantId, sysAdmin, request, operator),
                this::viewSummary
        );
    }

    /**
     * 发布知识文档并同步向量索引。
     *
     * @param id       文档主键
     * @param tenantId 租户标识（可选）
     * @param http     HTTP 请求
     * @return 发布后文档视图
     * @author 余炘洋
     * @date 2026-10-28
     */
    @PostMapping("/{id}/publish")
    @PreAuthorize("hasAuthority('ADMIN:KNOWLEDGE:WRITE')")
    public ApiResponse<KnowledgeDocumentView> publish(
            @PathVariable Long id,
            @RequestParam(required = false) String tenantId,
            HttpServletRequest http
    ) {
        boolean sysAdmin = isSysAdmin();
        String scopedTenantId = resolveScopedTenantId(tenantId, sysAdmin);
        String operator = currentOperator();
        Map<String, Object> requestSummary = buildSummary(id, scopedTenantId, null, null, KnowledgeDocumentService.STATUS_PUBLISHED);
        return auditOperationExecutor.execute(
                "KNOWLEDGE_DOCUMENT_PUBLISH",
                "KNOWLEDGE_DOCUMENT",
                requestSummary,
                http,
                () -> knowledgeDocumentService.publish(id, scopedTenantId, sysAdmin, operator),
                this::viewSummary
        );
    }

    /**
     * 归档下线知识文档并清理向量分块。
     *
     * @param id       文档主键
     * @param tenantId 租户标识（可选）
     * @param http     HTTP 请求
     * @return 归档后文档视图
     * @author 余炘洋
     * @date 2026-10-28
     */
    @PostMapping("/{id}/archive")
    @PreAuthorize("hasAuthority('ADMIN:KNOWLEDGE:WRITE')")
    public ApiResponse<KnowledgeDocumentView> archive(
            @PathVariable Long id,
            @RequestParam(required = false) String tenantId,
            HttpServletRequest http
    ) {
        boolean sysAdmin = isSysAdmin();
        String scopedTenantId = resolveScopedTenantId(tenantId, sysAdmin);
        String operator = currentOperator();
        Map<String, Object> requestSummary = buildSummary(id, scopedTenantId, null, null, KnowledgeDocumentService.STATUS_ARCHIVED);
        return auditOperationExecutor.execute(
                "KNOWLEDGE_DOCUMENT_ARCHIVE",
                "KNOWLEDGE_DOCUMENT",
                requestSummary,
                http,
                () -> knowledgeDocumentService.archive(id, scopedTenantId, sysAdmin, operator),
                this::viewSummary
        );
    }

    /**
     * 删除知识文档（先清理向量分块再删除记录）。
     *
     * @param id       文档主键
     * @param tenantId 租户标识（可选）
     * @param http     HTTP 请求
     * @return 空响应
     * @author 余炘洋
     * @date 2026-10-28
     */
    @DeleteMapping("/{id}")
    @PreAuthorize("hasAuthority('ADMIN:KNOWLEDGE:WRITE')")
    public ApiResponse<Void> delete(
            @PathVariable Long id,
            @RequestParam(required = false) String tenantId,
            HttpServletRequest http
    ) {
        boolean sysAdmin = isSysAdmin();
        String scopedTenantId = resolveScopedTenantId(tenantId, sysAdmin);
        Map<String, Object> requestSummary = buildSummary(id, scopedTenantId, null, null, null);
        Map<String, Object> successSummary = new LinkedHashMap<>(requestSummary);
        return auditOperationExecutor.execute(
                "KNOWLEDGE_DOCUMENT_DELETE",
                "KNOWLEDGE_DOCUMENT",
                requestSummary,
                http,
                () -> {
                    KnowledgeDocument deleted = knowledgeDocumentService.delete(id, scopedTenantId, sysAdmin);
                    successSummary.putAll(buildSummary(
                            deleted.getId(), deleted.getTenantId(), deleted.getTitle(), deleted.getVersion(), deleted.getStatus()));
                    return null;
                },
                ignored -> successSummary
        );
    }

    private String resolveListTenantId(String inputTenantId) {
        boolean sysAdmin = isSysAdmin();
        if (sysAdmin && !StringUtils.hasText(inputTenantId)) {
            return null;
        }
        return SecureTenantResolver.resolveSecureTenantId(inputTenantId);
    }

    private String resolveScopedTenantId(String inputTenantId, boolean sysAdmin) {
        if (sysAdmin && !StringUtils.hasText(inputTenantId)) {
            return null;
        }
        return SecureTenantResolver.resolveSecureTenantId(inputTenantId);
    }

    private boolean isSysAdmin() {
        return SecureTenantResolver.isSysAdmin(RbacSecurityUtils.currentSession());
    }

    private String currentOperator() {
        RbacUserSession session = RbacSecurityUtils.currentSession();
        if (session == null) {
            return null;
        }
        if (StringUtils.hasText(session.getUsername())) {
            return session.getUsername();
        }
        return session.getUserId() == null ? null : String.valueOf(session.getUserId());
    }

    private Map<String, Object> viewSummary(KnowledgeDocumentView view) {
        if (view == null) {
            return Map.of();
        }
        return buildSummary(view.getId(), view.getTenantId(), view.getTitle(), view.getVersion(), view.getStatus());
    }

    private Map<String, Object> buildSummary(Long id, String tenantId, String title, String version, String status) {
        Map<String, Object> summary = new LinkedHashMap<>();
        if (id != null) {
            summary.put("id", id);
        }
        if (StringUtils.hasText(tenantId)) {
            summary.put("tenantId", tenantId.trim());
        }
        if (StringUtils.hasText(title)) {
            summary.put("title", title.trim());
        }
        if (StringUtils.hasText(version)) {
            summary.put("version", version.trim());
        }
        if (StringUtils.hasText(status)) {
            summary.put("status", status);
        }
        return summary;
    }
}
