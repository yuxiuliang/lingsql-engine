package com.lingsql.security;

import com.lingsql.common.exception.BizException;
import com.lingsql.common.exception.ErrorCode;
import com.lingsql.config.LingSqlProperties;
import com.lingsql.datasource.model.TenantDbConfig;
import com.lingsql.metadata.service.MetadataExtService;
import com.lingsql.rbac.model.DataScopeRule;
import com.lingsql.rbac.model.RbacDataScopeType;
import com.lingsql.rbac.security.RbacSecurityUtils;
import com.lingsql.rbac.security.RbacUserSession;
import lombok.RequiredArgsConstructor;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.StringValue;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.relational.EqualsTo;
import net.sf.jsqlparser.expression.operators.relational.ExpressionList;
import net.sf.jsqlparser.expression.operators.relational.InExpression;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.select.AllColumns;
import net.sf.jsqlparser.statement.select.AllTableColumns;
import net.sf.jsqlparser.statement.select.FromItem;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.ParenthesedFromItem;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SelectItem;
import net.sf.jsqlparser.statement.select.WithItem;
import net.sf.jsqlparser.util.TablesNamesFinder;
import net.sf.jsqlparser.util.deparser.ExpressionDeParser;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * SQL 安全校验器，负责白名单、逻辑租户隔离、数据权限与敏感字段的 AST 级强校验。
 *
 * @author 余炘洋
 * @date 2026-01-22
 */
@Component
@RequiredArgsConstructor
public class SqlSecurityChecker {

    private final LingSqlProperties properties;
    private final MetadataExtService metadataExtService;

    /**
     * 在任何自动改写前校验模型生成的候选 SQL。
     *
     * <p>该阶段用于保留原始安全意图：写操作、越权租户条件和白名单访问不能被后续改写掩盖。
     * 缺少租户条件本身不在此处拒绝，由改写器统一补齐后再执行完整校验。</p>
     *
     * @param sql      候选 SQL
     * @param config   租户数据源配置
     * @param tenantId 当前租户标识
     * @author 余炘洋
     * @date 2026-08-15
     */
    public void checkCandidate(String sql, TenantDbConfig config, String tenantId) {
        try {
            Statement statement = CCJSqlParserUtil.parse(sql);
            if (!(statement instanceof Select select)) {
                throw new BizException(ErrorCode.SECURITY_WRITE_BLOCKED, "安全警告：禁止执行非查询类 SQL 语句！");
            }
            validateTables(statement, config);
            validateSelectRecursive(select, config, tenantId, Set.of(), true, true);
        } catch (BizException ex) {
            throw ex;
        } catch (Exception exception) {
            throw new BizException(ErrorCode.SQL_INVALID, "SQL 解析失败或包含非法指令: " + exception.getMessage(), exception);
        }
    }

    /**
     * 校验改写后的 SQL 是否完全满足所有安全不变量。
     *
     * @param sql      SQL 文本
     * @param config   租户配置
     * @param tenantId 当前租户ID
     * @author 余炘洋
     * @date 2026-01-22
     */
    public void check(String sql, TenantDbConfig config, String tenantId) {
        try {
            Statement statement = CCJSqlParserUtil.parse(sql);
            if (!(statement instanceof Select select)) {
                throw new BizException(ErrorCode.SECURITY_WRITE_BLOCKED, "安全警告：禁止执行非查询类 SQL 语句！");
            }
            validateTables(statement, config);
            validateSelectRecursive(select, config, tenantId, Set.of(), true, false);
        } catch (BizException ex) {
            throw ex;
        } catch (Exception e) {
            throw new BizException(ErrorCode.SQL_INVALID, "SQL 解析失败或包含非法指令: " + e.getMessage(), e);
        }
    }

    /**
     * 递归校验 SELECT 节点（含 WITH CTE、派生表与嵌套子查询），对未知/集合操作节点失败关闭。
     */
    private void validateSelectRecursive(
            Select select,
            TenantDbConfig config,
            String tenantId,
            Set<String> outerCteNames,
            boolean topLevel,
            boolean candidateStage
    ) {
        if (select == null) {
            throw new BizException(ErrorCode.SQL_INVALID, "安全警告：仅支持单条 SELECT 查询");
        }
        Set<String> localCteNames = new HashSet<>(outerCteNames);
        if (select.getWithItemsList() != null) {
            for (WithItem<?> withItem : select.getWithItemsList()) {
                if (withItem == null || !(withItem.getStatement() instanceof ParenthesedSelect cteSelect)) {
                    throw new BizException(ErrorCode.SQL_INVALID, "安全警告：仅支持单条 SELECT 查询");
                }
                validateSelectRecursive(cteSelect, config, tenantId, localCteNames, false, candidateStage);
                if (withItem.getAlias() != null && StringUtils.hasText(withItem.getAlias().getName())) {
                    localCteNames.add(stripIdentifier(withItem.getAlias().getName()));
                }
            }
        }
        if (select instanceof ParenthesedSelect parenthesedSelect) {
            validateSelectRecursive(parenthesedSelect.getSelect(), config, tenantId, localCteNames, topLevel, candidateStage);
            return;
        }
        if (!(select instanceof PlainSelect plainSelect)) {
            throw new BizException(ErrorCode.SQL_INVALID, "安全警告：仅支持单条 SELECT 查询");
        }

        if (topLevel && !candidateStage) {
            validateLimit(plainSelect);
        }

        validateNestedSelects(plainSelect, config, tenantId, localCteNames, candidateStage);

        TableRefCollection refCollection = collectTableRefs(plainSelect, localCteNames);
        if (candidateStage) {
            validateCandidateTenantCondition(config, plainSelect, tenantId, refCollection);
        } else {
            validateTenantCondition(config, plainSelect, tenantId, refCollection);
            validateSelfDataScopeCondition(plainSelect.getWhere(), refCollection);
            validateOrgDataScopeCondition(plainSelect.getWhere(), refCollection);
        }
        validateColumns(plainSelect, config, tenantId, refCollection);
    }

