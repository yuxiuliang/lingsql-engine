package com.lingsql.agent.orchestration.sql;

import com.lingsql.common.exception.BizException;
import com.lingsql.common.exception.ErrorCode;
import com.lingsql.context.SessionInfo;
import com.lingsql.context.TenantContext;
import com.lingsql.datasource.model.TenantDbConfig;
import com.lingsql.security.SqlRewriter;
import com.lingsql.security.SqlSecurityChecker;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Map;

/**
 * 不可拆分的 SQL 安全查询模块。
 *
 * <p>候选 SQL 必须在本模块内依次完成租户改写、安全校验和 JDBC 查询。调用方不能获得绕过审计的 JDBC 接缝。</p>
 *
 * @author 余炘洋
 * @date 2026-08-15
 */
@Service
public class SqlGuardedQueryExecutor {

    private final SqlRewriter sqlRewriter;
    private final SqlSecurityChecker sqlSecurityChecker;

    private final JdbcTemplate jdbcTemplate;

    /**
     * 创建不可绕过的 SQL 安全查询模块，并显式绑定租户业务数据源。
     *
     * @param sqlRewriter SQL 改写器
     * @param sqlSecurityChecker SQL 安全检查器
     * @param jdbcTemplate 租户业务库 JDBC 模板
     * @author 余炘洋
     * @date 2026-08-15
     */
    public SqlGuardedQueryExecutor(
            SqlRewriter sqlRewriter,
            SqlSecurityChecker sqlSecurityChecker,
            @Qualifier("businessJdbcTemplate") JdbcTemplate jdbcTemplate
    ) {
        this.sqlRewriter = sqlRewriter;
        this.sqlSecurityChecker = sqlSecurityChecker;
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 执行安全查询。
     *
     * @param candidateSql 候选 SQL
     * @param config 租户数据源配置
     * @param tenantId 租户标识
     * @return 受控查询结果
     * @author 余炘洋
     * @date 2026-08-15
     */
    public GuardedQueryResult execute(CandidateSql candidateSql, TenantDbConfig config, String tenantId) {
        return execute(candidateSql, config, tenantId, GuardedQueryEventSink.NO_OP);
    }

    /**
     * 执行安全查询并按事实时序发送阶段事件。
     *
     * <p>JDBC 执行前强制将 {@link TenantContext} 绑定至参数 {@code tenantId} 并隔离用户/会话上下文，
     * 避免审批续跑或后台任务因线程上下文缺失/错位而路由至系统控制库或其他租户库，执行后精确还原原上下文。</p>
     *
     * @param candidateSql 候选 SQL
     * @param config 租户数据源配置
     * @param tenantId 租户标识
     * @param eventSink 阶段事件接收器
     * @return 受控查询结果
     * @author 余炘洋
     * @date 2026-08-15
     */
    public GuardedQueryResult execute(
            CandidateSql candidateSql,
            TenantDbConfig config,
            String tenantId,
            GuardedQueryEventSink eventSink
    ) {
        long auditStart = System.currentTimeMillis();
        ApprovedSql approvedSql;
        String normalizedTenantId = tenantId == null ? null : tenantId.trim();
        try {
            if (!StringUtils.hasText(normalizedTenantId)) {
                throw new BizException(ErrorCode.SECURITY_TENANT_SCOPE_BLOCKED, "安全查询必须显式携带租户标识");
            }
            sqlSecurityChecker.checkCandidate(candidateSql.value(), config, normalizedTenantId);
            String rewrittenSql = sqlRewriter.rewrite(candidateSql.value(), config, normalizedTenantId);
            sqlSecurityChecker.check(rewrittenSql, config, normalizedTenantId);
            approvedSql = new ApprovedSql(rewrittenSql);
        } catch (Exception exception) {
            throw new GuardedQueryException(
                    GuardedQueryStage.AUDIT,
                    candidateSql.value(),
                    System.currentTimeMillis() - auditStart,
                    exception
            );
        }
        long auditDurationMs = System.currentTimeMillis() - auditStart;
        GuardedQueryEventSink sink = eventSink == null ? GuardedQueryEventSink.NO_OP : eventSink;
        sink.onAuditApproved(approvedSql.value(), auditDurationMs);
        sink.onQueryStarted(approvedSql.value());
        long queryStart = System.currentTimeMillis();
        SessionInfo previousSession = TenantContext.getSessionInfo();
        String previousConversationId = TenantContext.getConversationId();
        TenantContext.clear();
        TenantContext.setSessionInfo(new SessionInfo(normalizedTenantId, null));
        try {
            List<Map<String, Object>> data = jdbcTemplate.queryForList(approvedSql.value());
            return new GuardedQueryResult(
                    approvedSql.value(),
                    data,
                    auditDurationMs,
                    System.currentTimeMillis() - queryStart
            );
        } catch (Exception exception) {
            throw new GuardedQueryException(
                    GuardedQueryStage.QUERY,
                    approvedSql.value(),
                    auditDurationMs,
                    exception
            );
        } finally {
            restoreTenantContext(previousSession, previousConversationId);
        }
    }

    /**
     * 精确还原执行前的线程上下文，防止跨请求或异步线程泄漏租户/会话信息。
     *
     * @param previousSession 原会话信息
     * @param previousConversationId 原对话标识
     */
    private void restoreTenantContext(SessionInfo previousSession, String previousConversationId) {
        TenantContext.clear();
        if (previousSession != null) {
            TenantContext.setSessionInfo(previousSession);
        }
        if (StringUtils.hasText(previousConversationId)) {
            TenantContext.setConversationId(previousConversationId);
        }
    }
}
