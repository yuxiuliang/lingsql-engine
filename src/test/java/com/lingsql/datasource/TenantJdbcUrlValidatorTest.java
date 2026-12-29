package com.lingsql.datasource;

import com.lingsql.common.exception.BizException;
import com.lingsql.common.exception.ErrorCode;
import com.lingsql.config.LingSqlProperties;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 租户数据库连接地址校验器测试。
 *
 * @author 余炘洋
 * @date 2026-10-17
 */
class TenantJdbcUrlValidatorTest {

    @Test
    void validateShouldAcceptSupportedMysqlUrls() {
        TenantJdbcUrlValidator validator = createValidator(List.of());

        assertDoesNotThrow(() -> validator.validate("jdbc:mysql://db.example.com:3306/sales"));
        assertDoesNotThrow(() -> validator.validate("jdbc:mysql://mysql/order_db"));
        assertDoesNotThrow(() -> validator.validate("jdbc:mysql://10.0.0.5:3307/order_db"));
        assertDoesNotThrow(() -> validator.validate(
                "jdbc:mysql://db.example.com:3306/sales?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai"));
        assertDoesNotThrow(() -> validator.validate("jdbc:mysql://[::1]:3306/sales"));
        assertDoesNotThrow(() -> validator.validate("jdbc:mysql://[fd00:0:0:0:0:0:0:1]/sales"));
    }

    @Test
    void validateShouldRejectNonMysqlUrl() {
        TenantJdbcUrlValidator validator = createValidator(List.of());

        assertEquals(
                ErrorCode.CONFIG_INVALID,
                assertThrows(BizException.class, () -> validator.validate("jdbc:postgresql://db:5432/sales")).getErrorCode()
        );
        assertEquals(
                ErrorCode.CONFIG_INVALID,
                assertThrows(BizException.class, () -> validator.validate("http://169.254.169.254/latest")).getErrorCode()
        );
        assertEquals(
                ErrorCode.CONFIG_INVALID,
                assertThrows(BizException.class, () -> validator.validate(" ")).getErrorCode()
        );
    }

    @Test
    void validateShouldRejectCredentialInUrl() {
        TenantJdbcUrlValidator validator = createValidator(List.of());

        assertThrows(BizException.class, () -> validator.validate("jdbc:mysql://root:pwd@db.example.com:3306/sales"));
        assertThrows(BizException.class, () -> validator.validate("jdbc:mysql://db.example.com:3306/sales?password=123"));
        assertThrows(BizException.class, () -> validator.validate("jdbc:mysql://db.example.com:3306/sales;user=root"));
    }

    @Test
    void validateShouldRejectDangerousJdbcProperties() {
        TenantJdbcUrlValidator validator = createValidator(List.of());

        assertThrows(BizException.class,
                () -> validator.validate("jdbc:mysql://db:3306/sales?allowLoadLocalInfile=true"));
        assertThrows(BizException.class,
                () -> validator.validate("jdbc:mysql://db:3306/sales?autoDeserialize=true"));
        assertThrows(BizException.class,
                () -> validator.validate("jdbc:mysql://db:3306/sales?socketFactory=com.example.Evil"));
        assertThrows(BizException.class,
                () -> validator.validate("jdbc:mysql://db:3306/sales?allowMultiQueries=true"));
        assertThrows(BizException.class,
                () -> validator.validate("jdbc:mysql://db:3306/sales?statementInterceptors=com.example.Evil"));
        assertThrows(BizException.class,
                () -> validator.validate("jdbc:mysql://db:3306/sales?queryInterceptors=com.example.Evil"));
        assertThrows(BizException.class,
                () -> validator.validate("jdbc:mysql://db:3306/sales?exceptionInterceptors=com.example.Evil"));
        assertThrows(BizException.class,
                () -> validator.validate("jdbc:mysql://db:3306/sales?logger=com.example.Evil"));
        assertThrows(BizException.class,
                () -> validator.validate("jdbc:mysql://db:3306/sales?detectCustomCollations=true"));
        assertThrows(BizException.class,
                () -> validator.validate("jdbc:mysql://db:3306/sales?socksProxyHost=169.254.169.254"));
        assertThrows(BizException.class,
                () -> validator.validate("jdbc:mysql://db:3306/sales?dnsSrv=true"));
        assertThrows(BizException.class,
                () -> validator.validate("jdbc:mysql://db:3306/sales?serverRSAPublicKeyFile=/etc/passwd"));
    }

