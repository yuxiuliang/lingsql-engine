package com.lingsql.rbac.service;

import com.lingsql.common.exception.BizException;
import com.lingsql.common.exception.ErrorCode;
import com.lingsql.rbac.authorization.IAuthorizationSessionLifecycle;
import com.lingsql.rbac.entity.RbacUser;
import com.lingsql.rbac.entity.RbacUserExperiencePolicy;
import com.lingsql.rbac.model.DataScopeRule;
import com.lingsql.rbac.model.ExperiencePolicyRequest;
import com.lingsql.rbac.model.ExperiencePolicyView;
import com.lingsql.rbac.model.RbacDataScopeType;
import com.lingsql.rbac.repository.RbacUserExperiencePolicyRepository;
import com.lingsql.rbac.repository.RbacUserRepository;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 体验账号策略租户隔离与数据权限边界测试。
 */
class ExperiencePolicyServiceTest {

    @Test
    void getPolicyShouldRejectCrossTenantAccessForTenantAdmin() {
        TestContext ctx = new TestContext();
        when(ctx.userRepository.findById(200L)).thenReturn(Optional.of(user(200L, "TENANT_B")));

        BizException ex = assertThrows(BizException.class,
                () -> ctx.service.getPolicy(200L, "TENANT_A", false));
        assertEquals(ErrorCode.FORBIDDEN, ex.getErrorCode());
    }

    @Test
    void savePolicyShouldRejectCrossTenantWriteForTenantAdmin() {
        TestContext ctx = new TestContext();
        when(ctx.userRepository.findById(200L)).thenReturn(Optional.of(user(200L, "TENANT_B")));

        ExperiencePolicyRequest request = new ExperiencePolicyRequest();
        request.setEnabled(true);

        BizException ex = assertThrows(BizException.class,
                () -> ctx.service.savePolicy(200L, request, "TENANT_A", false));
        assertEquals(ErrorCode.FORBIDDEN, ex.getErrorCode());
    }

    @Test
    void savePolicyShouldRejectAllOrCustomDataScopeForTenantAdmin() {
        TestContext ctx = new TestContext();
        when(ctx.userRepository.findById(100L)).thenReturn(Optional.of(user(100L, "TENANT_A")));

        ExperiencePolicyRequest allReq = new ExperiencePolicyRequest();
        DataScopeRule allRule = new DataScopeRule();
        allRule.setScopeType(RbacDataScopeType.ALL);
        allReq.setDataScopeOverride(allRule);
        assertEquals(ErrorCode.FORBIDDEN,
                assertThrows(BizException.class, () -> ctx.service.savePolicy(100L, allReq, "TENANT_A", false))
                        .getErrorCode());

        ExperiencePolicyRequest customReq = new ExperiencePolicyRequest();
        DataScopeRule customRule = new DataScopeRule();
        customRule.setScopeType(RbacDataScopeType.CUSTOM);
        customRule.setScopeRule("1=1");
        customReq.setDataScopeOverride(customRule);
        assertEquals(ErrorCode.FORBIDDEN,
                assertThrows(BizException.class, () -> ctx.service.savePolicy(100L, customReq, "TENANT_A", false))
                        .getErrorCode());
    }

    @Test
    void savePolicyShouldAllowSameTenantOrgOverride() {
        TestContext ctx = new TestContext();
        when(ctx.userRepository.findById(100L)).thenReturn(Optional.of(user(100L, "TENANT_A")));
        when(ctx.repository.findByUserId(100L)).thenReturn(Optional.empty());
        when(ctx.repository.save(any(RbacUserExperiencePolicy.class))).thenAnswer(inv -> inv.getArgument(0));

        ExperiencePolicyRequest request = new ExperiencePolicyRequest();
        request.setEnabled(true);
        request.setMenuWhitelist(List.of("MENU:CHAT"));
        DataScopeRule orgRule = new DataScopeRule();
        orgRule.setScopeType(RbacDataScopeType.ORG);
        orgRule.setScopeColumn("org_code");
        request.setDataScopeOverride(orgRule);

        ExperiencePolicyView view = ctx.service.savePolicy(100L, request, "TENANT_A", false);
        assertEquals(100L, view.getUserId());
        verify(ctx.repository).save(any(RbacUserExperiencePolicy.class));
    }

    private RbacUser user(Long id, String tenantId) {
        RbacUser user = new RbacUser();
        user.setId(id);
        user.setTenantId(tenantId);
        return user;
    }

    private static final class TestContext {
        private final RbacUserExperiencePolicyRepository repository = Mockito.mock(RbacUserExperiencePolicyRepository.class);
        private final RbacUserRepository userRepository = Mockito.mock(RbacUserRepository.class);
        private final IAuthorizationSessionLifecycle lifecycle = Mockito.mock(IAuthorizationSessionLifecycle.class);
        private final ExperiencePolicyService service = new ExperiencePolicyService(
                repository, userRepository, new ObjectMapper(), lifecycle);

        private TestContext() {
            when(lifecycle.publish(any(), any())).thenAnswer(inv -> ((Supplier<?>) inv.getArgument(1)).get());
        }
    }
}
