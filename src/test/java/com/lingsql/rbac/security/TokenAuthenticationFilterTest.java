package com.lingsql.rbac.security;

import com.lingsql.context.TenantContext;
import com.lingsql.rbac.service.TokenService;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.when;

/**
 * TokenAuthenticationFilter 线程上下文清理回归测试：
 * 即使下游拦截器/过滤器直接返回 403 或抛出异常，也必须清理 TenantContext 与 MDC。
 */
class TokenAuthenticationFilterTest {

    @AfterEach
    void cleanup() {
        SecurityContextHolder.clearContext();
        TenantContext.clear();
        MDC.clear();
    }

    @Test
    void doFilterShouldClearTenantContextAndMdcWhenDownstreamShortCircuits() throws Exception {
        TokenService tokenService = Mockito.mock(TokenService.class);
        CredentialSessionValidator validator = Mockito.mock(CredentialSessionValidator.class);
        TokenAuthenticationFilter filter = new TokenAuthenticationFilter(tokenService, validator);

        RbacUserSession session = new RbacUserSession();
        session.setUserId(42L);
        session.setTenantId("TENANT_A");
        session.setPermissions(List.of("API:CHAT:ASK"));

        when(tokenService.parseSession("valid-token"))
                .thenReturn(new TokenService.TokenParseResult(TokenService.TokenStatus.VALID, session));
        when(validator.isValid(session)).thenReturn(true);

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/admin/users");
        request.addHeader(RbacSecurityConstants.AUTH_HEADER, RbacSecurityConstants.BEARER_PREFIX + "valid-token");
        MockHttpServletResponse response = new MockHttpServletResponse();

        String[] observedTenantInsideChain = new String[1];
        FilterChain shortCircuit403Chain = (req, res) -> {
            observedTenantInsideChain[0] = TenantContext.getTenantId();
            ((MockHttpServletResponse) res).setStatus(403);
        };

        filter.doFilter(request, response, shortCircuit403Chain);

        assertEquals("TENANT_A", observedTenantInsideChain[0]);
        assertNull(TenantContext.getTenantId(), "请求结束后必须清理 TenantContext 防止线程复用串透");
        assertNull(MDC.get("tenantId"), "请求结束后必须清理 MDC tenantId");
        assertNull(MDC.get("userId"), "请求结束后必须清理 MDC userId");
    }

    @Test
    void doFilterShouldClearTenantContextEvenWhenDownstreamThrows() {
        TokenService tokenService = Mockito.mock(TokenService.class);
        CredentialSessionValidator validator = Mockito.mock(CredentialSessionValidator.class);
        TokenAuthenticationFilter filter = new TokenAuthenticationFilter(tokenService, validator);

        RbacUserSession session = new RbacUserSession();
        session.setUserId(42L);
        session.setTenantId("TENANT_A");
        session.setPermissions(List.of("API:CHAT:ASK"));

        when(tokenService.parseSession("valid-token"))
                .thenReturn(new TokenService.TokenParseResult(TokenService.TokenStatus.VALID, session));
        when(validator.isValid(session)).thenReturn(true);

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/admin/users");
        request.addHeader(RbacSecurityConstants.AUTH_HEADER, RbacSecurityConstants.BEARER_PREFIX + "valid-token");
        MockHttpServletResponse response = new MockHttpServletResponse();

        FilterChain throwingChain = (req, res) -> {
            throw new IllegalStateException("downstream error");
        };

        assertThrows(IllegalStateException.class, () -> filter.doFilter(request, response, throwingChain));
        assertNull(TenantContext.getTenantId(), "异常中断后也必须清理 TenantContext");
        assertNull(MDC.get("tenantId"));
    }
}