    private void validateNestedSelects(
            PlainSelect plainSelect,
            TenantDbConfig config,
            String tenantId,
            Set<String> cteNames,
            boolean candidateStage
    ) {
        validateFromItem(plainSelect.getFromItem(), config, tenantId, cteNames, candidateStage);
        if (plainSelect.getJoins() != null) {
            for (Join join : plainSelect.getJoins()) {
                validateFromItem(join.getRightItem(), config, tenantId, cteNames, candidateStage);
                if (join.getOnExpressions() != null) {
                    for (Expression onExpr : join.getOnExpressions()) {
                        validateSubqueriesInExpression(onExpr, config, tenantId, cteNames, candidateStage);
                    }
                }
            }
        }
        if (plainSelect.getSelectItems() != null) {
            for (SelectItem<?> item : plainSelect.getSelectItems()) {
                validateSubqueriesInExpression(item.getExpression(), config, tenantId, cteNames, candidateStage);
            }
        }
        validateSubqueriesInExpression(plainSelect.getWhere(), config, tenantId, cteNames, candidateStage);
        validateSubqueriesInExpression(plainSelect.getHaving(), config, tenantId, cteNames, candidateStage);
        if (plainSelect.getGroupBy() != null && plainSelect.getGroupBy().getGroupByExpressionList() != null) {
            for (Object exprObj : plainSelect.getGroupBy().getGroupByExpressionList()) {
                if (exprObj instanceof Expression expr) {
                    validateSubqueriesInExpression(expr, config, tenantId, cteNames, candidateStage);
                }
            }
        }
        if (plainSelect.getOrderByElements() != null) {
            plainSelect.getOrderByElements().forEach(element -> {
                if (element.getExpression() != null) {
                    validateSubqueriesInExpression(element.getExpression(), config, tenantId, cteNames, candidateStage);
                }
            });
        }
    }

    private void validateFromItem(
            FromItem fromItem,
            TenantDbConfig config,
            String tenantId,
            Set<String> cteNames,
            boolean candidateStage
    ) {
        if (fromItem == null || fromItem instanceof Table) {
            return;
        }
        if (fromItem instanceof ParenthesedSelect parenthesedSelect) {
            validateSelectRecursive(parenthesedSelect, config, tenantId, cteNames, false, candidateStage);
            return;
        }
        if (fromItem instanceof ParenthesedFromItem parenthesedFromItem) {
            validateFromItem(parenthesedFromItem.getFromItem(), config, tenantId, cteNames, candidateStage);
            if (parenthesedFromItem.getJoins() != null) {
                for (Join join : parenthesedFromItem.getJoins()) {
                    validateFromItem(join.getRightItem(), config, tenantId, cteNames, candidateStage);
                    if (join.getOnExpressions() != null) {
                        for (Expression onExpr : join.getOnExpressions()) {
                            validateSubqueriesInExpression(onExpr, config, tenantId, cteNames, candidateStage);
                        }
                    }
                }
            }
            return;
        }
        throw new BizException(ErrorCode.SQL_INVALID, "安全警告：不支持的查询来源子句");
    }

    private void validateSubqueriesInExpression(
            Expression expression,
            TenantDbConfig config,
            String tenantId,
            Set<String> cteNames,
            boolean candidateStage
    ) {
        if (expression == null) {
            return;
        }
        SubqueryCollector collector = new SubqueryCollector();
        expression.accept(collector);
        for (Select subSelect : collector.getSubSelects()) {
            validateSelectRecursive(subSelect, config, tenantId, cteNames, false, candidateStage);
        }
    }

    /**
     * 校验 LIMIT 合规性。
     *
     * @param plainSelect 查询体
     * @author 余炘洋
     * @date 2026-01-22
     */
    private void validateLimit(PlainSelect plainSelect) {
        if (plainSelect.getLimit() == null || plainSelect.getLimit().getRowCount() == null) {
            throw new BizException(ErrorCode.SQL_INVALID, "安全警告：SQL 必须包含 LIMIT " + properties.getSecurity().getDefaultLimit());
        }
        try {
            long limit = Long.parseLong(plainSelect.getLimit().getRowCount().toString());
            if (limit < 0 || limit > properties.getSecurity().getDefaultLimit()) {
                throw new BizException(ErrorCode.SQL_INVALID, "安全警告：LIMIT 超过允许范围");
            }
        } catch (NumberFormatException ex) {
            throw new BizException(ErrorCode.SQL_INVALID, "安全警告：LIMIT 格式非法");
        }
    }

