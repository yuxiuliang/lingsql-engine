package com.lingsql.security;

import com.lingsql.common.exception.BizException;
import com.lingsql.common.exception.ErrorCode;
import com.lingsql.config.LingSqlProperties;
import com.lingsql.datasource.model.TenantDbConfig;
import com.lingsql.metadata.service.MetadataExtService;
import com.lingsql.rbac.model.DataScopeRule;
import com.lingsql.rbac.model.RbacDataScopeType;
import com.lingsql.rbac.security.RbacUserSession;
import net.sf.jsqlparser.expression.NullValue;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.statement.select.PlainSelect;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;

/**
 * SQL 改写器与安全校验器的安全加固回归测试：
 * 覆盖 OR 优先级逃逸、子查询/派生表/CTE 递归隔离、NOT IN/越权编码、同名别名绕过与 HAVING/JOIN ON 扫描。
 */
class SqlSecurityHardeningTest {

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    private SqlRewriter newRewriter() {
        LingSqlProperties properties = new LingSqlProperties();
        properties.getSecurity().setDefaultLimit(100);
        MetadataExtService metadataExtService = Mockito.mock(MetadataExtService.class);
        Mockito.when(metadataExtService.resolveIsolationField(anyString(), anyString()))
                .thenReturn(Optional.empty());
        return new SqlRewriter(properties, metadataExtService);
    }

    private SqlSecurityChecker newChecker() {
        LingSqlProperties properties = new LingSqlProperties();
        properties.getSecurity().setDefaultLimit(100);
        MetadataExtService metadataExtService = Mockito.mock(MetadataExtService.class);
        Mockito.when(metadataExtService.resolveIsolationField(anyString(), anyString()))
                .thenReturn(Optional.empty());
        return new SqlSecurityChecker(properties, metadataExtService);
    }

    private TenantDbConfig logicalConfig(String whiteTables, String whiteColumns, String sensitiveColumns) {
        TenantDbConfig config = new TenantDbConfig();
        config.setTenantId("TENANT_A");
        config.setIsolationMode("LOGICAL");
        config.setLogicColumn("tenant_id");
        config.setWhiteListTables(whiteTables);
        config.setWhiteListColumns(whiteColumns);
        config.setSensitiveColumns(sensitiveColumns);
        return config;
    }

    @Test
    void rewriterShouldParenthesizeOrWhereAndPassChecker() {
        SqlRewriter rewriter = newRewriter();
        SqlSecurityChecker checker = newChecker();
        TenantDbConfig config = logicalConfig("orders", "order_id,status", "");

        String rewritten = rewriter.rewrite(
                "SELECT order_id FROM orders WHERE status = 'PAID' OR status = 'SHIPPED'",
                config,
                "TENANT_A"
        );

        assertTrue(rewritten.contains("(status = 'PAID' OR status = 'SHIPPED') AND (orders.tenant_id = 'TENANT_A')"),
                "含 OR 的 WHERE 必须整体加括号再与租户条件合取，实际: " + rewritten);
        assertDoesNotThrow(() -> checker.check(rewritten, config, "TENANT_A"));
    }

    @Test
    void rewriterShouldParenthesizeCustomDataScopeContainingOr() {
        SqlRewriter rewriter = newRewriter();
        SqlSecurityChecker checker = newChecker();
        TenantDbConfig config = logicalConfig("orders", "order_id,status", "");

        DataScopeRule customRule = new DataScopeRule();
        customRule.setScopeType(RbacDataScopeType.CUSTOM);
        customRule.setScopeRule("status = 'PAID' OR status = 'SHIPPED'");
        RbacUserSession session = new RbacUserSession();
        session.setUserId(1L);
        session.setDataScope(customRule);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(session, "token", List.of()));

        String rewritten = rewriter.rewrite("SELECT order_id FROM orders", config, "TENANT_A");

