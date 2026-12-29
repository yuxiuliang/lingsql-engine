package com.lingsql.common.exception;

import com.lingsql.billing.invocation.BillingAccessDeniedException;
import com.lingsql.billing.invocation.BillingInvocationUnknownException;
import com.lingsql.common.result.ApiResponse;
import com.lingsql.rbac.authorization.AuthorizationStateUnavailableException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.mock.http.MockHttpInputMessage;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import static org.junit.jupiter.api.Assertions.assertEquals;

class GlobalExceptionHandlerTest {

    @Test
    void noResourceFoundShouldReturnNotFoundResponse() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();

        ApiResponse<Void> response = handler.handleNoResourceFoundException(
                new NoResourceFoundException(HttpMethod.GET, "/static/admin/index.html", "")
        );

        assertEquals(404, response.getCode());
        assertEquals("资源不存在", response.getMessage());
    }

    @Test
    void httpMessageNotReadableShouldReturnInvalidParamResponse() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRequestURI("/api/v1/chat/history/1");

        ApiResponse<Void> response = handler.handleHttpMessageNotReadableException(
                new HttpMessageNotReadableException("JSON parse error", new MockHttpInputMessage(new byte[0])),
                request
        );

        assertEquals(400, response.getCode());
        assertEquals("请求体格式错误", response.getMessage());
    }

    @Test
    void loginHttpMessageNotReadableShouldReturnGenericUnauthorizedResponse() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRequestURI("/api/v1/auth/login");

        ApiResponse<Void> response = handler.handleHttpMessageNotReadableException(
                new HttpMessageNotReadableException("JSON parse error", new MockHttpInputMessage(new byte[0])),
                request
        );

        assertEquals(401, response.getCode());
        assertEquals("账号、密码或租户信息错误", response.getMessage());
    }

    /**
     * 对没有对应映射的方法（例如 DELETE 用户）必须报 405，而不是"系统异常"。
     *
     * <p>2026-10-31 线上实测：`DELETE /api/v1/admin/users/9` 返回 code=500「系统异常，请稍后再试」，
     * 让人以为是服务端坏了，实际只是没实现该接口。</p>
     *
     * @author 余炘洋
     * @date 2026-10-31
     */
    @Test
    void requestMethodNotSupportedShouldReturnMethodNotSupportedResponse() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();

        ApiResponse<Void> response = handler.handleRequestMethodNotSupported(
                new org.springframework.web.HttpRequestMethodNotSupportedException("DELETE")
        );

        assertEquals(405, response.getCode());
        assertEquals("请求方法不支持：DELETE", response.getMessage());
    }

    @Test
    void billingAccessDeniedShouldReturn631() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();

        ApiResponse<Void> response = handler.handleBillingAccessDeniedException(
                new BillingAccessDeniedException("余额不足，请升级套餐")
        );

        assertEquals(ErrorCode.BILLING_BALANCE_INSUFFICIENT.getCode(), response.getCode());
        assertEquals("余额不足，请升级套餐", response.getMessage());
    }

    @Test
    void billingInvocationUnknownShouldReturnModelUnavailableCode() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();

        ApiResponse<Void> response = handler.handleBillingInvocationUnknownException(
                new BillingInvocationUnknownException("物理模型调用结果不确定，禁止自动退款或切换模型")
        );

        assertEquals(ErrorCode.MODEL_UNAVAILABLE.getCode(), response.getCode());
        assertEquals("物理模型调用结果不确定，禁止自动退款或切换模型", response.getMessage());
    }

    @Test
    void authorizationStateUnavailableShouldReturn401AndPreserveLoginAntiEnumeration() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();

        MockHttpServletRequest loginRequest = new MockHttpServletRequest();
        loginRequest.setRequestURI("/api/v1/auth/login");
        ApiResponse<Void> loginResp = handler.handleAuthorizationStateUnavailableException(
                new AuthorizationStateUnavailableException("授权租户已过期"), loginRequest);
        assertEquals(401, loginResp.getCode());
        assertEquals("账号、密码或租户信息错误", loginResp.getMessage());

        MockHttpServletRequest normalRequest = new MockHttpServletRequest();
        normalRequest.setRequestURI("/api/v1/chat/ask");
        ApiResponse<Void> normalResp = handler.handleAuthorizationStateUnavailableException(
                new AuthorizationStateUnavailableException("授权租户状态不可用"), normalRequest);
        assertEquals(401, normalResp.getCode());
    }

    @Test
    void missingParamAndTypeMismatchShouldReturn400InvalidParam() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRequestURI("/api/v1/admin/billing/ledger/evidence");

        ApiResponse<Void> missingResp = handler.handleMissingServletRequestParameterException(
                new MissingServletRequestParameterException("tenantId", "String"), request);
        assertEquals(400, missingResp.getCode());
        assertEquals("缺少必填请求参数：tenantId", missingResp.getMessage());

        ApiResponse<Void> mismatchResp = handler.handleMethodArgumentTypeMismatchException(
                new MethodArgumentTypeMismatchException("abc", Long.class, "id", null, new NumberFormatException()),
                request);
        assertEquals(400, mismatchResp.getCode());
        assertEquals("请求参数类型错误：id", mismatchResp.getMessage());
    }
}