    @Test
    void validateShouldRejectNonStandardIntegerOctalHexIpAndMetadataHost() {
        TenantJdbcUrlValidator validator = createValidator(List.of());

        // 2852039166 = 169.254.169.254
        assertThrows(BizException.class, () -> validator.validate("jdbc:mysql://2852039166:3306/sales"));
        assertThrows(BizException.class, () -> validator.validate("jdbc:mysql://0xa9fea9fe:3306/sales"));
        assertThrows(BizException.class, () -> validator.validate("jdbc:mysql://0251.0376.0251.0376:3306/sales"));
        assertThrows(BizException.class, () -> validator.validate("jdbc:mysql://169.254.43518:3306/sales"));
        assertThrows(BizException.class, () -> validator.validate("jdbc:mysql://metadata.google.internal:3306/sales"));

        // 域名解析落地到链路本地元数据地址时必须拦截
        LingSqlProperties properties = new LingSqlProperties();
        TenantJdbcUrlValidator resolvingValidator = new TenantJdbcUrlValidator(properties) {
            @Override
            protected java.net.InetAddress[] resolveAllAddresses(String hostname) throws java.net.UnknownHostException {
                if ("evil-metadata.example.com".equals(hostname)) {
                    return new java.net.InetAddress[]{java.net.InetAddress.getByName("169.254.169.254")};
                }
                throw new java.net.UnknownHostException(hostname);
            }
        };
        assertThrows(BizException.class, () -> resolvingValidator.validate("jdbc:mysql://evil-metadata.example.com:3306/sales"));
    }

    @Test
    void validateShouldRejectLinkLocalAndUnspecifiedAddress() {
        TenantJdbcUrlValidator validator = createValidator(List.of());

        assertThrows(BizException.class, () -> validator.validate("jdbc:mysql://169.254.169.254:3306/sales"));
        assertThrows(BizException.class, () -> validator.validate("jdbc:mysql://0.0.0.0:3306/sales"));
        assertThrows(BizException.class, () -> validator.validate("jdbc:mysql://[fe80::1]:3306/sales"));
        assertThrows(BizException.class, () -> validator.validate("jdbc:mysql://[::]:3306/sales"));
    }

    @Test
    void validateShouldRejectMalformedHostOrPort() {
        TenantJdbcUrlValidator validator = createValidator(List.of());

        assertThrows(BizException.class, () -> validator.validate("jdbc:mysql://db example.com:3306/sales"));
        assertThrows(BizException.class, () -> validator.validate("jdbc:mysql://db.example.com:0/sales"));
        assertThrows(BizException.class, () -> validator.validate("jdbc:mysql://db.example.com:70000/sales"));
        assertThrows(BizException.class, () -> validator.validate("jdbc:mysql://db.example.com:abc/sales"));
        assertThrows(BizException.class, () -> validator.validate("jdbc:mysql://a:b:c/sales"));
        assertThrows(BizException.class, () -> validator.validate("jdbc:mysql://[::1:3306/sales"));
        assertThrows(BizException.class, () -> validator.validate("jdbc:mysql://999.1.1.1:3306/sales"));
    }

    @Test
    void validateShouldRejectOverlongHostInput() {
        TenantJdbcUrlValidator validator = createValidator(List.of());

        String longHostname = "a.".repeat(200) + "a";
        assertThrows(BizException.class, () -> validator.validate("jdbc:mysql://" + longHostname + ":3306/sales"));
        assertThrows(BizException.class, () -> validator.validate("jdbc:mysql://[" + ":".repeat(80) + "]:3306/sales"));
    }

    @Test
    void validateShouldEnforceHostAllowlistWhenConfigured() {
        TenantJdbcUrlValidator validator = createValidator(List.of("db.example.com", "*.corp.internal"));

        assertDoesNotThrow(() -> validator.validate("jdbc:mysql://db.example.com:3306/sales"));
        assertDoesNotThrow(() -> validator.validate("jdbc:mysql://mysql01.corp.internal:3306/sales"));
        assertThrows(BizException.class, () -> validator.validate("jdbc:mysql://other.example.com:3306/sales"));
        assertThrows(BizException.class, () -> validator.validate("jdbc:mysql://corp.internal:3306/sales"));
    }

    @Test
    void resolveDriverClassShouldFailClosedOnUnknownClass() {
        TenantJdbcUrlValidator validator = createValidator(List.of());

        assertEquals(TenantJdbcUrlValidator.DEFAULT_DRIVER_CLASS, validator.resolveDriverClass(null));
        assertEquals(TenantJdbcUrlValidator.DEFAULT_DRIVER_CLASS, validator.resolveDriverClass(" "));
        assertEquals(
                TenantJdbcUrlValidator.DEFAULT_DRIVER_CLASS,
                validator.resolveDriverClass("com.mysql.cj.jdbc.Driver")
        );
        assertThrows(BizException.class, () -> validator.resolveDriverClass("com.mysql.jdbc.Driver"));
        assertThrows(BizException.class, () -> validator.resolveDriverClass("javax.naming.InitialContext"));
    }

    private TenantJdbcUrlValidator createValidator(List<String> hostAllowlist) {
        LingSqlProperties properties = new LingSqlProperties();
        properties.getDatasource().setHostAllowlist(new ArrayList<>(hostAllowlist));
        return new TenantJdbcUrlValidator(properties);
    }
}
