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
import lombok.extern.slf4j.Slf4j;
import net.sf.jsqlparser.expression.Alias;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.NullValue;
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
import net.sf.jsqlparser.statement.select.Limit;
import net.sf.jsqlparser.statement.select.ParenthesedFromItem;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SelectItem;
import net.sf.jsqlparser.statement.select.WithItem;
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
 * SQL 强制改写器：注入 LIMIT、逻辑租户隔离、敏感字段脱敏与数据权限条件。
 *
 * @author 余炘洋
 * @date 2026-01-22
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SqlRewriter {

    private final LingSqlProperties properties;
    private final MetadataExtService metadataExtService;

    /**
     * 强制改写 SQL，包含 LIMIT、逻辑隔离条件、敏感字段脱敏与数据权限（递归覆盖子查询/派生表/CTE）。
     *
     * @param sql      原始 SQL
     * @param config   租户配置
     * @param tenantId 租户标识
     * @return 改写后的 SQL
     * @author 余炘洋
     * @date 2026-01-22
     */
    public String rewrite(String sql, TenantDbConfig config, String tenantId) {
        try {
            Statement statement = CCJSqlParserUtil.parse(sql);
            if (!(statement instanceof Select select)) {
                throw new BizException(ErrorCode.SECURITY_WRITE_BLOCKED, "仅支持单条 SELECT 查询");
            }
            rewriteSelect(select, config, tenantId, Set.of(), true);
            return select.toString();
        } catch (BizException ex) {
            throw ex;
        } catch (Exception e) {
            log.warn("SQL 改写失败: {}", e.getMessage(), e);
            throw new BizException(ErrorCode.SQL_INVALID, "SQL 改写失败", e);
        }
    }

    /**
     * 递归改写 SELECT 节点（含 WITH CTE、派生表与嵌套子查询）。
     *
     * @param select        查询节点
     * @param config        租户配置
     * @param tenantId      租户标识
     * @param outerCteNames 外层已声明的 CTE 名称集合
     * @param topLevel      是否顶层查询（仅顶层强制注入 LIMIT）
     */
    private void rewriteSelect(
            Select select,
            TenantDbConfig config,
            String tenantId,
            Set<String> outerCteNames,
            boolean topLevel
    ) {
        if (select == null) {
            throw new BizException(ErrorCode.SECURITY_WRITE_BLOCKED, "仅支持单条 SELECT 查询");
        }
        Set<String> localCteNames = new HashSet<>(outerCteNames);
        if (select.getWithItemsList() != null) {
            for (WithItem<?> withItem : select.getWithItemsList()) {
                if (withItem == null || !(withItem.getStatement() instanceof ParenthesedSelect cteSelect)) {
                    throw new BizException(ErrorCode.SECURITY_WRITE_BLOCKED, "仅支持单条 SELECT 查询");
                }
                rewriteSelect(cteSelect, config, tenantId, localCteNames, false);
                if (withItem.getAlias() != null && StringUtils.hasText(withItem.getAlias().getName())) {
                    localCteNames.add(stripIdentifier(withItem.getAlias().getName()));
                }
            }
        }
        if (select instanceof ParenthesedSelect parenthesedSelect) {
            rewriteSelect(parenthesedSelect.getSelect(), config, tenantId, localCteNames, topLevel);
            return;
        }
        if (!(select instanceof PlainSelect plainSelect)) {
            throw new BizException(ErrorCode.SECURITY_WRITE_BLOCKED, "仅支持单条 SELECT 查询");
        }

        if (topLevel) {
            injectLimit(plainSelect);
        }

        rewriteNestedSelects(plainSelect, config, tenantId, localCteNames);

        TableRefCollection refCollection = collectTableRefs(plainSelect, localCteNames);
        if (config != null && config.isLogicalIsolation()) {
            injectTenantConditions(plainSelect, config, tenantId, refCollection);
        }
        maskSensitiveColumns(plainSelect, config);
        injectDataScope(plainSelect, refCollection);
    }

    /**
     * 递归改写当前查询体中的 FROM/JOIN 派生表与表达式子查询（WHERE/HAVING/SELECT/JOIN ON）。
     *
     * @param plainSelect 当前查询体
     * @param config      租户配置
     * @param tenantId    租户标识
     * @param cteNames    可见 CTE 名称集合
     */
    private void rewriteNestedSelects(
            PlainSelect plainSelect,
            TenantDbConfig config,
            String tenantId,
            Set<String> cteNames
    ) {
        rewriteFromItem(plainSelect.getFromItem(), config, tenantId, cteNames);
        if (plainSelect.getJoins() != null) {
            for (Join join : plainSelect.getJoins()) {
                rewriteFromItem(join.getRightItem(), config, tenantId, cteNames);
                if (join.getOnExpressions() != null) {
                    for (Expression onExpr : join.getOnExpressions()) {
                        rewriteSubqueriesInExpression(onExpr, config, tenantId, cteNames);
                    }
                }
            }
        }
        if (plainSelect.getSelectItems() != null) {
            for (SelectItem<?> item : plainSelect.getSelectItems()) {
                rewriteSubqueriesInExpression(item.getExpression(), config, tenantId, cteNames);
            }
        }
        rewriteSubqueriesInExpression(plainSelect.getWhere(), config, tenantId, cteNames);
        rewriteSubqueriesInExpression(plainSelect.getHaving(), config, tenantId, cteNames);
        if (plainSelect.getGroupBy() != null && plainSelect.getGroupBy().getGroupByExpressionList() != null) {
            for (Object exprObj : plainSelect.getGroupBy().getGroupByExpressionList()) {
                if (exprObj instanceof Expression expr) {
                    rewriteSubqueriesInExpression(expr, config, tenantId, cteNames);
                }
            }
        }
        if (plainSelect.getOrderByElements() != null) {
            plainSelect.getOrderByElements().forEach(element -> {
                if (element.getExpression() != null) {
                    rewriteSubqueriesInExpression(element.getExpression(), config, tenantId, cteNames);
                }
            });
        }
    }

    private void rewriteFromItem(
            FromItem fromItem,
            TenantDbConfig config,
            String tenantId,
            Set<String> cteNames
    ) {
        if (fromItem == null || fromItem instanceof Table) {
            return;
        }
        if (fromItem instanceof ParenthesedSelect parenthesedSelect) {
            rewriteSelect(parenthesedSelect, config, tenantId, cteNames, false);
            return;
        }
        if (fromItem instanceof ParenthesedFromItem parenthesedFromItem) {
            rewriteFromItem(parenthesedFromItem.getFromItem(), config, tenantId, cteNames);
            if (parenthesedFromItem.getJoins() != null) {
                for (Join join : parenthesedFromItem.getJoins()) {
                    rewriteFromItem(join.getRightItem(), config, tenantId, cteNames);
                    if (join.getOnExpressions() != null) {
                        for (Expression onExpr : join.getOnExpressions()) {
                            rewriteSubqueriesInExpression(onExpr, config, tenantId, cteNames);
                        }
                    }
                }
            }
            return;
        }
        throw new BizException(ErrorCode.SQL_INVALID, "安全警告：不支持的查询来源子句");
    }

    private void rewriteSubqueriesInExpression(
            Expression expression,
            TenantDbConfig config,
            String tenantId,
            Set<String> cteNames
    ) {
        if (expression == null) {
            return;
        }
        SubqueryCollector collector = new SubqueryCollector();
        expression.accept(collector);
        for (Select subSelect : collector.getSubSelects()) {
            rewriteSelect(subSelect, config, tenantId, cteNames, false);
        }
    }

    /**
     * 注入 LIMIT 限制。
     *
     * @param plainSelect 解析后的查询体
     * @author 余炘洋
     * @date 2026-01-22
     */
    private void injectLimit(PlainSelect plainSelect) {
        int limitValue = properties.getSecurity().getDefaultLimit();
        Limit limit = plainSelect.getLimit();
        if (limit == null) {
            limit = new Limit();
            limit.setRowCount(new LongValue(limitValue));
            plainSelect.setLimit(limit);
            return;
        }
        if (limit.getRowCount() != null) {
            try {
                long current = Long.parseLong(limit.getRowCount().toString());
                if (current > limitValue || current < 0) {
                    limit.setRowCount(new LongValue(limitValue));
                }
            } catch (NumberFormatException ex) {
                limit.setRowCount(new LongValue(limitValue));
            }
        }
    }

    /**
     * 注入租户隔离条件（主表与 JOIN 表均强制追加）。
     *
     * @param plainSelect   查询体
     * @param config        租户配置
     * @param tenantId      租户标识
     * @param refCollection 物理表引用集合
     * @author 余炘洋
     * @date 2026-02-28
     */
    private void injectTenantConditions(
            PlainSelect plainSelect,
            TenantDbConfig config,
            String tenantId,
            TableRefCollection refCollection
    ) {
        if (!StringUtils.hasText(tenantId)) {
            return;
        }
        List<TableRef> tableRefs = refCollection.tableRefs();
        if (tableRefs.isEmpty()) {
            if (refCollection.hasDerivedOrCteSource()) {
                return;
            }
            String defaultColumn = config.resolveLogicColumn();
            if (!StringUtils.hasText(defaultColumn)) {
                return;
            }
            injectEqualsCondition(plainSelect, buildColumn(plainSelect, defaultColumn), new StringValue(tenantId));
            return;
        }
        for (TableRef tableRef : tableRefs) {
            String isolationColumn = metadataExtService
                    .resolveIsolationField(tenantId, tableRef.tableName())
                    .orElse(config.resolveLogicColumn());
            if (!StringUtils.hasText(isolationColumn)) {
                continue;
            }
            Column column = new Column(isolationColumn);
            if (StringUtils.hasText(tableRef.qualifier())) {
                column.setTable(new Table(tableRef.qualifier()));
            }
            injectEqualsCondition(plainSelect, column, new StringValue(tenantId));
        }
    }

    /**
     * 收集当前查询体的物理主表与 JOIN 表引用（排除 CTE 别名）。
     *
     * @param plainSelect 查询体
     * @param cteNames    可见 CTE 名称集合
     * @return 表引用集合与派生/CTE 标记
     * @author 余炘洋
     * @date 2026-02-28
     */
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

    /**
     * 收集单个表引用。
     *
     * @param fromItem        FROM/JOIN 项
     * @param refs            引用列表
     * @param cteNames        CTE 名称集合
     * @param hasDerivedOrCte 是否包含派生表或 CTE 来源
     * @author 余炘洋
     * @date 2026-02-28
     */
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
     * 构建带别名的列。
     *
     * @param plainSelect 查询体
     * @param columnName  字段名
     * @return 列对象
     * @author 余炘洋
     * @date 2026-01-23
     */
    private Column buildColumn(PlainSelect plainSelect, String columnName) {
        Column column = new Column(columnName);
        if (plainSelect.getFromItem() instanceof Table table) {
            if (table.getAlias() != null && table.getAlias().getName() != null) {
                column.setTable(new Table(table.getAlias().getName()));
            }
        }
        return column;
    }

    /**
     * 注入数据权限条件。
     *
     * @param plainSelect   查询体
     * @param refCollection 物理表引用集合
     * @author 余炘洋
     * @date 2026-01-23
     */
    private void injectDataScope(PlainSelect plainSelect, TableRefCollection refCollection) {
        if (refCollection.tableRefs().isEmpty() && refCollection.hasDerivedOrCteSource()) {
            return;
        }
        RbacUserSession session = RbacSecurityUtils.currentSession();
        if (session == null || session.getDataScope() == null) {
            return;
        }
        DataScopeRule rule = session.getDataScope();
        String scopeType = rule.getScopeType();
        if (scopeType == null) {
            return;
        }
        String normalized = scopeType.toUpperCase();
        if (RbacDataScopeType.ALL.equals(normalized) || RbacDataScopeType.TENANT.equals(normalized)) {
            return;
        }
        if (RbacDataScopeType.ORG.equals(normalized) || RbacDataScopeType.ORG_SUBTREE.equals(normalized)) {
            String columnName = rule.getScopeColumn();
            if (!StringUtils.hasText(columnName)) {
                columnName = "org_code";
            }
            List<String> orgCodes = resolveScopedOrgCodes(session, normalized);
            if (orgCodes.isEmpty()) {
                throw new BizException(ErrorCode.SECURITY_VIOLATION, "数据权限缺少组织归属信息");
            }
            injectInCondition(plainSelect, buildColumn(plainSelect, columnName), orgCodes);
            return;
        }
        if (RbacDataScopeType.RELATION.equals(normalized) || RbacDataScopeType.RELATION_SUBTREE.equals(normalized)) {
            String columnName = rule.getScopeColumn();
            if (!StringUtils.hasText(columnName)) {
                columnName = "org_code";
            }
            List<String> orgCodes = resolveRelationScopedOrgCodes(session, normalized, rule.getRelationTypes());
            if (orgCodes.isEmpty()) {
                throw new BizException(ErrorCode.SECURITY_VIOLATION, "关系型数据权限缺少组织归属信息");
            }
            injectInCondition(plainSelect, buildColumn(plainSelect, columnName), orgCodes);
            return;
        }
        if (RbacDataScopeType.SELF.equals(normalized)) {
            String columnName = rule.getScopeColumn();
            if (columnName == null || columnName.isBlank()) {
                columnName = "creator_id";
            }
            if (session.getUserId() == null) {
                throw new BizException(ErrorCode.SECURITY_VIOLATION, "数据权限缺少用户信息");
            }
            injectEqualsCondition(plainSelect, buildColumn(plainSelect, columnName), new LongValue(String.valueOf(session.getUserId())));
            return;
        }
        if (RbacDataScopeType.CUSTOM.equals(normalized)) {
            if (rule.getScopeRule() == null || rule.getScopeRule().isBlank()) {
                return;
            }
            try {
                Expression custom = CCJSqlParserUtil.parseCondExpression(rule.getScopeRule());
                appendAndCondition(plainSelect, custom);
            } catch (Exception ex) {
                log.warn("数据权限条件解析失败: {}", ex.getMessage(), ex);
                throw new BizException(ErrorCode.DATA_SCOPE_INVALID, "数据权限规则配置错误", ex);
            }
        }
    }

    /**
     * 解析组织范围编码列表。
     *
     * @param session   当前会话
     * @param scopeType 范围类型
     * @return 组织编码列表
     * @author 余炘洋
     * @date 2026-04-11
     */
    private List<String> resolveScopedOrgCodes(RbacUserSession session, String scopeType) {
        if (session == null) {
            return List.of();
        }
        List<String> codes = RbacDataScopeType.ORG_SUBTREE.equalsIgnoreCase(scopeType)
                ? resolveDirectOrgSubtreeCodes(session)
                : resolveDirectOrgCodes(session);
        if (codes == null || codes.isEmpty()) {
            return List.of();
        }
        return codes.stream()
                .filter(StringUtils::hasText)
                .map(String::trim)
                .distinct()
                .toList();
    }

    /**
     * 解析直属组织编码范围。
     *
     * @param session 当前会话
     * @return 直属组织编码
     * @author 余炘洋
     * @date 2026-04-12
     */
    private List<String> resolveDirectOrgCodes(RbacUserSession session) {
        if (session == null) {
            return List.of();
        }
        if (session.getMemberOrgUnitCodes() != null && !session.getMemberOrgUnitCodes().isEmpty()) {
            return session.getMemberOrgUnitCodes();
        }
        return session.getOrgUnitCodes();
    }

    /**
     * 解析直属组织及下级编码范围。
     *
     * @param session 当前会话
     * @return 直属组织及下级编码
     * @author 余炘洋
     * @date 2026-04-12
     */
    private List<String> resolveDirectOrgSubtreeCodes(RbacUserSession session) {
        if (session == null) {
            return List.of();
        }
        if (session.getMemberOrgSubtreeCodes() != null && !session.getMemberOrgSubtreeCodes().isEmpty()) {
            return session.getMemberOrgSubtreeCodes();
        }
        return session.getOrgSubtreeCodes();
    }

    /**
     * 解析关系型数据权限对应的组织范围。
     *
     * @param session       当前会话
     * @param scopeType     范围类型
     * @param relationTypes 关系类型列表
     * @return 组织编码范围
     * @author 余炘洋
     * @date 2026-04-12
     */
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
     * 追加等值条件，两侧强制加括号，防止原 WHERE 或 CUSTOM 中的 OR 优先级逃逸。
     *
     * @param plainSelect 查询体
     * @param left        左表达式
     * @param right       右表达式
     * @author 余炘洋
     * @date 2026-02-26
     */
    private void injectEqualsCondition(PlainSelect plainSelect, Expression left, Expression right) {
        EqualsTo equalsTo = new EqualsTo();
        equalsTo.setLeftExpression(left);
        equalsTo.setRightExpression(right);
        appendAndCondition(plainSelect, equalsTo);
    }

    /**
     * 追加 IN 条件，两侧强制加括号，防止 OR 优先级逃逸。
     *
     * @param plainSelect 查询体
     * @param left        左表达式
     * @param values      右值列表
     * @author 余炘洋
     * @date 2026-04-11
     */
    private void injectInCondition(PlainSelect plainSelect, Expression left, List<String> values) {
        if (plainSelect == null || left == null || values == null || values.isEmpty()) {
            return;
        }
        List<Expression> items = values.stream()
                .filter(StringUtils::hasText)
                .map(StringValue::new)
                .map(Expression.class::cast)
                .toList();
        if (items.isEmpty()) {
            return;
        }
        InExpression inExpression = new InExpression(left, new ExpressionList<>(items));
        appendAndCondition(plainSelect, inExpression);
    }

    /**
     * 以强制括号包裹两侧的合取方式拼接 WHERE 条件，杜绝 OR 运算符优先级绕过。
     *
     * @param plainSelect 查询体
     * @param condition   待追加条件
     */
    private void appendAndCondition(PlainSelect plainSelect, Expression condition) {
        if (plainSelect == null || condition == null) {
            return;
        }
        Expression wrappedCondition = wrapParenthesis(condition);
        Expression where = plainSelect.getWhere();
        if (where == null) {
            plainSelect.setWhere(wrappedCondition);
            return;
        }
        plainSelect.setWhere(new AndExpression(wrapParenthesis(where), wrappedCondition));
    }

    private Expression wrapParenthesis(Expression expression) {
        if (expression instanceof ParenthesedExpressionList<?> list && list.size() == 1) {
            return expression;
        }
        return new ParenthesedExpressionList<>(expression);
    }

    /**
     * 屏蔽敏感字段，替换为 NULL AS 字段名。
     *
     * @param plainSelect 查询体
     * @param config      租户配置
     * @author 余炘洋
     * @date 2026-01-23
     */
    private void maskSensitiveColumns(PlainSelect plainSelect, TenantDbConfig config) {
        if (config == null) {
            return;
        }
        Set<String> sensitiveColumns = parseCsv(config.getSensitiveColumns());
        if (sensitiveColumns.isEmpty()) {
            return;
        }
        if (plainSelect.getSelectItems() == null || plainSelect.getSelectItems().isEmpty()) {
            return;
        }
        List<SelectItem<?>> items = plainSelect.getSelectItems();
        for (int i = 0; i < items.size(); i++) {
            SelectItem<?> item = items.get(i);
            Expression expression = item.getExpression();
            if (expression == null) {
                continue;
            }
            if (expression instanceof AllColumns || expression instanceof AllTableColumns) {
                continue;
            }
            SensitiveColumnVisitor visitor = new SensitiveColumnVisitor(sensitiveColumns);
            expression.accept(visitor);
            if (visitor.isFound()) {
                SelectItem<Expression> maskedItem = new SelectItem<>();
                maskedItem.setExpression(new NullValue());
                if (item.getAlias() == null || !StringUtils.hasText(item.getAlias().getName())) {
                    String aliasName = visitor.getMatchedColumn();
                    if (!StringUtils.hasText(aliasName)) {
                        aliasName = "sensitive_field";
                    }
                    maskedItem.setAlias(new Alias(aliasName, false));
                } else {
                    maskedItem.setAlias(item.getAlias());
                }
                items.set(i, maskedItem);
            }
        }
    }

    /**
     * 解析逗号分隔字符串为集合。
     *
     * @param text 原始文本
     * @return 集合
     * @author 余炘洋
     * @date 2026-01-23
     */
    private Set<String> parseCsv(String text) {
        Set<String> set = new HashSet<>();
        if (!StringUtils.hasText(text)) {
            return set;
        }
        String[] items = text.split(",");
        for (String item : items) {
            String value = item.trim();
            if (!value.isEmpty()) {
                set.add(stripIdentifier(value));
            }
        }
        return set;
    }

    private static String stripIdentifier(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.replace("`", "").replace("\"", "").replace("[", "").replace("]", "").trim().toLowerCase(Locale.ROOT);
    }

    /**
     * 表达式内子查询收集器（不展开子查询内部表达式，交由外层递归改写）。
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
     * 敏感字段检测访问器。
     *
     * @author 余炘洋
     * @date 2026-01-23
     */
    private static class SensitiveColumnVisitor extends ExpressionDeParser {
        private final Set<String> sensitiveColumns;
        private boolean found = false;
        private String matchedColumn;

        private SensitiveColumnVisitor(Set<String> sensitiveColumns) {
            this.sensitiveColumns = sensitiveColumns;
        }

        @Override
        public void visit(Column column) {
            detect(column);
            super.visit(column);
        }

        @Override
        public <S> StringBuilder visit(Column column, S context) {
            detect(column);
            return super.visit(column, context);
        }

        private void detect(Column column) {
            if (column.getColumnName() != null) {
                String columnName = stripIdentifier(column.getColumnName());
                String tableName = column.getTable() != null && StringUtils.hasText(column.getTable().getName())
                        ? stripIdentifier(column.getTable().getName())
                        : null;
                String qualified = tableName == null ? null : (tableName + "." + columnName);
                if (sensitiveColumns.contains(columnName) || (qualified != null && sensitiveColumns.contains(qualified))) {
                    found = true;
                    matchedColumn = column.getColumnName();
                }
            }
        }

        private boolean isFound() {
            return found;
        }

        private String getMatchedColumn() {
            return matchedColumn;
        }
    }

    /**
     * 表引用。
     *
     * @param tableName 规范化后的物理表名
     * @param qualifier SQL 中可见限定名（别名优先）
     * @author 余炘洋
     * @date 2026-02-28
     */
    private record TableRef(String tableName, String qualifier) {
    }

    private record TableRefCollection(List<TableRef> tableRefs, boolean hasDerivedOrCteSource) {
    }
}
