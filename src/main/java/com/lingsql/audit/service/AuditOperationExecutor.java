package com.lingsql.audit.service;

import com.lingsql.audit.model.AuditLogCommand;
import com.lingsql.billing.invocation.PhysicalBillingException;
import com.lingsql.common.exception.BizException;
import com.lingsql.common.exception.ErrorCode;
import com.lingsql.common.result.ApiResponse;
import com.lingsql.config.LingSqlProperties;
import com.lingsql.rbac.security.RateLimitClientIpResolver;
import com.lingsql.rbac.security.RbacSecurityUtils;
import com.lingsql.rbac.security.RbacUserSession;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.util.function.Function;
import java.util.function.Supplier;

/**
 * 管理操作统一执行器，负责审计与异常包装。
 *
 * @author 余炘洋
 * @date 2026-01-28
 */
@Slf4j
@Service
public class AuditOperationExecutor {

    private final ObjectMapper objectMapper;
    private final AuditDeliveryService auditDeliveryService;
    private final AuditDeliveryPublisher auditDeliveryPublisher;
    private final LingSqlProperties properties;

    public AuditOperationExecutor(ObjectMapper objectMapper,
                                  AuditDeliveryService auditDeliveryService,
                                  AuditDeliveryPublisher auditDeliveryPublisher) {
        this(objectMapper, auditDeliveryService, auditDeliveryPublisher, null);
    }

    @Autowired
    public AuditOperationExecutor(ObjectMapper objectMapper,
                                  AuditDeliveryService auditDeliveryService,
                                  AuditDeliveryPublisher auditDeliveryPublisher,
                                  LingSqlProperties properties) {
        this.objectMapper = objectMapper;
        this.auditDeliveryService = auditDeliveryService;
        this.auditDeliveryPublisher = auditDeliveryPublisher;
        this.properties = properties;
    }

    public <T> ApiResponse<T> execute(String action, String resource, Object request, HttpServletRequest http, Supplier<T> supplier) {
        return executeInternal(action, resource, request, http, supplier, result -> request, false);
    }

    public <T> ApiResponse<T> execute(String action,
                                      String resource,
                                      Object request,
                                      HttpServletRequest http,
                                      Supplier<T> supplier,
                                      Function<T, Object> successAuditDetailMapper) {
        Function<T, Object> mapper = successAuditDetailMapper == null ? result -> request : successAuditDetailMapper;
        return executeInternal(action, resource, request, http, supplier, mapper, false);
    }

    /**
     * 执行独立事务提交的创建操作。业务提交后即使审计结果暂时无法收口，也返回稳定回执，
     * 已持久化的 PREPARED 事件由审计补偿任务转为 UNKNOWN 并触发人工核对。
     *
     * @param action 操作类型
     * @param resource 资源类型
     * @param request 请求对象
     * @param http HTTP 请求
     * @param supplier 业务操作
     * @param successAuditDetailMapper 成功审计详情映射
     * @return 业务回执
     * @author 余炘洋
     * @date 2026-08-15
     */
    public <T> ApiResponse<T> executeCommittedResult(String action,
                                                     String resource,
                                                     Object request,
                                                     HttpServletRequest http,
                                                     Supplier<T> supplier,
                                                     Function<T, Object> successAuditDetailMapper) {
        Function<T, Object> mapper = successAuditDetailMapper == null ? result -> request : successAuditDetailMapper;
        return executeInternal(action, resource, request, http, supplier, mapper, true);
    }

    public ApiResponse<String> executeVoid(String action, String resource, Object request, HttpServletRequest http, Runnable runnable, String successMessage) {
        return executeInternal(action, resource, request, http, () -> {
            runnable.run();
            return successMessage;
        }, result -> request, false);
    }

