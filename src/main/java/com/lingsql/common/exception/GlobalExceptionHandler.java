package com.lingsql.common.exception;

import com.lingsql.billing.invocation.BillingAccessDeniedException;
import com.lingsql.billing.invocation.BillingInvocationConflictException;
import com.lingsql.billing.invocation.BillingInvocationUnknownException;
import com.lingsql.common.exception.BizException;
import com.lingsql.common.exception.ErrorCode;
import com.lingsql.common.result.ApiResponse;
import com.lingsql.common.trace.RequestTraceContext;
import com.lingsql.executor.SqlExecutionException;
import com.lingsql.rbac.authorization.AuthorizationStateUnavailableException;
import jakarta.validation.ConstraintViolationException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.context.support.DefaultMessageSourceResolvable;
import org.springframework.validation.BindException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Optional;

/**
 * 全局异常处理器。
 *
 * @author 余炘洋
 * @date 2026-01-23
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final String LOGIN_PATH = "/api/v1/auth/login";
    private static final String REFRESH_PATH = "/api/v1/auth/refresh";
    private static final String LOGIN_ERROR_MESSAGE = "账号、密码或租户信息错误";

    /**
     * 处理请求体参数校验异常。
     *
     * @param ex 异常
     * @return 统一响应
     * @author 余炘洋
     * @date 2026-01-23
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ApiResponse<Void> handleMethodArgumentNotValidException(MethodArgumentNotValidException ex, HttpServletRequest request) {
        if (isLoginRequest(request)) {
            return attachRequestId(ApiResponse.fail(ErrorCode.UNAUTHORIZED, LOGIN_ERROR_MESSAGE));
        }
        String message = Optional.ofNullable(ex.getBindingResult().getFieldError())
                .map(DefaultMessageSourceResolvable::getDefaultMessage)
                .orElse("参数校验失败");
        return attachRequestId(ApiResponse.fail(ErrorCode.INVALID_PARAM, message));
    }

    /**
     * 处理表单绑定校验异常。
     *
     * @param ex 异常
     * @return 统一响应
     * @author 余炘洋
     * @date 2026-01-23
     */
    @ExceptionHandler(BindException.class)
    public ApiResponse<Void> handleBindException(BindException ex, HttpServletRequest request) {
        if (isLoginRequest(request)) {
            return attachRequestId(ApiResponse.fail(ErrorCode.UNAUTHORIZED, LOGIN_ERROR_MESSAGE));
        }
        String message = Optional.ofNullable(ex.getFieldError())
                .map(DefaultMessageSourceResolvable::getDefaultMessage)
                .orElse("参数校验失败");
        return attachRequestId(ApiResponse.fail(ErrorCode.INVALID_PARAM, message));
    }

    /**
     * 处理参数约束校验异常。
     *
     * @param ex 异常
     * @return 统一响应
     * @author 余炘洋
     * @date 2026-01-23
     */
    @ExceptionHandler(ConstraintViolationException.class)
    public ApiResponse<Void> handleConstraintViolationException(ConstraintViolationException ex, HttpServletRequest request) {
        if (isLoginRequest(request)) {
            return attachRequestId(ApiResponse.fail(ErrorCode.UNAUTHORIZED, LOGIN_ERROR_MESSAGE));
        }
        String message = ex.getConstraintViolations()
                .stream()
                .map(violation -> violation.getMessage())
                .filter(msg -> msg != null && !msg.isBlank())
                .findFirst()
                .orElse("参数校验失败");
        return attachRequestId(ApiResponse.fail(ErrorCode.INVALID_PARAM, message));
    }

    /**
     * 处理请求体无法解析异常。
     *
     * @param ex 异常
     * @return 统一响应
     * @author 余炘洋
     * @date 2026-04-11
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ApiResponse<Void> handleHttpMessageNotReadableException(HttpMessageNotReadableException ex, HttpServletRequest request) {
        if (isLoginRequest(request)) {
            return attachRequestId(ApiResponse.fail(ErrorCode.UNAUTHORIZED, LOGIN_ERROR_MESSAGE));
        }
        return attachRequestId(ApiResponse.fail(ErrorCode.INVALID_PARAM, "请求体格式错误"));
    }

    /**
     * 处理认证异常。
     *
     * @param ex 异常
     * @return 统一响应
     * @author 余炘洋
     * @date 2026-01-23
     */
    @ExceptionHandler(AuthenticationException.class)
    public ApiResponse<Void> handleAuthenticationException(AuthenticationException ex, HttpServletRequest request) {
        if (isLoginRequest(request)) {
            return attachRequestId(ApiResponse.fail(ErrorCode.UNAUTHORIZED, LOGIN_ERROR_MESSAGE));
        }
        if (isRefreshRequest(request)) {
            return attachRequestId(ApiResponse.fail(ErrorCode.UNAUTHORIZED, "登录状态已失效，请重新登录"));
        }
        return attachRequestId(ApiResponse.fail(ErrorCode.UNAUTHORIZED, "未登录或登录已过期"));
    }

    /**
     * 处理权限异常。
     *
     * @param ex 异常
     * @return 统一响应
     * @author 余炘洋
     * @date 2026-01-23
     */
    @ExceptionHandler(AccessDeniedException.class)
    public ApiResponse<Void> handleAccessDeniedException(AccessDeniedException ex) {
        return attachRequestId(ApiResponse.fail(ErrorCode.FORBIDDEN, "无权限访问"));
    }

    /**
     * 处理业务异常。
     *
     * @param ex 业务异常
     * @return 统一响应
     * @author 余炘洋
     * @date 2026-01-28
     */
    @ExceptionHandler(BizException.class)
    public ApiResponse<Void> handleBizException(BizException ex) {
        ErrorCode errorCode = ex.getErrorCode();
        if (errorCode == null) {
            errorCode = ErrorCode.BUSINESS_ERROR;
        }
        if (errorCode == ErrorCode.SYSTEM_ERROR || errorCode.getCode() >= 500) {
            log.error("业务异常: {}", ex.getMessage(), ex);
        } else {
            log.warn("业务异常: {}", ex.getMessage());
        }
        return attachRequestId(ApiResponse.fail(errorCode, ex.getMessage()));
    }

    /**
     * 处理物理模型计费幂等或状态冲突。
     *
     * @param ex 计费冲突异常
     * @return 统一响应
     * @author 余炘洋
     * @date 2026-08-15
     */
    @ExceptionHandler(BillingInvocationConflictException.class)
    public ApiResponse<Void> handleBillingInvocationConflictException(
            BillingInvocationConflictException ex) {
        log.warn("物理模型计费冲突: {}", ex.getMessage());
        return attachRequestId(ApiResponse.fail(ErrorCode.CONFLICT, ex.getMessage()));
    }

    /**
     * 处理物理模型计费访问拒绝（余额不足或租户不可计费）。
     *
     * @param ex 计费访问拒绝异常
     * @return 统一响应
     */
    @ExceptionHandler(BillingAccessDeniedException.class)
    public ApiResponse<Void> handleBillingAccessDeniedException(BillingAccessDeniedException ex) {
        log.warn("物理模型计费拒绝: {}", ex.getMessage());
        return attachRequestId(ApiResponse.fail(
                ErrorCode.BILLING_BALANCE_INSUFFICIENT,
                resolveSafeMessage(ex.getMessage(), ErrorCode.BILLING_BALANCE_INSUFFICIENT.getMessage())
        ));
    }

    /**
     * 处理物理模型调用进入 UNKNOWN 状态异常。
     *
     * @param ex 未知结果异常
     * @return 统一响应
     */
    @ExceptionHandler(BillingInvocationUnknownException.class)
    public ApiResponse<Void> handleBillingInvocationUnknownException(BillingInvocationUnknownException ex) {
        log.warn("物理模型调用结果不确定: {}", ex.getMessage());
        return attachRequestId(ApiResponse.fail(
                ErrorCode.MODEL_UNAVAILABLE,
                resolveSafeMessage(ex.getMessage(), "物理模型调用结果不确定，已转入人工核对")
        ));
    }

    /**
     * 处理授权权威状态不可用异常（如租户已停用/过期或授权版本变更）。
     *
     * @param ex      授权状态异常
     * @param request HTTP 请求
     * @return 统一响应
     */
    @ExceptionHandler(AuthorizationStateUnavailableException.class)
    public ApiResponse<Void> handleAuthorizationStateUnavailableException(
            AuthorizationStateUnavailableException ex,
            HttpServletRequest request
    ) {
        log.warn("授权权威状态不可用: uri={}, reason={}",
                request == null ? null : request.getRequestURI(), ex.getMessage());
        if (isLoginRequest(request)) {
            return attachRequestId(ApiResponse.fail(ErrorCode.UNAUTHORIZED, LOGIN_ERROR_MESSAGE));
        }
        if (isRefreshRequest(request)) {
            return attachRequestId(ApiResponse.fail(ErrorCode.UNAUTHORIZED, "登录状态已失效，请重新登录"));
        }
        return attachRequestId(ApiResponse.fail(ErrorCode.UNAUTHORIZED, "当前授权状态不可用，请重新登录或联系管理员"));
    }

    /**
     * 处理缺少必填查询参数异常。
     *
     * @param ex 异常
     * @return 统一响应
     */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ApiResponse<Void> handleMissingServletRequestParameterException(
            MissingServletRequestParameterException ex,
            HttpServletRequest request
    ) {
        if (isLoginRequest(request)) {
            return attachRequestId(ApiResponse.fail(ErrorCode.UNAUTHORIZED, LOGIN_ERROR_MESSAGE));
        }
        log.warn("缺少必填请求参数: parameter={}", ex.getParameterName());
        return attachRequestId(ApiResponse.fail(
                ErrorCode.INVALID_PARAM,
                "缺少必填请求参数：" + ex.getParameterName()
        ));
    }

    /**
     * 处理请求参数类型不匹配异常。
     *
     * @param ex 异常
     * @return 统一响应
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ApiResponse<Void> handleMethodArgumentTypeMismatchException(
            MethodArgumentTypeMismatchException ex,
            HttpServletRequest request
    ) {
        if (isLoginRequest(request)) {
            return attachRequestId(ApiResponse.fail(ErrorCode.UNAUTHORIZED, LOGIN_ERROR_MESSAGE));
        }
        log.warn("请求参数类型错误: parameter={}", ex.getName());
        return attachRequestId(ApiResponse.fail(
                ErrorCode.INVALID_PARAM,
                "请求参数类型错误：" + ex.getName()
        ));
    }

    /**
     * 处理 SQL 执行异常。
     *
     * @param ex SQL 异常
     * @return 统一响应
     * @author 余炘洋
     * @date 2026-01-28
     */
    @ExceptionHandler(SqlExecutionException.class)
    public ApiResponse<Void> handleSqlExecutionException(SqlExecutionException ex) {
        log.warn("SQL 执行异常: {}", ex.getMessage());
        return attachRequestId(ApiResponse.fail(ErrorCode.SQL_INVALID, "SQL 执行失败，请检查查询条件"));
    }

    /**
     * 处理静态资源不存在异常。
     *
     * @param ex 异常
     * @return 统一响应
     * @author 余炘洋
     * @date 2026-02-26
     */
    @ExceptionHandler(NoResourceFoundException.class)
    public ApiResponse<Void> handleNoResourceFoundException(NoResourceFoundException ex) {
        log.debug("资源不存在: {}", ex.getMessage());
        return attachRequestId(ApiResponse.fail(ErrorCode.NOT_FOUND, "资源不存在"));
    }

    /**
     * 处理请求方法不支持（例如对没有 DELETE 映射的接口发 DELETE）。
     *
     * <p>2026-10-31 修复：这类异常原先落到兜底分支，被统一包成「系统异常，请稍后再试」(500)，
     * 看起来像服务端故障，实际只是方法没实现。现在明确返回 405 并带上方法名。</p>
     *
     * @param ex 异常
     * @return 统一响应
     * @author 余炘洋
     * @date 2026-10-31
     */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ApiResponse<Void> handleRequestMethodNotSupported(HttpRequestMethodNotSupportedException ex) {
        log.warn("请求方法不支持: {}", ex.getMessage());
        return attachRequestId(ApiResponse.fail(
                ErrorCode.METHOD_NOT_SUPPORTED,
                "请求方法不支持：" + ex.getMethod()
        ));
    }

    /**
     * 处理未捕获异常。
     *
     * @param ex 异常
     * @return 统一响应
     * @author 余炘洋
     * @date 2026-01-28
     */
    @ExceptionHandler(Exception.class)
    public ApiResponse<Void> handleUnexpectedException(Exception ex) {
        log.error("系统异常: {}", ex.getMessage(), ex);
        return attachRequestId(ApiResponse.fail(ErrorCode.SYSTEM_ERROR, "系统异常，请稍后再试"));
    }

    private String resolveSafeMessage(String message, String fallback) {
        return (message == null || message.isBlank()) ? fallback : message;
    }

    private <T> ApiResponse<T> attachRequestId(ApiResponse<T> response) {
        if (response == null) {
            return null;
        }
        response.setRequestId(RequestTraceContext.resolveRequestId());
        return response;
    }

    private boolean isLoginRequest(HttpServletRequest request) {
        if (request == null) {
            return false;
        }
        String uri = request.getRequestURI();
        return uri != null && uri.startsWith(LOGIN_PATH);
    }

    private boolean isRefreshRequest(HttpServletRequest request) {
        if (request == null) {
            return false;
        }
        String uri = request.getRequestURI();
        return uri != null && uri.startsWith(REFRESH_PATH);
    }
}