    /**
     * 校验逻辑隔离条件是否作为顶层 AND 合取项严格生效。
     *
     * @param config        租户配置
     * @param plainSelect   查询体
     * @param tenantId      当前租户ID
     * @param refCollection 物理表引用集合
     * @author 余炘洋
     * @date 2026-01-22
     */
    private void validateTenantCondition(
            TenantDbConfig config,
            PlainSelect plainSelect,
            String tenantId,
            TableRefCollection refCollection
    ) {
        if (config == null || !config.isLogicalIsolation()) {
            return;
        }
        if (!StringUtils.hasText(tenantId)) {
            throw new BizException(ErrorCode.SECURITY_TENANT_SCOPE_BLOCKED, "安全警告：租户上下文缺失");
        }
        List<TableRef> tableRefs = refCollection.tableRefs();
        if (tableRefs.isEmpty() && refCollection.hasDerivedOrCteSource()) {
            return;
        }
        Expression where = plainSelect == null ? null : plainSelect.getWhere();
        if (where == null) {
            throw new BizException(ErrorCode.SECURITY_TENANT_SCOPE_BLOCKED, "安全警告：逻辑隔离模式缺少 tenant 条件");
        }
        if (tableRefs.isEmpty()) {
            String columnName = config.resolveLogicColumn();
            if (!containsTopLevelEqualsCondition(where, columnName, tenantId, null, null, null, true)) {
                throw new BizException(ErrorCode.SECURITY_TENANT_SCOPE_BLOCKED, "安全警告：逻辑隔离模式 tenant 条件不合法");
            }
            return;
        }
        boolean allowUnqualified = tableRefs.size() == 1 && !refCollection.hasDerivedOrCteSource();
        for (TableRef ref : tableRefs) {
            String columnName = metadataExtService.resolveIsolationField(tenantId, ref.tableName())
                    .orElse(config.resolveLogicColumn());
            if (!containsTopLevelEqualsCondition(
                    where, columnName, tenantId, null, ref.qualifier(), ref.tableName(), allowUnqualified)) {
                throw new BizException(ErrorCode.SECURITY_TENANT_SCOPE_BLOCKED,
                        "安全警告：逻辑隔离模式 tenant 条件不合法，表=" + ref.tableName());
            }
        }
    }

    /**
     * 拒绝候选 SQL 中显式声明的越权租户条件。
     *
     * @param config        租户数据源配置
     * @param plainSelect   候选查询
     * @param tenantId      当前租户标识
     * @param refCollection 物理表引用集合
     * @author 余炘洋
     * @date 2026-08-15
     */
    private void validateCandidateTenantCondition(
            TenantDbConfig config,
            PlainSelect plainSelect,
            String tenantId,
            TableRefCollection refCollection
    ) {
        if (config == null || !config.isLogicalIsolation() || plainSelect.getWhere() == null) {
            return;
        }
        if (!StringUtils.hasText(tenantId)) {
            throw new BizException(ErrorCode.SECURITY_TENANT_SCOPE_BLOCKED, "安全警告：租户上下文缺失");
        }
        ColumnCollector collector = new ColumnCollector();
        plainSelect.getWhere().accept(collector);
        List<TableRef> tableRefs = refCollection.tableRefs();
        if (tableRefs.isEmpty()) {
            if (refCollection.hasDerivedOrCteSource()) {
                return;
            }
            rejectMismatchedCandidateTenantCondition(
                    plainSelect.getWhere(),
                    collector.getColumnRefs(),
                    config.resolveLogicColumn(),
                    tenantId,
                    null,
                    null,
                    true
            );
            return;
        }
        boolean allowUnqualified = tableRefs.size() == 1 && !refCollection.hasDerivedOrCteSource();
        for (TableRef ref : tableRefs) {
            String columnName = metadataExtService.resolveIsolationField(tenantId, ref.tableName())
                    .orElse(config.resolveLogicColumn());
            rejectMismatchedCandidateTenantCondition(
                    plainSelect.getWhere(),
                    collector.getColumnRefs(),
                    columnName,
                    tenantId,
                    ref.qualifier(),
                    ref.tableName(),
                    allowUnqualified
            );
        }
    }

    private void rejectMismatchedCandidateTenantCondition(
            Expression where,
            List<ColumnRef> referencedColumns,
            String columnName,
            String tenantId,
            String qualifier,
            String tableName,
            boolean allowUnqualified
    ) {
        String normalizedColumn = normalizeColumnName(columnName);
        if (!StringUtils.hasText(normalizedColumn)) {
            return;
        }
        String normalizedQualifier = normalizeIdentifier(qualifier);
        String normalizedTable = normalizeIdentifier(tableName);
        boolean referencesIsolationColumn = referencedColumns.stream().anyMatch(ref -> {
            if (!normalizedColumn.equals(ref.column())) {
                return false;
            }
            if (ref.table() == null) {
                return allowUnqualified || (!StringUtils.hasText(normalizedQualifier) && !StringUtils.hasText(normalizedTable));
            }
            return (StringUtils.hasText(normalizedQualifier) && normalizedQualifier.equals(ref.table()))
                    || (StringUtils.hasText(normalizedTable) && normalizedTable.equals(ref.table()));
        });
        if (!referencesIsolationColumn) {
            return;
        }
        if (!containsTopLevelEqualsCondition(
                where, columnName, tenantId, null, qualifier, tableName, allowUnqualified)) {
            throw new BizException(
                    ErrorCode.SECURITY_TENANT_SCOPE_BLOCKED,
                    "安全警告：候选 SQL 包含越权租户条件"
            );
        }
    }