    private <T> ApiResponse<T> executeInternal(String action,
                                               String resource,
                                               Object request,
                                               HttpServletRequest http,
                                               Supplier<T> supplier,
                                               Function<T, Object> successAuditDetailMapper,
                                               boolean committedResultWins) {
        AuditLogCommand command = buildCommand(action, resource, request, http);
        String eventId = auditDeliveryService.prepare(command);
        T result;
        try {
            result = supplier.get();
        } catch (PhysicalBillingException ex) {
            finalizeFailure(eventId, request, ex);
            throw ex;
        } catch (BizException ex) {
            finalizeFailure(eventId, request, ex);
            throw ex;
        } catch (AccessDeniedException ex) {
            finalizeFailure(eventId, request, ex);
            throw ex;
        } catch (AuditPersistenceException ex) {
            throw ex;
        } catch (Exception ex) {
            finalizeFailure(eventId, request, ex);
            throw new BizException(ErrorCode.SYSTEM_ERROR, "系统异常，请稍后再试", ex);
        }
        Object auditDetail = resolveSuccessDetail(successAuditDetailMapper, result, request, eventId);
        try {
            finalizeSuccess(eventId, auditDetail);
        } catch (AuditPersistenceException ex) {
            if (committedResultWins) {
                log.error("业务已提交但审计结果暂未持久化: eventId={}, action={}, resource={}",
                        eventId, action, resource, ex);
                return ApiResponse.success(result);
            }
            throw ex;
        } catch (Exception ex) {
            if (committedResultWins) {
                log.error("业务已提交但审计结果暂未持久化: eventId={}, action={}, resource={}",
                        eventId, action, resource, ex);
                return ApiResponse.success(result);
            }
            throw new AuditPersistenceException("成功操作的审计结果无法持久化，需要人工核对", ex);
        }
        return ApiResponse.success(result);
    }

    private AuditLogCommand buildCommand(String action,
                                         String resource,
                                         Object request,
                                         HttpServletRequest http) {
        RbacUserSession session = RbacSecurityUtils.currentSession();
        if (session == null) {
            throw new AuditPersistenceException("缺少审计操作人上下文，已拒绝执行管理操作", null);
        }
        AuditLogCommand command = new AuditLogCommand();
        command.setTenantId(session.getTenantId());
        command.setUserId(session.getUserId());
        command.setRealUserId(session.getUserId());
        command.setUsername(session.getUsername());
        command.setAction(action);
        command.setResource(resource);
        command.setDetail(serialize(request));
        command.setRequestIp(resolveIp(http));
        command.setUserAgent(resolveUserAgent(http));
        return command;
    }

    private <T> Object resolveSuccessDetail(Function<T, Object> mapper,
                                            T result,
                                            Object fallback,
                                            String eventId) {
        try {
            return mapper.apply(result);
        } catch (Exception ex) {
            log.error("成功审计详情映射失败，使用原始请求: eventId={}", eventId, ex);
            return fallback;
        }
    }

    private void finalizeSuccess(String eventId, Object detail) {
        auditDeliveryService.finalizeOutcome(eventId, serialize(detail), true, null);
        auditDeliveryPublisher.publishNow(eventId);
    }

    private void finalizeFailure(String eventId, Object detail, Exception businessFailure) {
        try {
            auditDeliveryService.finalizeOutcome(eventId, serialize(detail), false, businessFailure.getMessage());
            auditDeliveryPublisher.publishNow(eventId);
        } catch (Exception auditFailure) {
            businessFailure.addSuppressed(auditFailure);
            log.error("失败操作的审计结果持久化异常: eventId={}", eventId, auditFailure);
        }
    }

    private String serialize(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            log.warn("审计详情序列化失败: {}", ex.getMessage());
            return String.valueOf(value);
        }
    }

    private String resolveIp(HttpServletRequest http) {
        if (http == null) {
            return null;
        }
        LingSqlProperties.Security.RateLimit rateLimit = properties == null || properties.getSecurity() == null
                ? null
                : properties.getSecurity().getRateLimit();
        return RateLimitClientIpResolver.resolve(http, rateLimit);
    }

    private String resolveUserAgent(HttpServletRequest http) {
        if (http == null) {
            return null;
        }
        return http.getHeader("User-Agent");
    }
}
