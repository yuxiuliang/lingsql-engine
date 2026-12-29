package com.lingsql.rbac.authorization;

import com.lingsql.config.LingSqlProperties;
import com.lingsql.rbac.entity.RbacUser;
import com.lingsql.rbac.repository.RbacUserRepository;
import com.lingsql.rbac.repository.RbacUserRoleRepository;
import com.lingsql.tenant.entity.TenantInfo;
import com.lingsql.tenant.repository.TenantRepository;
import com.lingsql.tenant.service.TenantLifecycleService;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.when;

/**
 * 授权会话生命周期与租户宽限期一致性测试。
 */
class AuthorizationSessionLifecycleImplTest {

    @Test
    void captureAndValidateShouldAllowTenantWithinGracePeriod() {
        TestFixture fixture = new TestFixture(Duration.ofDays(7));
        TenantInfo tenant = activeTenant("TENANT_A", LocalDateTime.now().minusDays(2));
        fixture.stubUserAndTenant(10L, tenant);

        AuthorizationStamp stamp = fixture.lifecycle.capture(10L, "TENANT_A");
        AuthorizationDecision decision = fixture.lifecycle.validate(10L, "TENANT_A", stamp);

        assertTrue(stamp.isValid());
        assertTrue(decision.permitted(), "处于 7 天宽限期内的租户应允许登录与会话校验");
    }

    @Test
    void captureAndValidateShouldDenyTenantBeyondGracePeriod() {
        TestFixture fixture = new TestFixture(Duration.ofDays(7));
        TenantInfo tenant = activeTenant("TENANT_A", LocalDateTime.now().minusDays(10));
        fixture.stubUserAndTenant(10L, tenant);

        assertThrows(AuthorizationStateUnavailableException.class,
                () -> fixture.lifecycle.capture(10L, "TENANT_A"));

        AuthorizationDecision decision = fixture.lifecycle.validate(
                10L, "TENANT_A", new AuthorizationStamp("a".repeat(64)));
        assertFalse(decision.permitted(), "超过宽限期的租户必须拒绝会话");
    }

    private TenantInfo activeTenant(String tenantId, LocalDateTime expireTime) {
        TenantInfo tenant = new TenantInfo();
        tenant.setTenantId(tenantId);
        tenant.setStatus(1);
        tenant.setIsDeleted(0);
        tenant.setExpireTime(expireTime);
        return tenant;
    }

    private static final class TestFixture {
        private final AuthorizationVersionStore versionStore = Mockito.mock(AuthorizationVersionStore.class);
        private final RbacUserRepository userRepository = Mockito.mock(RbacUserRepository.class);
        private final RbacUserRoleRepository userRoleRepository = Mockito.mock(RbacUserRoleRepository.class);
        private final TenantRepository tenantRepository = Mockito.mock(TenantRepository.class);
        private final IAuthorizationSessionAccelerator accelerator = Mockito.mock(IAuthorizationSessionAccelerator.class);
        private final AuthorizationSessionLifecycleImpl lifecycle;

        private TestFixture(Duration gracePeriod) {
            LingSqlProperties properties = new LingSqlProperties();
            properties.getTenantLifecycle().setEnabled(true);
            properties.getTenantLifecycle().setGracePeriod(gracePeriod);
            TenantLifecycleService lifecycleService = new TenantLifecycleService(properties);
            this.lifecycle = new AuthorizationSessionLifecycleImpl(
                    versionStore, userRepository, userRoleRepository, tenantRepository, lifecycleService, accelerator);
        }

        private void stubUserAndTenant(Long userId, TenantInfo tenant) {
            RbacUser user = new RbacUser();
            user.setId(userId);
            user.setTenantId(tenant.getTenantId());
            user.setStatus(1);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(tenantRepository.findByTenantIdAndIsDeleted(tenant.getTenantId(), 0))
                    .thenReturn(Optional.of(tenant));
            when(userRoleRepository.findRoleIdsByUserId(userId)).thenReturn(List.of());
            when(versionStore.requireVersions(anyList())).thenAnswer(invocation -> {
                List<AuthorizationVersionStore.VersionKey> keys = invocation.getArgument(0);
                Map<AuthorizationVersionStore.VersionKey, Long> versions = new java.util.HashMap<>();
                for (AuthorizationVersionStore.VersionKey key : keys) {
                    versions.put(key, 1L);
                }
                return versions;
            });
        }
    }
}
