package com.lingsql.audit.service;

import com.lingsql.audit.model.AuditLogCommand;
import com.lingsql.billing.invocation.BillingAccessDeniedException;
import com.lingsql.billing.invocation.BillingInvocationConflictException;
import com.lingsql.config.LingSqlProperties;
import com.lingsql.rbac.security.RbacUserSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 审计执行器异常透传、客户端 IP 可信解析与详情脱敏单元测试。
 *
 * @author 余炘洋
 * @date 2026-12-29
 */
class AuditOperationExecutorAndSanitizerTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final AuditDeliveryService auditDeliveryService = mock(AuditDeliveryService.class);
    private final AuditDeliveryPublisher auditDeliveryPublisher = mock(AuditDeliveryPublisher.class);

    @BeforeEach
    void bindSession() {
        RbacUserSession session = new RbacUserSession();
        session.setUserId(9L);
        session.setTenantId("sys_tenant");
        session.setUsername("admin");
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(session, "token", List.of())
        );
        when(auditDeliveryService.prepare(any(AuditLogCommand.class))).thenReturn("evt-1");
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void executeShouldPropagatePhysicalBillingExceptionsAndAccessDeniedInsteadOfWrappingAs500() {
        LingSqlProperties properties = new LingSqlProperties();
        AuditOperationExecutor executor = new AuditOperationExecutor(
                objectMapper, auditDeliveryService, auditDeliveryPublisher, properties);

        assertThrows(BillingInvocationConflictException.class, () -> executor.executeCommittedResult(
                "BILLING_INVOCATION_RESOLVE",
                "BILLING_INVOCATION",
                Map.of("id", "inv-1"),
                null,
                () -> {
                    throw new BillingInvocationConflictException("仅 UNKNOWN 物理调用允许裁决");
                },
                r -> r
        ));
        verify(auditDeliveryService).finalizeOutcome(eq("evt-1"), any(), eq(false), eq("仅 UNKNOWN 物理调用允许裁决"));

        assertThrows(BillingAccessDeniedException.class, () -> executor.execute(
                "TEST_BILLING",
                "BILLING",
                Map.of("id", 1L),
                null,
                () -> {
                    throw new BillingAccessDeniedException("余额不足，请升级套餐");
                }
        ));

        assertThrows(AccessDeniedException.class, () -> executor.execute(
                "TEST_AUTH",
                "RESOURCE",
                Map.of("id", 2L),
                null,
                () -> {
                    throw new AccessDeniedException("无权限访问");
                }
        ));
    }

    @Test
    void resolveIpShouldIgnoreSpoofedForwardedHeaderWhenProxyUntrustedAndHonorTrustedProxy() {
        LingSqlProperties untrustedProps = new LingSqlProperties();
        untrustedProps.getSecurity().getRateLimit().setTrustProxyHeaders(false);
        AuditOperationExecutor untrustedExecutor = new AuditOperationExecutor(
                objectMapper, auditDeliveryService, auditDeliveryPublisher, untrustedProps);

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("198.51.100.10");
        request.addHeader("X-Forwarded-For", "1.2.3.4");
        request.addHeader("X-Real-IP", "5.6.7.8");

        untrustedExecutor.execute("ACT", "RES", Map.of("id", 1L), request, () -> "ok");

        ArgumentCaptor<AuditLogCommand> captor = ArgumentCaptor.forClass(AuditLogCommand.class);
        verify(auditDeliveryService).prepare(captor.capture());
        assertEquals("198.51.100.10", captor.getValue().getRequestIp(), "未信任代理时必须忽略伪造代理头");

        LingSqlProperties trustedProps = new LingSqlProperties();
        trustedProps.getSecurity().getRateLimit().setTrustProxyHeaders(true);
        trustedProps.getSecurity().getRateLimit().setTrustedProxyIps(List.of("10.0.0.1"));
        AuditOperationExecutor trustedExecutor = new AuditOperationExecutor(
                objectMapper, auditDeliveryService, auditDeliveryPublisher, trustedProps);

        MockHttpServletRequest proxiedRequest = new MockHttpServletRequest();
        proxiedRequest.setRemoteAddr("10.0.0.1");
        proxiedRequest.addHeader("X-Forwarded-For", "203.0.113.9, 10.0.0.1");

        trustedExecutor.execute("ACT", "RES", Map.of("id", 2L), proxiedRequest, () -> "ok");

        ArgumentCaptor<AuditLogCommand> trustedCaptor = ArgumentCaptor.forClass(AuditLogCommand.class);
        verify(auditDeliveryService, org.mockito.Mockito.times(2)).prepare(trustedCaptor.capture());
        assertEquals("203.0.113.9", trustedCaptor.getAllValues().get(1).getRequestIp());
    }

    @Test
    void sanitizerShouldRedactSensitiveTextInJsonLeafStringsAndPreserveStructuredId() {
        AuditDetailSanitizer sanitizer = new AuditDetailSanitizer(objectMapper);

        String structured = sanitizer.sanitize(
                "{\"id\":42,\"message\":\"Authorization: Bearer sk-secret-123\",\"notes\":[\"jdbc:mysql://h/db?password=p@ss&useSSL=false\"]}"
        );

        assertTrue(structured.contains("\"id\":42"), "结构化对象中的资源 ID 必须保留");
        assertFalse(structured.contains("sk-secret-123"), "JSON 字符串叶节点中的 Bearer 令牌必须脱敏");
        assertFalse(structured.contains("p@ss"), "JSON 数组字符串元素中的口令必须脱敏");
        assertTrue(structured.contains("useSSL=false"), "非敏感查询参数不应被过度截断");
    }
}
