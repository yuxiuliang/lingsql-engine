package com.lingsql.web;

import com.lingsql.agent.ModelHealthService;
import com.lingsql.agent.ModelProbeService;
import com.lingsql.agent.repository.AiModelConfigRepository;
import com.lingsql.audit.service.AuditOperationExecutor;
import com.lingsql.common.result.ApiResponse;
import com.lingsql.metadata.model.IsolationUpdateRequest;
import com.lingsql.metadata.service.MetadataExtService;
import com.lingsql.rbac.model.ExperiencePolicyRequest;
import com.lingsql.rbac.model.ExperiencePolicyView;
import com.lingsql.rbac.security.RbacUserSession;
import com.lingsql.rbac.service.ExperiencePolicyService;
import com.lingsql.schema.MetadataCacheService;
import com.lingsql.schema.SchemaSynchronizationService;
import com.lingsql.schema.SemanticConfigService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * AdminController / MetadataController / ExperiencePolicyController 权限守卫与审计测试。
 */
class AdminControllerSecurityTest {

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void adminModelOpsShouldRejectTenantAdminAndForgedRoleName() {
        ModelHealthService healthService = Mockito.mock(ModelHealthService.class);
        AiModelConfigRepository modelRepo = Mockito.mock(AiModelConfigRepository.class);
        ModelProbeService probeService = Mockito.mock(ModelProbeService.class);
        AuditOperationExecutor auditExecutor = Mockito.mock(AuditOperationExecutor.class);
        AdminController controller = new AdminController(
                Mockito.mock(SchemaSynchronizationService.class),
                Mockito.mock(MetadataCacheService.class),
                Mockito.mock(SemanticConfigService.class),
                healthService,
                modelRepo,
                probeService,
                auditExecutor
        );

        // 伪造 SUPER_ADMIN 角色名但 platformAdmin=false 的租户会话必须被拒
        bindSession("TENANT_A", List.of("SUPER_ADMIN"), false);

        assertThrows(AccessDeniedException.class, () -> controller.probeModel(1L, new MockHttpServletRequest()));
        assertThrows(AccessDeniedException.class, () -> controller.enableModel(1L));
        assertThrows(AccessDeniedException.class, () -> controller.disableModel(1L));
        assertThrows(AccessDeniedException.class, controller::listModelHealth);
        verifyNoInteractions(healthService, modelRepo, probeService, auditExecutor);
    }

    @Test
    void adminModelOpsShouldAllowPlatformAdmin() {
        ModelHealthService healthService = Mockito.mock(ModelHealthService.class);
        AiModelConfigRepository modelRepo = Mockito.mock(AiModelConfigRepository.class);
        when(modelRepo.findAll()).thenReturn(List.of());
        AdminController controller = new AdminController(
                Mockito.mock(SchemaSynchronizationService.class),
                Mockito.mock(MetadataCacheService.class),
                Mockito.mock(SemanticConfigService.class),
                healthService,
                modelRepo,
                Mockito.mock(ModelProbeService.class),
                Mockito.mock(AuditOperationExecutor.class)
        );

        bindSession("SYS", List.of("SUPER_ADMIN"), true);

        assertEquals(200, controller.enableModel(1L).getCode());
        assertEquals(200, controller.disableModel(1L).getCode());
        assertEquals(200, controller.listModelHealth().getCode());
        verify(healthService).enableModel(1L);
        verify(healthService).disableModel(1L);
    }

    @Test
    void metadataUpdateIsolationShouldRejectNonPlatformAdmin() {
        MetadataExtService extService = Mockito.mock(MetadataExtService.class);
        AuditOperationExecutor auditExecutor = Mockito.mock(AuditOperationExecutor.class);
        MetadataController controller = new MetadataController(
                Mockito.mock(MetadataCacheService.class), extService, auditExecutor);

        bindSession("TENANT_A", List.of("TENANT_ADMIN"), false);
        IsolationUpdateRequest request = new IsolationUpdateRequest();
        request.setTenantId("TENANT_A");
        request.setTableName("orders");
        request.setColumnName("tenant_id");
        request.setIsolated(true);

        assertThrows(AccessDeniedException.class, () -> controller.updateIsolation(request, new MockHttpServletRequest()));
        verifyNoInteractions(extService, auditExecutor);
    }

    @Test
    void experiencePolicySaveShouldDelegateThroughAuditExecutorWithSessionScope() {
        ExperiencePolicyService policyService = Mockito.mock(ExperiencePolicyService.class);
        AuditOperationExecutor auditExecutor = Mockito.mock(AuditOperationExecutor.class);
        ExperiencePolicyView expected = new ExperiencePolicyView();
        expected.setUserId(9L);
        when(policyService.savePolicy(eq(9L), any(), eq("TENANT_A"), eq(false))).thenReturn(expected);
        when(auditExecutor.execute(eq("EXPERIENCE_POLICY_SAVE"), eq("EXPERIENCE_POLICY"), any(), any(), any()))
                .thenAnswer(inv -> ApiResponse.success(((Supplier<?>) inv.getArgument(4)).get()));

        ExperiencePolicyController controller = new ExperiencePolicyController(policyService, auditExecutor);
        bindSession("TENANT_A", List.of("TENANT_ADMIN"), false);

        ApiResponse<ExperiencePolicyView> response = controller.savePolicy(
                9L, new ExperiencePolicyRequest(), new MockHttpServletRequest());

        assertEquals(200, response.getCode());
        assertEquals(9L, response.getData().getUserId());
        verify(auditExecutor).execute(eq("EXPERIENCE_POLICY_SAVE"), eq("EXPERIENCE_POLICY"), any(), any(), any());
    }

    private void bindSession(String tenantId, List<String> roles, boolean platformAdmin) {
        RbacUserSession session = new RbacUserSession();
        session.setUserId(1L);
        session.setTenantId(tenantId);
        session.setRoles(roles);
        session.setPlatformAdmin(platformAdmin);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(session, "token", List.of())
        );
    }
}