    /**
     * 校验 SELF 数据权限条件是否作为顶层 AND 合取项包含当前用户。
     *
     * @param where         WHERE 条件
     * @param refCollection 物理表引用集合
     * @author 余炘洋
     * @date 2026-02-26
     */
    private void validateSelfDataScopeCondition(Expression where, TableRefCollection refCollection) {
        if (refCollection.tableRefs().isEmpty() && refCollection.hasDerivedOrCteSource()) {
            return;
        }
        RbacUserSession session = RbacSecurityUtils.currentSession();
        if (session == null || session.getDataScope() == null) {
            return;
        }
        DataScopeRule rule = session.getDataScope();
        if (!RbacDataScopeType.SELF.equalsIgnoreCase(rule.getScopeType())) {
            return;
        }
        if (session.getUserId() == null || where == null) {
            throw new BizException(ErrorCode.SECURITY_VIOLATION, "安全警告：SELF 数据权限缺少用户条件");
        }
        String scopeColumn = StringUtils.hasText(rule.getScopeColumn()) ? rule.getScopeColumn() : "creator_id";
        if (!containsTopLevelEqualsCondition(where, scopeColumn, null, session.getUserId(), null, null, true)) {
            throw new BizException(ErrorCode.SECURITY_VIOLATION, "安全警告：SELF 数据权限条件不合法");
        }
    }

    /**
     * 校验组织/关系数据权限条件是否作为顶层 AND 合取项严格生效（不允许 OR/NOT IN/越权编码）。
     *
     * @param where         WHERE 条件
     * @param refCollection 物理表引用集合
     * @author 余炘洋
     * @date 2026-04-11
     */
    private void validateOrgDataScopeCondition(Expression where, TableRefCollection refCollection) {
        if (refCollection.tableRefs().isEmpty() && refCollection.hasDerivedOrCteSource()) {
            return;
        }
        RbacUserSession session = RbacSecurityUtils.currentSession();
        if (session == null || session.getDataScope() == null) {
            return;
        }
        DataScopeRule rule = session.getDataScope();
        String scopeType = rule.getScopeType();
        if (!RbacDataScopeType.ORG.equalsIgnoreCase(scopeType)
                && !RbacDataScopeType.ORG_SUBTREE.equalsIgnoreCase(scopeType)
                && !RbacDataScopeType.RELATION.equalsIgnoreCase(scopeType)
                && !RbacDataScopeType.RELATION_SUBTREE.equalsIgnoreCase(scopeType)) {
            return;
        }
        String scopeColumn = StringUtils.hasText(rule.getScopeColumn()) ? rule.getScopeColumn() : "org_code";
        List<String> allowedCodes;
        if (RbacDataScopeType.RELATION.equalsIgnoreCase(scopeType)
                || RbacDataScopeType.RELATION_SUBTREE.equalsIgnoreCase(scopeType)) {
            allowedCodes = resolveRelationScopedOrgCodes(session, scopeType, rule.getRelationTypes());
        } else {
            allowedCodes = RbacDataScopeType.ORG_SUBTREE.equalsIgnoreCase(scopeType)
                    ? resolveDirectOrgSubtreeCodes(session)
                    : resolveDirectOrgCodes(session);
        }
        if (where == null || allowedCodes == null || allowedCodes.isEmpty()) {
            throw new BizException(ErrorCode.SECURITY_VIOLATION, "安全警告：组织数据权限缺少组织条件");
        }
        if (!containsTopLevelInCondition(where, scopeColumn, allowedCodes)) {
            throw new BizException(ErrorCode.SECURITY_VIOLATION, "安全警告：组织数据权限条件不合法");
        }
    }

    private List<String> resolveDirectOrgCodes(RbacUserSession session) {
        if (session == null) {
            return List.of();
        }
        if (session.getMemberOrgUnitCodes() != null && !session.getMemberOrgUnitCodes().isEmpty()) {
            return session.getMemberOrgUnitCodes();
        }
        return session.getOrgUnitCodes();
    }

    private List<String> resolveDirectOrgSubtreeCodes(RbacUserSession session) {
        if (session == null) {
            return List.of();
        }
        if (session.getMemberOrgSubtreeCodes() != null && !session.getMemberOrgSubtreeCodes().isEmpty()) {
            return session.getMemberOrgSubtreeCodes();
        }
        return session.getOrgSubtreeCodes();
    }

