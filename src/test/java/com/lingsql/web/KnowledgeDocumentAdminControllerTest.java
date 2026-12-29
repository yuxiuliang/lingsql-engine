package com.lingsql.web;

import com.lingsql.agent.knowledge.KnowledgeDocument;
import com.lingsql.agent.knowledge.KnowledgeDocumentService;
import com.lingsql.agent.knowledge.model.KnowledgeDocumentCreateRequest;
import com.lingsql.agent.knowledge.model.KnowledgeDocumentUpdateRequest;
import com.lingsql.agent.knowledge.model.KnowledgeDocumentView;
import com.lingsql.audit.service.AuditOperationExecutor;
import com.lingsql.common.result.ApiResponse;
import com.lingsql.common.result.PageResult;
import com.lingsql.rbac.security.RbacUserSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.InputStream;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 知识库文档管理接口测试：租户隔离、审计脱敏、发布/归档/删除委派与 RBAC 种子校验。
 *
 * @author 余炘洋
 * @date 2026-10-28
 */
class KnowledgeDocumentAdminControllerTest {

    private KnowledgeDocumentService knowledgeDocumentService;
    private AuditOperationExecutor auditOperationExecutor;
    private KnowledgeDocumentAdminController controller;

    @BeforeEach
    void setUp() {
        knowledgeDocumentService = Mockito.mock(KnowledgeDocumentService.class);
        auditOperationExecutor = Mockito.mock(AuditOperationExecutor.class);
        controller = new KnowledgeDocumentAdminController(knowledgeDocumentService, auditOperationExecutor);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void listShouldScopeToSessionTenantForTenantAdmin() {
        bindTenantAdmin("tenant-a", "alice");
        KnowledgeDocumentView view = sampleView(1L, "tenant-a", "GMV口径", "PUBLISHED");
        when(knowledgeDocumentService.list("tenant-a", "PUBLISHED", "GMV", 1, 20))
                .thenReturn(new PageResult<>(List.of(view), 1L, 1, 20));

        ApiResponse<PageResult<KnowledgeDocumentView>> response =
                controller.list(null, "PUBLISHED", "GMV", 1, 20);

        assertEquals(200, response.getCode());
        assertEquals(1, response.getData().getList().size());
        verify(knowledgeDocumentService).list("tenant-a", "PUBLISHED", "GMV", 1, 20);
    }

    @Test
    void listShouldRejectCrossTenantAccessForTenantAdmin() {
        bindTenantAdmin("tenant-a", "alice");

        assertThrows(AccessDeniedException.class,
                () -> controller.list("tenant-b", null, null, 1, 20));
    }

    @Test
    @SuppressWarnings("unchecked")
    void createShouldAuditSummaryWithoutRawContent() {
        bindTenantAdmin("tenant-a", "alice");
        mockAuditExecute();
        KnowledgeDocumentCreateRequest request = new KnowledgeDocumentCreateRequest();
        request.setTitle("退款口径");
        request.setContent("详细业务口径正文内容");
        request.setSource("业务手册");
        request.setVersion("1.0");
        when(knowledgeDocumentService.create("tenant-a", request, "alice"))
                .thenReturn(sampleView(11L, "tenant-a", "退款口径", "DRAFT"));

        ApiResponse<KnowledgeDocumentView> response = controller.create(request, new MockHttpServletRequest());

        assertEquals(200, response.getCode());
        assertEquals(11L, response.getData().getId());
        ArgumentCaptor<Object> detailCaptor = ArgumentCaptor.forClass(Object.class);
        verify(auditOperationExecutor).execute(
                eq("KNOWLEDGE_DOCUMENT_CREATE"),
                eq("KNOWLEDGE_DOCUMENT"),
                detailCaptor.capture(),
                any(),
                any(Supplier.class),
                any(Function.class));
        assertTrue(detailCaptor.getValue() instanceof Map<?, ?>);
        Map<?, ?> summary = (Map<?, ?>) detailCaptor.getValue();
        assertFalse(summary.containsKey("content"), "审计摘要不应记录大段文档正文");
        assertEquals("tenant-a", summary.get("tenantId"));
    }

    @Test
    void updatePublishArchiveDeleteShouldDelegateWithinTenantScope() {
        bindTenantAdmin("tenant-a", "alice");
        mockAuditExecute();

        KnowledgeDocumentUpdateRequest updateRequest = new KnowledgeDocumentUpdateRequest();
        updateRequest.setTitle("新标题");
        updateRequest.setContent("新正文");
        updateRequest.setVersion("1.1");
        when(knowledgeDocumentService.update(5L, "tenant-a", false, updateRequest, "alice"))
                .thenReturn(sampleView(5L, "tenant-a", "新标题", "DRAFT"));
        when(knowledgeDocumentService.publish(5L, "tenant-a", false, "alice"))
                .thenReturn(sampleView(5L, "tenant-a", "新标题", "PUBLISHED"));
        when(knowledgeDocumentService.archive(5L, "tenant-a", false, "alice"))
                .thenReturn(sampleView(5L, "tenant-a", "新标题", "ARCHIVED"));
        KnowledgeDocument deleted = new KnowledgeDocument();
        deleted.setId(5L);
        deleted.setTenantId("tenant-a");
        deleted.setTitle("新标题");
        deleted.setVersion("1.1");
        deleted.setStatus("ARCHIVED");
        when(knowledgeDocumentService.delete(5L, "tenant-a", false)).thenReturn(deleted);

        assertEquals("DRAFT", controller.update(5L, null, updateRequest, new MockHttpServletRequest()).getData().getStatus());
        assertEquals("PUBLISHED", controller.publish(5L, null, new MockHttpServletRequest()).getData().getStatus());
        assertEquals("ARCHIVED", controller.archive(5L, null, new MockHttpServletRequest()).getData().getStatus());
        assertEquals(200, controller.delete(5L, null, new MockHttpServletRequest()).getCode());

        assertThrows(AccessDeniedException.class,
                () -> controller.publish(5L, "tenant-b", new MockHttpServletRequest()));
    }

    @Test
    void rbacSeedShouldContainKnowledgePermissionsAndMenu() throws Exception {
        ObjectMapper objectMapper = new ObjectMapper();
        try (InputStream inputStream = getClass().getClassLoader().getResourceAsStream("rbac-seed.json")) {
            assertNotNull(inputStream, "rbac-seed.json 必须存在");
            JsonNode root = objectMapper.readTree(inputStream);
            Set<String> perms = root.path("permissions").findValues("permCode")
                    .stream().map(JsonNode::asText).collect(Collectors.toSet());
            assertTrue(perms.contains("MENU:ADMIN:KNOWLEDGE"));
            assertTrue(perms.contains("ADMIN:KNOWLEDGE:READ"));
            assertTrue(perms.contains("ADMIN:KNOWLEDGE:WRITE"));

            boolean menuFound = false;
            for (JsonNode menu : root.path("menus")) {
                if ("MENU_ADMIN_KNOWLEDGE".equals(menu.path("menuCode").asText())) {
                    assertEquals("/knowledge", menu.path("path").asText());
                    assertEquals("knowledge", menu.path("icon").asText());
                    assertEquals("MENU:ADMIN:KNOWLEDGE", menu.path("permCode").asText());
                    menuFound = true;
                }
            }
            assertTrue(menuFound, "rbac-seed.json 必须包含 /knowledge 菜单配置");
        }
    }

    private void bindTenantAdmin(String tenantId, String username) {
        RbacUserSession session = new RbacUserSession();
        session.setTenantId(tenantId);
        session.setUserId(100L);
        session.setUsername(username);
        session.setRoles(List.of("TENANT_ADMIN"));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(session, null, List.of()));
    }

    @SuppressWarnings("unchecked")
    private void mockAuditExecute() {
        when(auditOperationExecutor.execute(
                anyString(), anyString(), any(), any(), any(Supplier.class), any(Function.class)))
                .thenAnswer(invocation -> {
                    Supplier<Object> supplier = invocation.getArgument(4);
                    Function<Object, Object> mapper = invocation.getArgument(5);
                    Object result = supplier.get();
                    if (mapper != null) {
                        mapper.apply(result);
                    }
                    return ApiResponse.success(result);
                });
    }

    private KnowledgeDocumentView sampleView(Long id, String tenantId, String title, String status) {
        LocalDateTime now = LocalDateTime.of(2026, 10, 28, 12, 0, 0);
        return new KnowledgeDocumentView(id, tenantId, title, "正文", "MANUAL", "1.0", status, "alice", now, now);
    }
}
