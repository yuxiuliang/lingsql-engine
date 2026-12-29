package com.lingsql.web;

import com.lingsql.agent.ModelConfigService;
import com.lingsql.audit.service.AuditOperationExecutor;
import com.lingsql.common.exception.BizException;
import com.lingsql.common.exception.ErrorCode;
import com.lingsql.common.result.ApiResponse;
import com.lingsql.datasource.TenantDataSourceConfigService;
import com.lingsql.rbac.security.RbacUserSession;
import com.lingsql.schema.SemanticConfigService;
import com.lingsql.schema.entity.JoinRule;
import com.lingsql.schema.entity.SemanticLexiconItem;
import com.lingsql.schema.repository.JoinRuleRepository;
import com.lingsql.schema.repository.SemanticLexiconRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 配置管理控制器语义字典/Join 规则审计、缓存失效与入参校验测试。
 *
 * @author 余炘洋
 * @date 2026-12-29
 */
class AdminConfigControllerTest {

    private final TenantDataSourceConfigService dataSourceConfigService = Mockito.mock(TenantDataSourceConfigService.class);
    private final ModelConfigService modelConfigService = Mockito.mock(ModelConfigService.class);
    private final SemanticLexiconRepository semanticLexiconRepository = Mockito.mock(SemanticLexiconRepository.class);
    private final JoinRuleRepository joinRuleRepository = Mockito.mock(JoinRuleRepository.class);
    private final AuditOperationExecutor auditOperationExecutor = Mockito.mock(AuditOperationExecutor.class);
    private final SemanticConfigService semanticConfigService = Mockito.mock(SemanticConfigService.class);

    private final AdminConfigController controller = new AdminConfigController(
            dataSourceConfigService,
            modelConfigService,
            semanticLexiconRepository,
            joinRuleRepository,
            auditOperationExecutor,
            semanticConfigService
    );

    @BeforeEach
    void setUp() {
        RbacUserSession session = new RbacUserSession();
        session.setUserId(1L);
        session.setTenantId("SYS");
        session.setRoles(List.of("SYS_ADMIN"));
        session.setPlatformAdmin(true);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(session, "token", List.of())
        );
        when(auditOperationExecutor.execute(anyString(), anyString(), any(), any(), any()))
                .thenAnswer(inv -> ApiResponse.success(((Supplier<?>) inv.getArgument(4)).get()));
        when(auditOperationExecutor.executeVoid(anyString(), anyString(), any(), any(), any(), anyString()))
                .thenAnswer(inv -> {
                    ((Runnable) inv.getArgument(4)).run();
                    return ApiResponse.success(inv.getArgument(5));
                });
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void deleteTenantAndModelShouldPassStructuredIdToAudit() {
        controller.deleteTenant(11L, null);
        verify(auditOperationExecutor).executeVoid(
                eq("TENANT_DELETE"), eq("TENANT"), eq(Map.of("id", 11L)), any(), any(), anyString());

        controller.deleteModel(22L, null);
        verify(auditOperationExecutor).executeVoid(
                eq("MODEL_DELETE"), eq("MODEL"), eq(Map.of("id", 22L)), any(), any(), anyString());
    }

    @Test
    void semanticWriteOperationsShouldAuditAndEvictCache() {
        SemanticLexiconItem request = new SemanticLexiconItem();
        request.setTenantId("TENANT_A");
        request.setTerm("GMV");
        request.setMapping("SUM(amount)");
        when(semanticLexiconRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        ApiResponse<SemanticLexiconItem> created = controller.createSemantic(request);

        assertEquals(200, created.getCode());
        verify(auditOperationExecutor).execute(eq("SEMANTIC_CREATE"), eq("SEMANTIC_LEXICON"), any(), any(), any());
        verify(semanticConfigService).clearCache("TENANT_A");

        SemanticLexiconItem existing = new SemanticLexiconItem();
        existing.setId(5L);
        existing.setTenantId("TENANT_A");
        when(semanticLexiconRepository.findById(5L)).thenReturn(Optional.of(existing));

        SemanticLexiconItem update = new SemanticLexiconItem();
        update.setTenantId("TENANT_B");
        update.setTerm("GMV");
        update.setMapping("SUM(amount)");
        controller.updateSemantic(5L, update);

        verify(semanticConfigService, Mockito.times(2)).clearCache("TENANT_A");
        verify(semanticConfigService).clearCache("TENANT_B");

        controller.deleteSemantic(5L);
        verify(auditOperationExecutor).executeVoid(
                eq("SEMANTIC_DELETE"), eq("SEMANTIC_LEXICON"), eq(Map.of("id", 5L)), any(), any(), anyString());
    }

    @Test
    void joinRuleWriteShouldValidateInputsAuditAndEvictCache() {
        JoinRule invalidRule = new JoinRule();
        invalidRule.setLeftTable("orders; drop table users");
        invalidRule.setRightTable("customers");
        invalidRule.setOnExpr("orders.cid = customers.id");

        BizException badTable = assertThrows(BizException.class, () -> controller.createJoinRule(invalidRule));
        assertEquals(ErrorCode.INVALID_PARAM, badTable.getErrorCode());

        JoinRule badExprRule = new JoinRule();
        badExprRule.setLeftTable("orders");
        badExprRule.setRightTable("customers");
        badExprRule.setOnExpr("orders.cid ==");
        BizException badExpr = assertThrows(BizException.class, () -> controller.createJoinRule(badExprRule));
        assertEquals(ErrorCode.INVALID_PARAM, badExpr.getErrorCode());

        JoinRule validRule = new JoinRule();
        validRule.setTenantId("TENANT_A");
        validRule.setLeftTable("orders");
        validRule.setRightTable("customers");
        validRule.setOnExpr("orders.customer_id = customers.id");
        when(joinRuleRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        ApiResponse<JoinRule> response = controller.createJoinRule(validRule);
        assertEquals(200, response.getCode());
        verify(auditOperationExecutor).execute(eq("JOIN_RULE_CREATE"), eq("JOIN_RULE"), any(), any(), any());
        verify(semanticConfigService).clearCache("TENANT_A");
    }
}
