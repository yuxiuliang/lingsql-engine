package com.lingsql.rbac.service;

import com.lingsql.common.pagination.PageParamResolver;
import com.lingsql.common.exception.BizException;
import com.lingsql.common.exception.ErrorCode;
import com.lingsql.rbac.authorization.IAuthorizationSessionLifecycle;
import com.lingsql.rbac.entity.RbacUser;
import com.lingsql.rbac.entity.RbacRole;
import com.lingsql.rbac.entity.RbacUserDataScope;
import com.lingsql.rbac.model.DataScopeRule;
import com.lingsql.rbac.model.RbacDataScopeType;
import com.lingsql.rbac.model.UserCreateRequest;
import com.lingsql.rbac.model.UserUpdateRequest;
import com.lingsql.rbac.model.UserView;
import com.lingsql.rbac.repository.RbacRoleDataScopeRepository;
import com.lingsql.rbac.repository.RbacRoleRepository;
import com.lingsql.rbac.repository.RbacUserDataScopeRepository;
import com.lingsql.rbac.repository.RbacUserRepository;
import com.lingsql.rbac.repository.RbacUserRoleRepository;
import com.lingsql.organization.repository.OrgUnitRepository;
import com.lingsql.organization.service.OrgGovernanceCatalogService;
import com.lingsql.organization.repository.UserOrgMembershipRepository;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class UserAdminServiceTest {

    @Test
    void createUserShouldPersistTenantLevelOverride() {
        TestContext ctx = new TestContext();

        UserCreateRequest request = new UserCreateRequest();
        request.setUsername("alice");
        request.setPassword("abc12345");
        request.setNickname("爱丽丝");
        DataScopeRule dataScope = new DataScopeRule();
        dataScope.setScopeType(RbacDataScopeType.TENANT);
        request.setDataScope(dataScope);

        when(ctx.userRepository.findByTenantIdAndUsername("TENANT_A", "alice")).thenReturn(Optional.empty());
        when(ctx.passwordEncoder.encode("abc12345")).thenReturn("encoded_pwd");
        when(ctx.userRepository.save(any(RbacUser.class))).thenAnswer(invocation -> {
            RbacUser user = invocation.getArgument(0);
            user.setId(101L);
            return user;
        });
        when(ctx.userRoleRepository.findRoleIdsByUserId(101L)).thenReturn(List.of());
        when(ctx.userOrgMembershipRepository.findByUserIdOrderByIsPrimaryDescIdAsc(101L)).thenReturn(List.of());
        when(ctx.userDataScopeRepository.findByUserId(101L))
                .thenReturn(Optional.of(buildScope(101L, RbacDataScopeType.TENANT, "", "")));

        UserView view = ctx.userAdminService.createUser(request, "TENANT_A", false);

        assertEquals(RbacDataScopeType.TENANT, view.getDataScope().getScopeType());
        assertEquals(RbacDataScopeType.TENANT, view.getEffectiveDataScope().getScopeType());
        assertEquals("USER_OVERRIDE", view.getEffectiveDataScopeSource());
        verify(ctx.userDataScopeRepository).deleteByUserId(101L);
        verify(ctx.userDataScopeRepository).save(any(RbacUserDataScope.class));
        verify(ctx.tokenService, never()).revokeUserTokens(any());
    }

    @Test
    void createUserShouldRejectOrgScopeWithoutOrgMembership() {
        TestContext ctx = new TestContext();

        UserCreateRequest request = new UserCreateRequest();
        request.setUsername("carol");
        request.setPassword("abc12345");
        DataScopeRule dataScope = new DataScopeRule();
        dataScope.setScopeType(RbacDataScopeType.ORG_SUBTREE);
        dataScope.setScopeColumn("org_code");
        request.setDataScope(dataScope);

        when(ctx.userRepository.findByTenantIdAndUsername("TENANT_A", "carol")).thenReturn(Optional.empty());
        when(ctx.passwordEncoder.encode("abc12345")).thenReturn("encoded_pwd");
        when(ctx.userRepository.save(any(RbacUser.class))).thenAnswer(invocation -> {
            RbacUser user = invocation.getArgument(0);
            user.setId(103L);
            return user;
        });
        when(ctx.userOrgMembershipRepository.findByUserIdOrderByIsPrimaryDescIdAsc(103L)).thenReturn(List.of());

        assertThrows(BizException.class, () -> ctx.userAdminService.createUser(request, "TENANT_A", false));
    }

    @Test
    void updateUserShouldClearOverrideWhenResetToInheritedScope() {
        TestContext ctx = new TestContext();

        RbacUser user = new RbacUser();
        user.setId(102L);
        user.setTenantId("TENANT_A");
        user.setUsername("bob");
        user.setNickname("鲍勃");
        user.setStatus(1);
        user.setIsExperience(0);

        UserUpdateRequest request = new UserUpdateRequest();
        DataScopeRule dataScope = new DataScopeRule();
        dataScope.setScopeType("INHERIT");
        request.setDataScope(dataScope);

        when(ctx.userRepository.findById(102L)).thenReturn(Optional.of(user));
        when(ctx.userRepository.save(any(RbacUser.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(ctx.userRoleRepository.findRoleIdsByUserId(102L)).thenReturn(List.of());
        when(ctx.userOrgMembershipRepository.findByUserIdOrderByIsPrimaryDescIdAsc(102L)).thenReturn(List.of());
        when(ctx.userDataScopeRepository.findByUserId(102L)).thenReturn(Optional.empty());

        UserView view = ctx.userAdminService.updateUser(102L, request, "TENANT_A", false);

        assertEquals("INHERIT", view.getDataScope().getScopeType());
        assertEquals(RbacDataScopeType.TENANT, view.getEffectiveDataScope().getScopeType());
        assertEquals("DEFAULT_TENANT", view.getEffectiveDataScopeSource());
        verify(ctx.userDataScopeRepository).deleteByUserId(102L);
    }

    @Test
    void createUserShouldPersistRelationScopeWhenOrgMembershipExists() {
        TestContext ctx = new TestContext();

        UserCreateRequest request = new UserCreateRequest();
        request.setUsername("david");
        request.setPassword("abc12345");
        request.setOrgUnitIds(List.of(11L));
        DataScopeRule dataScope = new DataScopeRule();
        dataScope.setScopeType(RbacDataScopeType.RELATION);
        dataScope.setScopeColumn("org_code");
        dataScope.setRelationTypes(List.of("service"));
        request.setDataScope(dataScope);

        when(ctx.userRepository.findByTenantIdAndUsername("TENANT_A", "david")).thenReturn(Optional.empty());
        when(ctx.passwordEncoder.encode("abc12345")).thenReturn("encoded_pwd");
        when(ctx.orgUnitRepository.findByIdIn(List.of(11L))).thenReturn(List.of(buildOrgUnit(11L, "TENANT_A")));
        when(ctx.userRepository.save(any(RbacUser.class))).thenAnswer(invocation -> {
            RbacUser user = invocation.getArgument(0);
            user.setId(104L);
            return user;
        });
        when(ctx.userRoleRepository.findRoleIdsByUserId(104L)).thenReturn(List.of());
        when(ctx.userOrgMembershipRepository.findByUserIdOrderByIsPrimaryDescIdAsc(104L))
                .thenReturn(List.of(buildMembership(104L, 11L, "TENANT_A")));
        when(ctx.userDataScopeRepository.findByUserId(104L))
                .thenReturn(Optional.of(buildScope(104L, RbacDataScopeType.RELATION, "org_code", "SERVICE")));
        when(ctx.orgUnitRepository.findByIdIn(List.of(11L))).thenReturn(List.of(buildOrgUnit(11L, "TENANT_A")));

        UserView view = ctx.userAdminService.createUser(request, "TENANT_A", false);

        assertEquals(RbacDataScopeType.RELATION, view.getDataScope().getScopeType());
        assertEquals(List.of("SERVICE"), view.getDataScope().getRelationTypes());
        verify(ctx.userDataScopeRepository).save(any(RbacUserDataScope.class));
        verify(ctx.orgGovernanceCatalogService).validateRelationTypes(
                "TENANT_A",
                List.of("SERVICE"),
                "数据权限关系类型"
        );
    }

    @Test
    void createUserShouldRejectUnknownRelationType() {
        TestContext ctx = new TestContext();

        UserCreateRequest request = new UserCreateRequest();
        request.setUsername("edward");
        request.setPassword("abc12345");
        request.setOrgUnitIds(List.of(11L));
        DataScopeRule dataScope = new DataScopeRule();
        dataScope.setScopeType(RbacDataScopeType.RELATION);
        dataScope.setScopeColumn("org_code");
        dataScope.setRelationTypes(List.of("mystery"));
        request.setDataScope(dataScope);

        when(ctx.userRepository.findByTenantIdAndUsername("TENANT_A", "edward")).thenReturn(Optional.empty());
        when(ctx.passwordEncoder.encode("abc12345")).thenReturn("encoded_pwd");
        when(ctx.orgUnitRepository.findByIdIn(List.of(11L))).thenReturn(List.of(buildOrgUnit(11L, "TENANT_A")));
        when(ctx.userRepository.save(any(RbacUser.class))).thenAnswer(invocation -> {
            RbacUser user = invocation.getArgument(0);
            user.setId(105L);
            return user;
        });
        Mockito.doThrow(new BizException(ErrorCode.INVALID_PARAM, "数据权限关系类型存在未定义项: MYSTERY"))
                .when(ctx.orgGovernanceCatalogService)
                .validateRelationTypes("TENANT_A", List.of("MYSTERY"), "数据权限关系类型");

        BizException ex = assertThrows(BizException.class, () -> ctx.userAdminService.createUser(request, "TENANT_A", false));

        assertEquals(ErrorCode.INVALID_PARAM, ex.getErrorCode());
    }

    private static RbacUserDataScope buildScope(Long userId, String scopeType, String scopeColumn, String scopeRule) {
        RbacUserDataScope entity = new RbacUserDataScope();
        entity.setUserId(userId);
        entity.setScopeType(scopeType);
        entity.setScopeColumn(scopeColumn);
        entity.setScopeRule(scopeRule);
        entity.setStatus(1);
        return entity;
    }

    private static com.lingsql.organization.entity.OrgUnit buildOrgUnit(Long id, String tenantId) {
        com.lingsql.organization.entity.OrgUnit unit = new com.lingsql.organization.entity.OrgUnit();
        unit.setId(id);
        unit.setTenantId(tenantId);
        unit.setUnitName("组织" + id);
        return unit;
    }

    private static com.lingsql.organization.entity.UserOrgMembership buildMembership(Long userId, Long orgUnitId, String tenantId) {
        com.lingsql.organization.entity.UserOrgMembership membership = new com.lingsql.organization.entity.UserOrgMembership();
        membership.setUserId(userId);
        membership.setOrgUnitId(orgUnitId);
        membership.setTenantId(tenantId);
        membership.setIsPrimary(1);
        return membership;
    }

    private static final class TestContext {
        private final RbacUserRepository userRepository = Mockito.mock(RbacUserRepository.class);
        private final RbacUserRoleRepository userRoleRepository = Mockito.mock(RbacUserRoleRepository.class);
        private final RbacRoleDataScopeRepository roleDataScopeRepository = Mockito.mock(RbacRoleDataScopeRepository.class);
        private final RbacRoleRepository roleRepository = Mockito.mock(RbacRoleRepository.class);
        private final PasswordEncoder passwordEncoder = Mockito.mock(PasswordEncoder.class);
        private final TokenService tokenService = Mockito.mock(TokenService.class);
        private final RefreshTokenService refreshTokenService = Mockito.mock(RefreshTokenService.class);
        private final IAuthorizationSessionLifecycle authorizationSessionLifecycle =
                Mockito.mock(IAuthorizationSessionLifecycle.class);
        private final PageParamResolver pageParamResolver = Mockito.mock(PageParamResolver.class);
        private final OrgUnitRepository orgUnitRepository = Mockito.mock(OrgUnitRepository.class);
        private final UserOrgMembershipRepository userOrgMembershipRepository = Mockito.mock(UserOrgMembershipRepository.class);
        private final RbacUserDataScopeRepository userDataScopeRepository = Mockito.mock(RbacUserDataScopeRepository.class);
        private final OrgGovernanceCatalogService orgGovernanceCatalogService = Mockito.mock(OrgGovernanceCatalogService.class);
        private final UserAdminService userAdminService = new UserAdminService(
                userRepository,
                userRoleRepository,
                roleDataScopeRepository,
                roleRepository,
                passwordEncoder,
                new PasswordPolicyService(),
                tokenService,
                refreshTokenService,
                authorizationSessionLifecycle,
                pageParamResolver,
                orgUnitRepository,
                userOrgMembershipRepository,
                userDataScopeRepository,
                orgGovernanceCatalogService
        );

        private TestContext() {
            when(authorizationSessionLifecycle.publish(any(), any())).thenAnswer(invocation ->
                    ((Supplier<?>) invocation.getArgument(1)).get()
            );
        }
    }

    /**
     * 更新用户时保留原有角色，必须是"先删后插"。
     *
     * <p>2026-10-31 线上实测：保存角色时命中唯一键 {@code uk_user_role}
     * （Duplicate entry '9-2'）导致 500。根因是派生删除在 Hibernate 的 flush 顺序里
     * 排在 INSERT 之后。仓储方法已改为 {@code @Modifying(flushAutomatically = true)} 的批量删除，
     * 本用例锁住"调用顺序"，避免有人把仓储改回派生删除。</p>
     *
     * @author 余炘洋
     * @date 2026-10-31
     */
    @Test
    void updateUserShouldDeleteRolesBeforeInserting() {
        TestContext ctx = new TestContext();

        RbacUser existing = new RbacUser();
        existing.setId(201L);
        existing.setTenantId("TENANT_A");
        existing.setNickname("旧昵称");

        RbacRole role = new RbacRole();
        role.setId(2L);
        role.setTenantId("TENANT_A");

        when(ctx.userRepository.findById(201L)).thenReturn(Optional.of(existing));
        when(ctx.roleRepository.findByIdIn(List.of(2L))).thenReturn(List.of(role));
        when(ctx.userRoleRepository.findRoleIdsByUserId(201L)).thenReturn(List.of(2L));
        when(ctx.userOrgMembershipRepository.findByUserIdOrderByIsPrimaryDescIdAsc(201L)).thenReturn(List.of());
        when(ctx.userDataScopeRepository.findByUserId(201L)).thenReturn(Optional.empty());

        UserUpdateRequest request = new UserUpdateRequest();
        request.setRoleIds(List.of(2L));

        ctx.userAdminService.updateUser(201L, request, "TENANT_A", false);

        org.mockito.InOrder inOrder = org.mockito.Mockito.inOrder(ctx.userRoleRepository);
        inOrder.verify(ctx.userRoleRepository).deleteByUserId(201L);
        inOrder.verify(ctx.userRoleRepository).saveAll(any());
    }

    @Test
    void updateUserShouldRejectAllOrCustomDataScopeForTenantAdmin() {
        TestContext ctx = new TestContext();

        RbacUser existing = new RbacUser();
        existing.setId(202L);
        existing.setTenantId("TENANT_A");
        existing.setStatus(1);
        when(ctx.userRepository.findById(202L)).thenReturn(Optional.of(existing));

        UserUpdateRequest allReq = new UserUpdateRequest();
        DataScopeRule allScope = new DataScopeRule();
        allScope.setScopeType(RbacDataScopeType.ALL);
        allReq.setDataScope(allScope);
        assertEquals(ErrorCode.FORBIDDEN,
                assertThrows(BizException.class, () -> ctx.userAdminService.updateUser(202L, allReq, "TENANT_A", false))
                        .getErrorCode());

        UserUpdateRequest customReq = new UserUpdateRequest();
        DataScopeRule customScope = new DataScopeRule();
        customScope.setScopeType(RbacDataScopeType.CUSTOM);
        customScope.setScopeRule("1=1");
        customReq.setDataScope(customScope);
        assertEquals(ErrorCode.FORBIDDEN,
                assertThrows(BizException.class, () -> ctx.userAdminService.updateUser(202L, customReq, "TENANT_A", false))
                        .getErrorCode());
    }
}
