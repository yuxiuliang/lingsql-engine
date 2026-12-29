package com.lingsql.tenant.readiness;

import com.lingsql.agent.repository.TenantModelRouteRepository;
import com.lingsql.billing.entity.BillingPlan;
import com.lingsql.billing.repository.BillingPlanRepository;
import com.lingsql.config.LingSqlProperties;
import com.lingsql.datasource.model.TenantDbConfig;
import com.lingsql.datasource.repository.TenantDbConfigRepository;
import com.lingsql.rbac.repository.RbacPermissionRepository;
import com.lingsql.rbac.repository.RbacUserRepository;
import com.lingsql.schema.SchemaWhitelistReceiptFactory;
import com.lingsql.tenant.entity.TenantInfo;
import com.lingsql.tenant.readiness.model.TenantFirstQuestionReadinessView;
import com.lingsql.tenant.repository.TenantRepository;
import com.lingsql.tenant.service.TenantLifecycleService;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * 租户首问就绪检查：验证 Schema 白名单摘要与当前配置一致性。
 */
class TenantFirstQuestionReadinessTest {

    @Test
    void evaluateShouldFailWhenWhitelistChangedAfterLastSchemaSync() {
        SchemaWhitelistReceiptFactory receiptFactory = new SchemaWhitelistReceiptFactory();
        TenantDbConfig dbConfig = syncedConfig("orders,customers", receiptFactory.computeWhitelistDigest("orders"));
        TenantFirstQuestionReadiness readiness = buildReadiness(dbConfig, receiptFactory);

        TenantFirstQuestionReadinessView view = readiness.evaluate("TENANT_A");

        assertFalse(view.ready(), "白名单变更导致摘要不匹配时必须阻断首问就绪");
        assertTrue(view.failureReasons().stream().anyMatch(reason -> reason.contains("白名单")));
    }

    @Test
    void evaluateShouldPassWhenWhitelistDigestMatchesCurrentConfig() {
        SchemaWhitelistReceiptFactory receiptFactory = new SchemaWhitelistReceiptFactory();
        TenantDbConfig dbConfig = syncedConfig("orders, customers", receiptFactory.computeWhitelistDigest("customers,orders"));
        TenantFirstQuestionReadiness readiness = buildReadiness(dbConfig, receiptFactory);

        TenantFirstQuestionReadinessView view = readiness.evaluate("TENANT_A");

        assertTrue(view.ready(), "白名单规范化摘要匹配时应通过全部五项检查: " + view.failureReasons());
    }

    private TenantDbConfig syncedConfig(String whiteListTables, String storedDigest) {
        TenantDbConfig config = new TenantDbConfig();
        config.setTenantId("TENANT_A");
        config.setStatus(1);
        config.setWhiteListTables(whiteListTables);
        config.setSchemaSyncStatus(1);
        config.setLastSyncTime(LocalDateTime.now());
        config.setSchemaTableCount(2);
        config.setSchemaWhitelistTableCount(2);
        config.setSchemaWhitelistDigest(storedDigest);
        return config;
    }

    private TenantFirstQuestionReadiness buildReadiness(TenantDbConfig dbConfig, SchemaWhitelistReceiptFactory receiptFactory) {
        LingSqlProperties properties = new LingSqlProperties();
        TenantRepository tenantRepo = Mockito.mock(TenantRepository.class);
        TenantInfo tenant = new TenantInfo();
        tenant.setTenantId("TENANT_A");
        tenant.setTenantName("测试租户");
        tenant.setStatus(1);
        tenant.setIsDeleted(0);
        tenant.setQuotaBalance(1000L);
        tenant.setPlanName("PRO");
        when(tenantRepo.findByTenantIdAndIsDeleted("TENANT_A", 0)).thenReturn(Optional.of(tenant));

        RbacUserRepository userRepo = Mockito.mock(RbacUserRepository.class);
        when(userRepo.countLoginReadyUsersByTenantAndRole(anyString(), anyString(), anyInt(), any())).thenReturn(1L);

        RbacPermissionRepository permRepo = Mockito.mock(RbacPermissionRepository.class);
        when(permRepo.findEffectiveTenantRolePermissionCodes(anyString(), anyString(), anyInt(), anyList()))
                .thenReturn(List.of("MENU:CHAT", "CONFIG:CHAT:READ", "API:CHAT:ASK"));

        BillingPlanRepository planRepo = Mockito.mock(BillingPlanRepository.class);
        BillingPlan plan = new BillingPlan();
        plan.setPlanName("PRO");
        plan.setStatus(1);
        when(planRepo.findByPlanNameAndIsDeleted("PRO", 0)).thenReturn(Optional.of(plan));

        TenantDbConfigRepository dsRepo = Mockito.mock(TenantDbConfigRepository.class);
        when(dsRepo.findByTenantId("TENANT_A")).thenReturn(Optional.of(dbConfig));

        TenantModelRouteRepository routeRepo = Mockito.mock(TenantModelRouteRepository.class);
        when(routeRepo.countUsableRoutes(anyString(), anyInt(), anyString(), any())).thenReturn(1L);

        return new TenantFirstQuestionReadiness(
                tenantRepo,
                new TenantLifecycleService(properties),
                userRepo,
                permRepo,
                planRepo,
                dsRepo,
                routeRepo,
                receiptFactory,
                properties
        );
    }
}