        assertTrue(rewritten.contains("(orders.tenant_id = 'TENANT_A') AND (status = 'PAID' OR status = 'SHIPPED')"),
                "CUSTOM 数据权限中的 OR 必须加括号，防止破坏租户隔离，实际: " + rewritten);
        assertDoesNotThrow(() -> checker.check(rewritten, config, "TENANT_A"));
    }

    @Test
    void checkerShouldRejectUnparenthesizedOrTenantBypass() {
        SqlSecurityChecker checker = newChecker();
        TenantDbConfig config = logicalConfig("orders", "order_id,status", "");

        BizException ex1 = assertThrows(BizException.class, () -> checker.check(
                "SELECT order_id FROM orders WHERE status = 'PAID' OR status = 'SHIPPED' AND orders.tenant_id = 'TENANT_A' LIMIT 10",
                config,
                "TENANT_A"
        ));
        assertEquals(ErrorCode.SECURITY_TENANT_SCOPE_BLOCKED, ex1.getErrorCode());

        BizException ex2 = assertThrows(BizException.class, () -> checker.check(
                "SELECT order_id FROM orders WHERE 1 = 1 OR orders.tenant_id = 'TENANT_A' LIMIT 10",
                config,
                "TENANT_A"
        ));
        assertEquals(ErrorCode.SECURITY_TENANT_SCOPE_BLOCKED, ex2.getErrorCode());

        BizException ex3 = assertThrows(BizException.class, () -> checker.check(
                "SELECT order_id FROM orders WHERE NOT (orders.tenant_id = 'TENANT_A') LIMIT 10",
                config,
                "TENANT_A"
        ));
        assertEquals(ErrorCode.SECURITY_TENANT_SCOPE_BLOCKED, ex3.getErrorCode());
    }

    @Test
    void candidateCheckerShouldRejectOrWrappedTenantCondition() {
        SqlSecurityChecker checker = newChecker();
        TenantDbConfig config = logicalConfig("orders", "order_id", "");

        BizException ex = assertThrows(BizException.class, () -> checker.checkCandidate(
                "SELECT order_id FROM orders WHERE 1 = 1 OR tenant_id = 'TENANT_A'",
                config,
                "TENANT_A"
        ));
        assertEquals(ErrorCode.SECURITY_TENANT_SCOPE_BLOCKED, ex.getErrorCode());
    }

    @Test
    void rewriterAndCheckerShouldEnforceIsolationRecursivelyInExistsDerivedTableAndCte() {
        SqlRewriter rewriter = newRewriter();
        SqlSecurityChecker checker = newChecker();
        TenantDbConfig config = logicalConfig("orders,customers", "order_id,customer_id,id,amount", "");

        // 1. EXISTS 子查询
        String existsRewritten = rewriter.rewrite(
                "SELECT o.order_id FROM orders o WHERE EXISTS (SELECT 1 FROM customers c WHERE c.id = o.customer_id)",
                config,
                "TENANT_A"
        );
        assertTrue(existsRewritten.contains("c.tenant_id = 'TENANT_A'"), "EXISTS 子查询必须注入租户条件: " + existsRewritten);
        assertTrue(existsRewritten.contains("o.tenant_id = 'TENANT_A'"), "外层查询必须注入租户条件: " + existsRewritten);
        assertDoesNotThrow(() -> checker.check(existsRewritten, config, "TENANT_A"));

        // 未隔离的 EXISTS 子查询必须被拦截
        BizException unguardedExists = assertThrows(BizException.class, () -> checker.check(
                "SELECT o.order_id FROM orders o WHERE o.tenant_id = 'TENANT_A' AND EXISTS (SELECT 1 FROM customers c WHERE c.id = o.customer_id) LIMIT 10",
                config,
                "TENANT_A"
        ));
        assertEquals(ErrorCode.SECURITY_TENANT_SCOPE_BLOCKED, unguardedExists.getErrorCode());

        // 2. FROM 派生表
        String derivedRewritten = rewriter.rewrite(
                "SELECT sub.order_id FROM (SELECT o.order_id FROM orders o WHERE o.amount > 10) sub",
                config,
                "TENANT_A"
        );
        assertTrue(derivedRewritten.contains("o.tenant_id = 'TENANT_A'"), "派生表内必须注入租户条件: " + derivedRewritten);
        assertDoesNotThrow(() -> checker.check(derivedRewritten, config, "TENANT_A"));

        BizException unguardedDerived = assertThrows(BizException.class, () -> checker.check(
                "SELECT sub.order_id FROM (SELECT o.order_id FROM orders o) sub LIMIT 10",
                config,
                "TENANT_A"
        ));
        assertEquals(ErrorCode.SECURITY_TENANT_SCOPE_BLOCKED, unguardedDerived.getErrorCode());

        // 3. WITH CTE
        String cteRewritten = rewriter.rewrite(
                "WITH high_orders AS (SELECT o.order_id FROM orders o WHERE o.amount > 100) SELECT order_id FROM high_orders",
                config,
                "TENANT_A"
        );
        assertTrue(cteRewritten.contains("o.tenant_id = 'TENANT_A'"), "CTE 内物理表必须注入租户条件: " + cteRewritten);
        assertDoesNotThrow(() -> checker.check(cteRewritten, config, "TENANT_A"));

        BizException unguardedCte = assertThrows(BizException.class, () -> checker.check(
                "WITH high_orders AS (SELECT o.order_id FROM orders o) SELECT order_id FROM high_orders LIMIT 10",
                config,
                "TENANT_A"
        ));
        assertEquals(ErrorCode.SECURITY_TENANT_SCOPE_BLOCKED, unguardedCte.getErrorCode());
    }

    @Test
    void rewriterAndCheckerShouldRejectUnionInSubqueryOrCte() {
        SqlRewriter rewriter = newRewriter();
        SqlSecurityChecker checker = newChecker();
        TenantDbConfig config = logicalConfig("orders", "order_id", "");

        String unionSubquery = "SELECT sub.order_id FROM (SELECT order_id FROM orders UNION SELECT order_id FROM orders) sub LIMIT 10";
        assertThrows(BizException.class, () -> rewriter.rewrite(unionSubquery, config, "TENANT_A"));
        assertThrows(BizException.class, () -> checker.check(unionSubquery, config, "TENANT_A"));
    }

    @Test
    void checkerShouldRejectOrgScopeBypassViaNotInOrExtraOrgCodeOrOrBranch() {
        SqlSecurityChecker checker = newChecker();
        TenantDbConfig config = logicalConfig("orders", "order_id,org_code", "");
        config.setIsolationMode("PHYSICAL");

        DataScopeRule rule = new DataScopeRule();
        rule.setScopeType(RbacDataScopeType.ORG);
        rule.setScopeColumn("org_code");
        RbacUserSession session = new RbacUserSession();
        session.setUserId(1L);
        session.setDataScope(rule);
        session.setMemberOrgUnitCodes(List.of("ORG_A", "ORG_B"));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(session, "token", List.of()));

        assertThrows(BizException.class, () -> checker.check(
                "SELECT order_id FROM orders WHERE org_code NOT IN ('ORG_A', 'ORG_B') LIMIT 10", config, "TENANT_A"));
        assertThrows(BizException.class, () -> checker.check(
                "SELECT order_id FROM orders WHERE org_code IN ('ORG_A', 'EVIL_ORG') LIMIT 10", config, "TENANT_A"));
        assertThrows(BizException.class, () -> checker.check(
                "SELECT order_id FROM orders WHERE 1 = 1 OR org_code IN ('ORG_A', 'ORG_B') LIMIT 10", config, "TENANT_A"));
        assertDoesNotThrow(() -> checker.check(
                "SELECT order_id FROM orders WHERE org_code IN ('ORG_A', 'ORG_B') LIMIT 10", config, "TENANT_A"));
    }

    @Test
    void checkerShouldRejectSameNameAliasBypassAndScanHavingAndJoinOn() {
        SqlSecurityChecker checker = newChecker();
        TenantDbConfig config = logicalConfig("orders,users", "order_id,uid,id", "password,phone");

        // 1. SELECT 同名别名绕过字段白名单
        BizException ex1 = assertThrows(BizException.class, () -> checker.check(
                "SELECT o.secret_col AS secret_col FROM orders o WHERE o.tenant_id = 'TENANT_A' LIMIT 10",
                config,
                "TENANT_A"
        ));
        assertEquals(ErrorCode.SECURITY_ALLOWLIST_BLOCKED, ex1.getErrorCode());

        // 2. SELECT 1 AS password + WHERE 盲注敏感字段
        BizException ex2 = assertThrows(BizException.class, () -> checker.check(
                "SELECT 1 AS password FROM orders o WHERE o.password LIKE 'a%' AND o.tenant_id = 'TENANT_A' LIMIT 10",
                config,
                "TENANT_A"
        ));
        assertEquals(ErrorCode.SECURITY_ALLOWLIST_BLOCKED, ex2.getErrorCode());

        // 3. ORDER BY 带表限定符指向敏感列不得按别名豁免
        BizException ex3 = assertThrows(BizException.class, () -> checker.check(
                "SELECT o.order_id AS phone FROM orders o WHERE o.tenant_id = 'TENANT_A' ORDER BY o.phone DESC LIMIT 10",
                config,
                "TENANT_A"
        ));
        assertEquals(ErrorCode.SECURITY_ALLOWLIST_BLOCKED, ex3.getErrorCode());

        // 4. HAVING 引用敏感/非白名单列
        BizException ex4 = assertThrows(BizException.class, () -> checker.check(
                "SELECT o.order_id FROM orders o WHERE o.tenant_id = 'TENANT_A' GROUP BY o.order_id HAVING o.phone > '0' LIMIT 10",
                config,
                "TENANT_A"
        ));
        assertEquals(ErrorCode.SECURITY_ALLOWLIST_BLOCKED, ex4.getErrorCode());

        // 5. JOIN ON 引用敏感列
        BizException ex5 = assertThrows(BizException.class, () -> checker.check(
                "SELECT o.order_id FROM orders o JOIN users u ON o.uid = u.id AND u.password = 'x' "
                        + "WHERE o.tenant_id = 'TENANT_A' AND u.tenant_id = 'TENANT_A' LIMIT 10",
                config,
                "TENANT_A"
        ));
        assertEquals(ErrorCode.SECURITY_ALLOWLIST_BLOCKED, ex5.getErrorCode());

        // 6. 合法 ORDER BY 非限定别名仍应放行
        assertDoesNotThrow(() -> checker.check(
                "SELECT o.order_id AS 订单号 FROM orders o WHERE o.tenant_id = 'TENANT_A' ORDER BY 订单号 DESC LIMIT 10",
                config,
                "TENANT_A"
        ));
    }

    @Test
    void rewriterShouldMaskBacktickQuotedSensitiveColumn() throws Exception {
        SqlRewriter rewriter = newRewriter();
        SqlSecurityChecker checker = newChecker();
        TenantDbConfig config = logicalConfig("orders", "", "password");
        config.setIsolationMode("PHYSICAL");

        String rewritten = rewriter.rewrite("SELECT `password`, order_id FROM orders LIMIT 10", config, "TENANT_A");
        PlainSelect parsed = (PlainSelect) CCJSqlParserUtil.parse(rewritten);
        assertTrue(parsed.getSelectItems().get(0).getExpression() instanceof NullValue,
                "反引号敏感字段必须被 AST 脱敏为 NullValue: " + rewritten);
        assertDoesNotThrow(() -> checker.check(rewritten, config, "TENANT_A"));
    }
}
