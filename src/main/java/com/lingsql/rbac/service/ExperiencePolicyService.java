package com.lingsql.rbac.service;

import com.lingsql.common.exception.BizException;
import com.lingsql.common.exception.ErrorCode;
import com.lingsql.rbac.authorization.AuthorizationChange;
import com.lingsql.rbac.authorization.AuthorizationChangeKind;
import com.lingsql.rbac.authorization.IAuthorizationSessionLifecycle;
import com.lingsql.rbac.entity.RbacUser;
import com.lingsql.rbac.entity.RbacUserExperiencePolicy;
import com.lingsql.rbac.model.DataScopeRule;
import com.lingsql.rbac.model.ExperiencePolicyRequest;
import com.lingsql.rbac.model.ExperiencePolicyView;
import com.lingsql.rbac.model.RbacDataScopeType;
import com.lingsql.rbac.repository.RbacUserExperiencePolicyRepository;
import com.lingsql.rbac.repository.RbacUserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Optional;

/**
 * 体验账号策略服务。
 *
 * @author 余炘洋
 * @date 2026-01-23
 */
@Service
@RequiredArgsConstructor
public class ExperiencePolicyService {

    private final RbacUserExperiencePolicyRepository repository;
    private final RbacUserRepository userRepository;
    private final ObjectMapper objectMapper;
    private final IAuthorizationSessionLifecycle authorizationSessionLifecycle;

    /**
     * 查询体验账号策略（强制校验目标用户存在及租户归属）。
     *
     * @param userId          目标用户ID
     * @param sessionTenantId 操作人租户ID
     * @param sysAdmin        是否平台系统管理员
     * @return 策略视图
     * @author 余炘洋
     * @date 2026-01-23
     */
    public ExperiencePolicyView getPolicy(Long userId, String sessionTenantId, boolean sysAdmin) {
        verifyUserTenantAccess(userId, sessionTenantId, sysAdmin);
        return loadPolicyView(userId);
    }

    /**
     * 保存体验账号策略（强制校验目标用户租户归属及非超管数据权限范围）。
     *
     * @param userId          目标用户ID
     * @param request         请求
     * @param sessionTenantId 操作人租户ID
     * @param sysAdmin        是否平台系统管理员
     * @return 策略视图
     * @author 余炘洋
     * @date 2026-01-23
     */
    public ExperiencePolicyView savePolicy(
            Long userId,
            ExperiencePolicyRequest request,
            String sessionTenantId,
            boolean sysAdmin
    ) {
        if (request == null) {
            throw new BizException(ErrorCode.INVALID_PARAM, "体验账号策略请求不能为空");
        }
        verifyUserTenantAccess(userId, sessionTenantId, sysAdmin);
        validateDataScopeOverride(request.getDataScopeOverride(), sysAdmin);
        return authorizationSessionLifecycle.publish(
                AuthorizationChange.user(userId, AuthorizationChangeKind.EXPERIENCE_POLICY),
                () -> savePolicyInsidePublication(userId, request)
        );
    }

    private RbacUser verifyUserTenantAccess(Long userId, String sessionTenantId, boolean sysAdmin) {
        if (userId == null) {
            throw new BizException(ErrorCode.INVALID_PARAM, "用户ID不能为空");
        }
        RbacUser targetUser = userRepository.findById(userId)
                .orElseThrow(() -> new BizException(ErrorCode.USER_NOT_FOUND, "用户不存在"));
        if (sysAdmin) {
            return targetUser;
        }
        if (!StringUtils.hasText(sessionTenantId) || !StringUtils.hasText(targetUser.getTenantId())) {
            throw new BizException(ErrorCode.FORBIDDEN, "无权限访问");
        }
        if (!sessionTenantId.trim().equals(targetUser.getTenantId().trim())) {
            throw new BizException(ErrorCode.FORBIDDEN, "无权限访问其他租户用户体验策略");
        }
        return targetUser;
    }

    private void validateDataScopeOverride(DataScopeRule override, boolean sysAdmin) {
        if (override == null || !StringUtils.hasText(override.getScopeType())) {
            return;
        }
        String scopeType = override.getScopeType().trim().toUpperCase();
        if (!sysAdmin && (RbacDataScopeType.ALL.equals(scopeType) || RbacDataScopeType.CUSTOM.equals(scopeType))) {
            throw new BizException(ErrorCode.FORBIDDEN, "仅平台超级管理员允许配置 ALL 或 CUSTOM 数据权限");
        }
    }

    private ExperiencePolicyView loadPolicyView(Long userId) {
        ExperiencePolicyView view = new ExperiencePolicyView();
        view.setUserId(userId);
        Optional<RbacUserExperiencePolicy> policyOpt = repository.findByUserId(userId);
        if (policyOpt.isEmpty()) {
            return view;
        }
        RbacUserExperiencePolicy policy = policyOpt.get();
        view.setStatus(policy.getStatus());
        view.setMenuWhitelist(parseWhitelist(policy.getMenuWhitelist()));
        view.setDataScopeOverride(parseDataScope(policy.getDataScopeOverride()));
        return view;
    }

    private ExperiencePolicyView savePolicyInsidePublication(Long userId, ExperiencePolicyRequest request) {
        RbacUserExperiencePolicy policy = repository.findByUserId(userId)
                .orElseGet(RbacUserExperiencePolicy::new);
        policy.setUserId(userId);
        policy.setMenuWhitelist(writeJson(request.getMenuWhitelist()));
        policy.setDataScopeOverride(writeJson(request.getDataScopeOverride()));
        if (request.getEnabled() != null) {
            policy.setStatus(request.getEnabled() ? 1 : 0);
        } else if (policy.getStatus() == null) {
            policy.setStatus(1);
        }
        repository.save(policy);
        return loadPolicyView(userId);
    }

    private List<String> parseWhitelist(String json) {
        if (!StringUtils.hasText(json)) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, objectMapper.getTypeFactory()
                    .constructCollectionType(List.class, String.class));
        } catch (Exception ex) {
            return List.of();
        }
    }

    private DataScopeRule parseDataScope(String json) {
        if (!StringUtils.hasText(json)) {
            return null;
        }
        try {
            return objectMapper.readValue(json, DataScopeRule.class);
        } catch (Exception ex) {
            return null;
        }
    }

    private String writeJson(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw new BizException(ErrorCode.SYSTEM_ERROR, "体验账号策略序列化失败", ex);
        }
    }
}