    private List<String> resolveRelationScopedOrgCodes(RbacUserSession session, String scopeType, List<String> relationTypes) {
        if (session == null || relationTypes == null || relationTypes.isEmpty()) {
            return List.of();
        }
        Map<String, List<String>> scopeMapping = RbacDataScopeType.RELATION_SUBTREE.equalsIgnoreCase(scopeType)
                ? session.getRelationScopes()
                : session.getRelationDirectScopes();
        if (scopeMapping == null || scopeMapping.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> codes = new LinkedHashSet<>();
        for (String relationType : relationTypes) {
            if (!StringUtils.hasText(relationType)) {
                continue;
            }
            List<String> matchedCodes = scopeMapping.get(relationType.trim().toUpperCase(Locale.ROOT));
            if (matchedCodes != null) {
                codes.addAll(matchedCodes);
            }
        }
        return codes.stream()
                .filter(StringUtils::hasText)
                .map(String::trim)
                .distinct()
                .toList();
    }

    /**
     * 校验表白名单（剥离反引号/引号但保留跨库 schema 前缀，防止跨库绕过）。
     *
     * @param statement 解析后的语句
     * @param config    租户配置
     * @author 余炘洋
     * @date 2026-01-22
     */
    private void validateTables(Statement statement, TenantDbConfig config) {
        if (config == null) {
            return;
        }
        Set<String> allowed = parseCsv(config.getWhiteListTables());
        if (allowed.isEmpty()) {
            return;
        }
        TablesNamesFinder finder = new TablesNamesFinder();
        Set<String> tables = finder.getTables(statement);
        for (String table : tables) {
            String normalizedTable = normalizeQualifiedIdentifier(table);
            if (!allowed.contains(normalizedTable)) {
                throw new BizException(ErrorCode.SECURITY_ALLOWLIST_BLOCKED, "安全警告：访问未授权表 " + table);
            }
        }
    }

    /**
     * 校验字段白名单与敏感字段：
     * SELECT/WHERE/HAVING/JOIN ON 中的列绝不因同名别名豁免；
     * 仅对 ORDER BY / GROUP BY 中未带表前缀的 SELECT 别名放行。
     *
     * @param plainSelect   查询体
     * @param config        租户配置
     * @param tenantId      租户标识
     * @param refCollection 物理表引用集合
     * @author 余炘洋
     * @date 2026-01-22
     */
    private void validateColumns(
            PlainSelect plainSelect,
            TenantDbConfig config,
            String tenantId,
            TableRefCollection refCollection
    ) {
        if (config == null) {
            return;
        }
        Set<String> whiteColumns = parseCsv(config.getWhiteListColumns());
        Set<String> sensitiveColumns = parseCsv(config.getSensitiveColumns());

        Set<String> aliases = new HashSet<>();
        if (plainSelect.getSelectItems() != null) {
            for (SelectItem<?> item : plainSelect.getSelectItems()) {
                if (item.getAlias() != null && StringUtils.hasText(item.getAlias().getName())) {
                    aliases.add(stripIdentifier(item.getAlias().getName()));
                }
            }
        }

        ColumnCollector strictCollector = new ColumnCollector();
        if (plainSelect.getSelectItems() != null) {
            for (SelectItem<?> item : plainSelect.getSelectItems()) {
                Expression expression = item.getExpression();
                if (expression instanceof AllColumns || expression instanceof AllTableColumns) {
                    if (!sensitiveColumns.isEmpty()) {
                        throw new BizException(ErrorCode.SECURITY_ALLOWLIST_BLOCKED, "安全警告：禁止使用 * 查询敏感字段");
                    }
                    if (!whiteColumns.isEmpty()) {
                        throw new BizException(ErrorCode.SECURITY_ALLOWLIST_BLOCKED, "安全警告：字段白名单开启时禁止使用 *");
                    }
                    continue;
                }
                if (expression != null) {
                    expression.accept(strictCollector);
                }
            }
        }
        if (plainSelect.getWhere() != null) {
            plainSelect.getWhere().accept(strictCollector);
        }
        if (plainSelect.getHaving() != null) {
            plainSelect.getHaving().accept(strictCollector);
        }
        collectFromItemJoinColumns(plainSelect.getFromItem(), strictCollector);
        collectJoinColumns(plainSelect.getJoins(), strictCollector);

        ColumnCollector aliasAwareCollector = new ColumnCollector();
        if (plainSelect.getGroupBy() != null && plainSelect.getGroupBy().getGroupByExpressionList() != null) {
            for (Object exprObj : plainSelect.getGroupBy().getGroupByExpressionList()) {
                if (exprObj instanceof Expression expr) {
                    expr.accept(aliasAwareCollector);
                }
            }
        }
        if (plainSelect.getOrderByElements() != null) {
            plainSelect.getOrderByElements().forEach(element -> {
                if (element.getExpression() != null) {
                    element.getExpression().accept(aliasAwareCollector);
                }
            });
        }

        Set<String> isolationColumns = resolveEffectiveIsolationColumns(config, tenantId, refCollection);
        checkCollectedColumns(strictCollector.getColumnRefs(), whiteColumns, sensitiveColumns, isolationColumns, Set.of());
        checkCollectedColumns(aliasAwareCollector.getColumnRefs(), whiteColumns, sensitiveColumns, isolationColumns, aliases);
    }

    private void collectFromItemJoinColumns(FromItem fromItem, ColumnCollector collector) {
        if (fromItem instanceof ParenthesedFromItem parenthesedFromItem) {
            collectFromItemJoinColumns(parenthesedFromItem.getFromItem(), collector);
            collectJoinColumns(parenthesedFromItem.getJoins(), collector);
        }
    }

    private void collectJoinColumns(List<Join> joins, ColumnCollector collector) {
        if (joins == null) {
            return;
        }
        for (Join join : joins) {
            collectFromItemJoinColumns(join.getRightItem(), collector);
            if (join.getOnExpressions() != null) {
                for (Expression onExpr : join.getOnExpressions()) {
                    if (onExpr != null) {
                        onExpr.accept(collector);
                    }
                }
            }
            if (join.getUsingColumns() != null) {
                for (Column usingColumn : join.getUsingColumns()) {
                    if (usingColumn != null) {
                        usingColumn.accept(collector);
                    }
                }
            }
        }
    }

    private Set<String> resolveEffectiveIsolationColumns(
            TenantDbConfig config,
            String tenantId,
            TableRefCollection refCollection
    ) {
        Set<String> columns = new HashSet<>();
        if (config == null || !config.isLogicalIsolation()) {
            return columns;
        }
        String defaultLogic = config.resolveLogicColumn();
        if (StringUtils.hasText(defaultLogic)) {
            columns.add(normalizeColumnName(defaultLogic));
        }
        if (StringUtils.hasText(tenantId) && refCollection != null) {
            for (TableRef ref : refCollection.tableRefs()) {
                metadataExtService.resolveIsolationField(tenantId, ref.tableName())
                        .filter(StringUtils::hasText)
                        .map(this::normalizeColumnName)
                        .ifPresent(columns::add);
            }
        }
        return columns;
    }

    private void checkCollectedColumns(
            List<ColumnRef> columnRefs,
            Set<String> whiteColumns,
            Set<String> sensitiveColumns,
            Set<String> isolationColumns,
            Set<String> exemptUnqualifiedAliases
    ) {
        for (ColumnRef ref : columnRefs) {
            String simpleColumn = ref.column();
            String qualifiedColumn = ref.qualified();
            if (isolationColumns.contains(simpleColumn)) {
                continue;
            }
            if (ref.table() == null && exemptUnqualifiedAliases.contains(simpleColumn)) {
                continue;
            }
            if (!whiteColumns.isEmpty()
                    && !whiteColumns.contains(qualifiedColumn)
                    && !whiteColumns.contains(simpleColumn)) {
                throw new BizException(ErrorCode.SECURITY_ALLOWLIST_BLOCKED, "安全警告：字段未在白名单内 " + qualifiedColumn);
            }
            if (sensitiveColumns.contains(qualifiedColumn) || sensitiveColumns.contains(simpleColumn)) {
                throw new BizException(ErrorCode.SECURITY_ALLOWLIST_BLOCKED, "安全警告：访问敏感字段 " + qualifiedColumn);
            }
        }
    }

    /**
     * 解析逗号分隔字符串为集合。
     *
     * @param text 原始文本
     * @return 集合
     * @author 余炘洋
     * @date 2026-01-22
     */
    private Set<String> parseCsv(String text) {
        Set<String> set = new HashSet<>();
        if (!StringUtils.hasText(text)) {
            return set;
        }
        String[] items = text.split(",");
        for (String item : items) {
            String value = normalizeQualifiedIdentifier(item);
            if (!value.isEmpty()) {
                set.add(value);
            }
        }
        return set;
    }

    /**
     * 提取 WHERE 顶层 AND 合取项（仅穿透 Parenthesis 与 AndExpression，绝不穿透 OR/NOT/子查询）。
     */
    private List<Expression> extractTopLevelConjuncts(Expression where) {
        List<Expression> conjuncts = new ArrayList<>();
        collectTopLevelConjuncts(where, conjuncts);
        return conjuncts;
    }

    private void collectTopLevelConjuncts(Expression expression, List<Expression> conjuncts) {
        if (expression == null) {
            return;
        }
        if (expression instanceof ParenthesedExpressionList<?> list && list.size() == 1) {
            collectTopLevelConjuncts(list.get(0), conjuncts);
            return;
        }
        if (expression instanceof AndExpression andExpression) {
            collectTopLevelConjuncts(andExpression.getLeftExpression(), conjuncts);
            collectTopLevelConjuncts(andExpression.getRightExpression(), conjuncts);
            return;
        }
        conjuncts.add(expression);
    }

    /**
     * 仅基于 AST 顶层 AND 合取项判断是否存在指定字段与目标值的等值条件（无宽松文本兜底）。
     */
    private boolean containsTopLevelEqualsCondition(
            Expression where,
            String columnName,
            String expectedText,
            Long expectedLong,
            String expectedQualifier,
            String expectedTableName,
            boolean allowUnqualified
    ) {
        if (where == null || !StringUtils.hasText(columnName)) {
            return false;
        }
        EqualsConditionVisitor visitor = new EqualsConditionVisitor(
                columnName,
                expectedText,
                expectedLong,
                expectedQualifier,
                expectedTableName,
                allowUnqualified
        );
        for (Expression conjunct : extractTopLevelConjuncts(where)) {
            if (conjunct instanceof EqualsTo) {
                conjunct.accept(visitor);
                if (visitor.isFound()) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 仅基于 AST 顶层 AND 合取项校验组织数据权限 IN / 等值条件，拒绝 NOT IN、OR 逃逸与任何越权编码。
     */
    private boolean containsTopLevelInCondition(Expression where, String columnName, List<String> allowedCodes) {
        if (where == null || !StringUtils.hasText(columnName) || allowedCodes == null || allowedCodes.isEmpty()) {
            return false;
        }
        String normalizedColumn = normalizeColumnName(columnName);
        Set<String> allowedUpper = new HashSet<>();
        for (String code : allowedCodes) {
            if (StringUtils.hasText(code)) {
                allowedUpper.add(code.trim().toUpperCase(Locale.ROOT));
            }
        }
        if (allowedUpper.isEmpty()) {
            return false;
        }
        for (Expression conjunct : extractTopLevelConjuncts(where)) {
            if (conjunct instanceof InExpression inExpression && matchesTopLevelIn(inExpression, normalizedColumn, allowedUpper)) {
                return true;
            }
            if (conjunct instanceof EqualsTo equalsTo && matchesTopLevelEqualsInAllowed(equalsTo, normalizedColumn, allowedUpper)) {
                return true;
            }
        }
        return false;
    }

    private boolean matchesTopLevelIn(InExpression inExpression, String normalizedColumn, Set<String> allowedUpper) {
        if (inExpression.isNot()) {
            return false;
        }
        Expression left = unwrapSingleParenthesis(inExpression.getLeftExpression());
        if (!(left instanceof Column column) || !normalizedColumn.equals(normalizeColumnName(column.getColumnName()))) {
            return false;
        }
        Expression right = inExpression.getRightExpression();
        if (!(right instanceof ExpressionList<?> list) || list.isEmpty()) {
            return false;
        }
        for (Expression item : list) {
            Expression unwrapped = unwrapSingleParenthesis(item);
            if (!(unwrapped instanceof StringValue stringValue) || !StringUtils.hasText(stringValue.getValue())) {
                return false;
            }
            if (!allowedUpper.contains(stringValue.getValue().trim().toUpperCase(Locale.ROOT))) {
                return false;
            }
        }
        return true;
    }

    private boolean matchesTopLevelEqualsInAllowed(EqualsTo equalsTo, String normalizedColumn, Set<String> allowedUpper) {
        return matchesColumnAllowedValue(equalsTo.getLeftExpression(), equalsTo.getRightExpression(), normalizedColumn, allowedUpper)
                || matchesColumnAllowedValue(equalsTo.getRightExpression(), equalsTo.getLeftExpression(), normalizedColumn, allowedUpper);
    }

    private boolean matchesColumnAllowedValue(
            Expression colExpr,
            Expression valExpr,
            String normalizedColumn,
            Set<String> allowedUpper
    ) {
        Expression unwrappedCol = unwrapSingleParenthesis(colExpr);
        Expression unwrappedVal = unwrapSingleParenthesis(valExpr);
        if (!(unwrappedCol instanceof Column column) || !normalizedColumn.equals(normalizeColumnName(column.getColumnName()))) {
            return false;
        }
        if (!(unwrappedVal instanceof StringValue stringValue) || !StringUtils.hasText(stringValue.getValue())) {
            return false;
        }
        return allowedUpper.contains(stringValue.getValue().trim().toUpperCase(Locale.ROOT));
    }

    private Expression unwrapSingleParenthesis(Expression expression) {
        Expression current = expression;
        while (current instanceof ParenthesedExpressionList<?> list && list.size() == 1) {
            current = list.get(0);
        }
        return current;
    }

    private String normalizeColumnName(String columnName) {
        if (!StringUtils.hasText(columnName)) {
            return "";
        }
        String normalized = stripIdentifier(columnName);
        int dotIndex = normalized.lastIndexOf('.');
        if (dotIndex > -1 && dotIndex < normalized.length() - 1) {
            normalized = normalized.substring(dotIndex + 1);
        }
        return normalized;
    }

    private String normalizeIdentifier(String identifier) {
        if (!StringUtils.hasText(identifier)) {
            return null;
        }
        return stripIdentifier(identifier);
    }

    private static String normalizeQualifiedIdentifier(String raw) {
        if (!StringUtils.hasText(raw)) {
            return "";
        }
        String[] parts = raw.trim().split("\\.");
        List<String> cleaned = new ArrayList<>(parts.length);
        for (String part : parts) {
            String stripped = stripIdentifier(part);
            if (!stripped.isEmpty()) {
                cleaned.add(stripped);
            }
        }
        return String.join(".", cleaned);
    }

    private static String stripIdentifier(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.replace("`", "").replace("\"", "").replace("[", "").replace("]", "").trim().toLowerCase(Locale.ROOT);
    }

    private TableRefCollection collectTableRefs(PlainSelect plainSelect, Set<String> cteNames) {
        List<TableRef> refs = new ArrayList<>();
        boolean[] hasDerivedOrCte = {false};
        if (plainSelect != null) {
            collectTableRef(plainSelect.getFromItem(), refs, cteNames, hasDerivedOrCte);
            if (plainSelect.getJoins() != null) {
                plainSelect.getJoins().forEach(join ->
                        collectTableRef(join.getRightItem(), refs, cteNames, hasDerivedOrCte));
            }
        }
        return new TableRefCollection(refs, hasDerivedOrCte[0]);
    }

    private void collectTableRef(
            FromItem fromItem,
            List<TableRef> refs,
            Set<String> cteNames,
            boolean[] hasDerivedOrCte
    ) {
        if (fromItem == null) {
            return;
        }
        if (fromItem instanceof ParenthesedSelect) {
            hasDerivedOrCte[0] = true;
            return;
        }
        if (fromItem instanceof ParenthesedFromItem parenthesedFromItem) {
            collectTableRef(parenthesedFromItem.getFromItem(), refs, cteNames, hasDerivedOrCte);
            if (parenthesedFromItem.getJoins() != null) {
                parenthesedFromItem.getJoins().forEach(join ->
                        collectTableRef(join.getRightItem(), refs, cteNames, hasDerivedOrCte));
            }
            return;
        }
        if (!(fromItem instanceof Table table)) {
            return;
        }
        String rawTableName = table.getName();
        if (!StringUtils.hasText(rawTableName)) {
            return;
        }
        String cleanTableName = stripIdentifier(rawTableName);
        if (table.getSchemaName() == null && cteNames.contains(cleanTableName)) {
            hasDerivedOrCte[0] = true;
            return;
        }
        String qualifier = table.getAlias() != null && StringUtils.hasText(table.getAlias().getName())
                ? table.getAlias().getName()
                : rawTableName;
        refs.add(new TableRef(cleanTableName, qualifier));
    }

    /**
     * 表达式内子查询收集器（不向下递归子查询自身，交由递归校验器分别校验每层作用域）。
     */
    private static class SubqueryCollector extends ExpressionDeParser {
        private final List<Select> subSelects = new ArrayList<>();

        @Override
        public void visit(ParenthesedSelect select) {
            if (select != null) {
                subSelects.add(select);
            }
        }

        @Override
        public <S> StringBuilder visit(ParenthesedSelect select, S context) {
            if (select != null) {
                subSelects.add(select);
            }
            return getBuilder();
        }

        @Override
        public void visit(Select select) {
            if (select != null) {
                subSelects.add(select);
            }
        }

        @Override
        public <S> StringBuilder visit(Select select, S context) {
            if (select != null) {
                subSelects.add(select);
            }
            return getBuilder();
        }

        private List<Select> getSubSelects() {
            return subSelects;
        }
    }

    /**
     * 当前查询体列收集访问器（跳过嵌套子查询节点，避免内层列与外层别名互相污染）。
     *
     * @author 余炘洋
     * @date 2026-01-22
     */
    private static class ColumnCollector extends ExpressionDeParser {
        private final List<ColumnRef> columnRefs = new ArrayList<>();

        @Override
        public void visit(Column column) {
            collect(column);
            super.visit(column);
        }

        @Override
        public <S> StringBuilder visit(Column column, S context) {
            collect(column);
            return super.visit(column, context);
        }

        @Override
        public void visit(ParenthesedSelect select) {
            // 子查询由外层递归校验其独立作用域
        }

        @Override
        public <S> StringBuilder visit(ParenthesedSelect select, S context) {
            return getBuilder();
        }

        @Override
        public void visit(Select select) {
            // 子查询由外层递归校验其独立作用域
        }

        @Override
        public <S> StringBuilder visit(Select select, S context) {
            return getBuilder();
        }

        private void collect(Column column) {
            if (column.getColumnName() != null) {
                String plain = stripIdentifier(column.getColumnName());
                String table = column.getTable() != null && StringUtils.hasText(column.getTable().getName())
                        ? stripIdentifier(column.getTable().getName())
                        : null;
                columnRefs.add(new ColumnRef(table, plain));
            }
        }

        @Override
        public void visit(ExpressionList<?> expressionList) {
            for (Expression expression : expressionList) {
                expression.accept(this);
            }
        }

        public List<ColumnRef> getColumnRefs() {
            return columnRefs;
        }
    }

    /**
     * 等值条件 AST 检测访问器（完整适配 JSqlParser 5.x 双参 visit 分发）。
     *
     * @author 余炘洋
     * @date 2026-02-26
     */
    private class EqualsConditionVisitor extends ExpressionDeParser {
        private final String columnName;
        private final String expectedText;
        private final Long expectedLong;
        private final String expectedQualifier;
        private final String expectedTableName;
        private final boolean allowUnqualified;
        private boolean found = false;

        private EqualsConditionVisitor(
                String columnName,
                String expectedText,
                Long expectedLong,
                String expectedQualifier,
                String expectedTableName,
                boolean allowUnqualified
        ) {
            this.columnName = normalizeColumnName(columnName);
            this.expectedText = expectedText;
            this.expectedLong = expectedLong;
            this.expectedQualifier = normalizeIdentifier(expectedQualifier);
            this.expectedTableName = normalizeIdentifier(expectedTableName);
            this.allowUnqualified = allowUnqualified;
        }

        @Override
        public void visit(EqualsTo equalsTo) {
            checkEquals(equalsTo);
        }

        @Override
        public <S> StringBuilder visit(EqualsTo equalsTo, S context) {
            checkEquals(equalsTo);
            return getBuilder();
        }

        private void checkEquals(EqualsTo equalsTo) {
            if (equalsTo == null || found) {
                return;
            }
            if (matches(equalsTo.getLeftExpression(), equalsTo.getRightExpression())
                    || matches(equalsTo.getRightExpression(), equalsTo.getLeftExpression())) {
                found = true;
            }
        }

        private boolean matches(Expression columnExpr, Expression valueExpr) {
            Expression unwrappedCol = unwrapSingleParenthesis(columnExpr);
            Expression unwrappedVal = unwrapSingleParenthesis(valueExpr);
            if (!(unwrappedCol instanceof Column column) || column.getColumnName() == null) {
                return false;
            }
            String actualColumn = normalizeColumnName(column.getColumnName());
            if (!actualColumn.equals(columnName)) {
                return false;
            }
            if (!matchesTable(column)) {
                return false;
            }
            if (expectedText != null) {
                return matchesTextValue(unwrappedVal, expectedText);
            }
            if (expectedLong != null) {
                return matchesLongValue(unwrappedVal, expectedLong);
            }
            return false;
        }

        private boolean matchesTextValue(Expression valueExpr, String expected) {
            if (valueExpr == null) {
                return false;
            }
            if (valueExpr instanceof StringValue stringValue) {
                return expected.equals(stringValue.getValue());
            }
            if (valueExpr instanceof LongValue longValue) {
                return expected.equals(String.valueOf(longValue.getValue()));
            }
            return false;
        }

        private boolean matchesTable(Column column) {
            if (!StringUtils.hasText(expectedQualifier) && !StringUtils.hasText(expectedTableName)) {
                return true;
            }
            String actualTable = column.getTable() == null ? null : normalizeIdentifier(column.getTable().getName());
            if (!StringUtils.hasText(actualTable)) {
                return allowUnqualified;
            }
            if (StringUtils.hasText(expectedQualifier) && expectedQualifier.equals(actualTable)) {
                return true;
            }
            return StringUtils.hasText(expectedTableName) && expectedTableName.equals(actualTable);
        }

        private boolean matchesLongValue(Expression valueExpr, Long expected) {
            if (valueExpr == null || expected == null) {
                return false;
            }
            if (valueExpr instanceof LongValue longValue) {
                return longValue.getValue() == expected.longValue();
            }
            if (valueExpr instanceof StringValue stringValue) {
                try {
                    return Long.parseLong(stringValue.getValue()) == expected.longValue();
                } catch (NumberFormatException ex) {
                    return false;
                }
            }
            return false;
        }

        private boolean isFound() {
            return found;
        }
    }

    private record ColumnRef(String table, String column) {
        private String qualified() {
            return table == null ? column : (table + "." + column);
        }
    }

    private record TableRef(String tableName, String qualifier) {
    }

    private record TableRefCollection(List<TableRef> tableRefs, boolean hasDerivedOrCteSource) {
    }
}
