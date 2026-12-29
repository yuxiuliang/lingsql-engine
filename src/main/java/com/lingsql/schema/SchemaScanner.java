package com.lingsql.schema;

import com.lingsql.billing.invocation.PhysicalBillingException;
import com.lingsql.common.exception.BizException;
import com.lingsql.common.exception.ErrorCode;
import com.lingsql.llm.IModelGateway;
import com.lingsql.llm.ModelCallCommand;
import com.lingsql.schema.model.TableInfo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 元数据扫描器，负责短连接读取数据库表结构并在连接关闭后补全描述。
 *
 * @author 余炘洋
 * @date 2026-01-22
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SchemaScanner {

    private static final String MODEL_CALLER_TYPE = "SYSTEM";
    private static final String MODEL_CALLER_ID = "SCHEMA_SCANNER";
    private static final String MODEL_STAGE = "SCHEMA_COMMENT";

    private final MetadataCacheService cacheService;
    private final IModelGateway modelGateway;

    /**
     * 扫描指定数据源中的表结构：先用短连接读取全部表、列、主键元数据并立刻归还连接，
     * 再在连接外按表批量调用模型补全缺失注释。
     *
     * @param tenantId   租户标识
     * @param dataSource 租户数据源
     * @param whiteList  白名单表名（逗号分隔）
     * @return 表结构列表
     * @author 余炘洋
     * @date 2026-01-22
     */
    public List<TableInfo> scanSchema(String tenantId, DataSource dataSource, String whiteList) {
        Set<String> whiteTables = parseCsv(whiteList);
        List<TableInfo> tableInfos = readRawMetadata(tenantId, dataSource, whiteTables);
        enrichAllComments(tenantId, tableInfos);
        return tableInfos;
    }

    /**
     * 仅使用短连接读取数据库物理元数据，不在持有连接期间调用外部模型或缓存。
     */
    private List<TableInfo> readRawMetadata(String tenantId, DataSource dataSource, Set<String> whiteTables) {
        List<TableInfo> tableInfos = new ArrayList<>();
        try (Connection conn = dataSource.getConnection()) {
            DatabaseMetaData metaData = conn.getMetaData();
            String catalog = conn.getCatalog();

            try (ResultSet tables = metaData.getTables(catalog, null, null, new String[]{"TABLE"})) {
                while (tables.next()) {
                    String tableName = tables.getString("TABLE_NAME");
                    if (!whiteTables.isEmpty() && !whiteTables.contains(tableName.toLowerCase(Locale.ROOT))) {
                        continue;
                    }

                    TableInfo tableInfo = new TableInfo();
                    tableInfo.setSchemaName(catalog);
                    tableInfo.setTableName(tableName);
                    tableInfo.setTableComment(tables.getString("REMARKS"));

                    Map<String, Boolean> primaryKeys = loadPrimaryKeys(metaData, catalog, tableName);

                    List<TableInfo.ColumnInfo> columns = new ArrayList<>();
                    try (ResultSet cols = metaData.getColumns(catalog, null, tableName, null)) {
                        while (cols.next()) {
                            TableInfo.ColumnInfo col = new TableInfo.ColumnInfo();
                            String columnName = cols.getString("COLUMN_NAME");
                            col.setColumnName(columnName);
                            col.setDataType(cols.getString("TYPE_NAME"));
                            col.setColumnComment(cols.getString("REMARKS"));
                            col.setPrimaryKey(primaryKeys.getOrDefault(columnName.toLowerCase(Locale.ROOT), false));
                            columns.add(col);
                        }
                    }
                    tableInfo.setColumns(columns);
                    tableInfos.add(tableInfo);
                }
            }
            return tableInfos;
        } catch (BizException ex) {
            throw ex;
        } catch (SQLException ex) {
            log.error("元数据扫描数据库异常: tenantId={}, sqlState={}, errorCode={}",
                    tenantId, ex.getSQLState(), ex.getErrorCode(), ex);
            throw classifySqlException(ex);
        } catch (Exception ex) {
            log.error("元数据扫描失败: tenantId={}", tenantId, ex);
            throw new BizException(ErrorCode.SYSTEM_ERROR, "元数据扫描失败，请稍后重试", ex);
        }
    }

    /**
     * 在数据库连接关闭后补齐表与字段的中文业务描述；透传物理计费异常不吞没。
     */
    private void enrichAllComments(String tenantId, List<TableInfo> tableInfos) {
        if (tableInfos == null || tableInfos.isEmpty()) {
            return;
        }
        String workflowRequestId = UUID.randomUUID().toString();
        AtomicInteger logicalCallSequence = new AtomicInteger();
        // 本次同步是否已放弃模型注释（首个非计费失败后置位，避免逐表重复失败）
        boolean[] skipModelComment = {false};

        for (TableInfo tableInfo : tableInfos) {
            String tableName = tableInfo.getTableName();
            tableInfo.setTableComment(resolveComment(
                    tenantId,
                    workflowRequestId,
                    logicalCallSequence,
                    "table",
                    tableName,
                    tableInfo.getTableComment(),
                    "请为数据库表 " + tableName + " 生成一句简短中文业务说明",
                    skipModelComment
            ));
            if (tableInfo.getColumns() != null && !tableInfo.getColumns().isEmpty()) {
                enrichColumnComments(
                        tenantId,
                        workflowRequestId,
                        logicalCallSequence,
                        tableName,
                        tableInfo.getColumns(),
                        skipModelComment
                );
            }
        }
    }

    /**
     * 按 SQLState 与 MySQL 错误码返回脱敏、可诊断的业务提示，不暴露底层 JDBC 异常明文。
     */
    static BizException classifySqlException(SQLException ex) {
        String sqlState = ex == null ? null : ex.getSQLState();
        int errorCode = ex == null ? 0 : ex.getErrorCode();
        if ("28000".equals(sqlState) || errorCode == 1045) {
            return new BizException(ErrorCode.CONFIG_INVALID, "元数据扫描失败：数据库账号认证失败，请核对只读用户名与密码", ex);
        }
        if (errorCode == 1049) {
            return new BizException(ErrorCode.CONFIG_INVALID, "元数据扫描失败：目标数据库不存在，请核对 JDBC 连接地址中的库名", ex);
        }
        if ("42000".equals(sqlState) || errorCode == 1044 || errorCode == 1142) {
            return new BizException(ErrorCode.CONFIG_INVALID, "元数据扫描失败：数据库账号缺少读取表结构权限，请检查只读授权", ex);
        }
        if (sqlState != null && sqlState.startsWith("08")) {
            return new BizException(ErrorCode.CONFIG_INVALID, "元数据扫描失败：无法连接目标数据库，请检查网络、主机端口与白名单配置", ex);
        }
        if ("HYT00".equals(sqlState) || "HYT01".equals(sqlState)) {
            return new BizException(ErrorCode.CONFIG_INVALID, "元数据扫描失败：数据库连接或查询超时，请检查数据库负载与网络延迟", ex);
        }
        String stateSuffix = StringUtils.hasText(sqlState) ? "（SQLState=" + sqlState.trim() + "）" : "";
        return new BizException(ErrorCode.CONFIG_INVALID, "元数据扫描失败：读取数据库元数据异常" + stateSuffix + "，请检查数据源配置", ex);
    }

    private Map<String, Boolean> loadPrimaryKeys(DatabaseMetaData metaData, String catalog, String tableName) {
        Map<String, Boolean> primaryKeys = new HashMap<>();
        try (ResultSet pk = metaData.getPrimaryKeys(catalog, null, tableName)) {
            while (pk.next()) {
                String columnName = pk.getString("COLUMN_NAME");
                if (StringUtils.hasText(columnName)) {
                    primaryKeys.put(columnName.toLowerCase(Locale.ROOT), true);
                }
            }
        } catch (Exception e) {
            log.warn("读取主键失败: {}", tableName, e);
        }
        return primaryKeys;
    }

    private void enrichColumnComments(String tenantId, String workflowRequestId, AtomicInteger logicalCallSequence,
                                      String tableName, List<TableInfo.ColumnInfo> columns, boolean[] skipModelComment) {
        List<TableInfo.ColumnInfo> pending = new ArrayList<>();
        for (TableInfo.ColumnInfo col : columns) {
            if (StringUtils.hasText(col.getColumnComment())) {
                continue;
            }
            String cached = safeGetCachedComment(tenantId + ":column:" + tableName + ":" + col.getColumnName());
            if (StringUtils.hasText(cached)) {
                col.setColumnComment(cached);
            } else {
                pending.add(col);
            }
        }
        if (pending.isEmpty()) {
            return;
        }
        if (skipModelComment[0]) {
            for (TableInfo.ColumnInfo col : pending) {
                col.setColumnComment("无描述");
            }
            return;
        }
        StringBuilder prompt = new StringBuilder("为数据库表 ")
                .append(tableName)
                .append(" 的下列字段各生成一句简短中文含义。严格按「字段名=中文描述」逐行输出，不要其他内容：\n");
        for (TableInfo.ColumnInfo col : pending) {
            prompt.append(col.getColumnName()).append(" (").append(col.getDataType()).append(")\n");
        }
        try {
            String generated = modelGateway.chat(new ModelCallCommand(
                    tenantId,
                    workflowRequestId,
                    MODEL_CALLER_TYPE,
                    MODEL_CALLER_ID,
                    MODEL_STAGE,
                    logicalCallSequence.incrementAndGet(),
                    "你是数据库元数据助手，只输出「字段名=中文描述」逐行结果。",
                    prompt.toString()
            )).content();
            Map<String, String> parsed = parseCommentLines(generated);
            for (TableInfo.ColumnInfo col : pending) {
                String comment = parsed.get(col.getColumnName().toLowerCase(Locale.ROOT));
                String resolved = StringUtils.hasText(comment) ? comment : "无描述";
                col.setColumnComment(resolved);
                if (StringUtils.hasText(comment)) {
                    safeCacheComment(tenantId + ":column:" + tableName + ":" + col.getColumnName(), resolved);
                }
            }
        } catch (PhysicalBillingException e) {
            throw e;
        } catch (Exception e) {
            skipModelComment[0] = true;
            log.warn("批量生成字段注释失败，本次同步剩余字段跳过模型注释: tenantId={}, table={}, reason={}",
                    tenantId, tableName, e.getMessage());
            for (TableInfo.ColumnInfo col : pending) {
                col.setColumnComment("无描述");
            }
        }
    }

    static Map<String, String> parseCommentLines(String text) {
        Map<String, String> parsed = new HashMap<>();
        if (!StringUtils.hasText(text)) {
            return parsed;
        }
        for (String line : text.split("\\r?\\n")) {
            String trimmed = line.trim().replaceAll("^[-*\\d.、\\s]+", "");
            int idx = trimmed.indexOf('=');
            if (idx <= 0 || idx == trimmed.length() - 1) {
                continue;
            }
            parsed.put(trimmed.substring(0, idx).trim().toLowerCase(Locale.ROOT),
                    trimmed.substring(idx + 1).trim());
        }
        return parsed;
    }

    private String resolveComment(
            String tenantId,
            String workflowRequestId,
            AtomicInteger logicalCallSequence,
            String type,
            String name,
            String rawComment,
            String prompt,
            boolean[] skipModelComment
    ) {
        if (StringUtils.hasText(rawComment)) {
            return rawComment;
        }
        String cacheKey = tenantId + ":" + type + ":" + name;
        String cached = safeGetCachedComment(cacheKey);
        if (StringUtils.hasText(cached)) {
            return cached;
        }
        if (skipModelComment[0]) {
            return "无描述";
        }
        try {
            String generated = modelGateway.chat(new ModelCallCommand(
                    tenantId,
                    workflowRequestId,
                    MODEL_CALLER_TYPE,
                    MODEL_CALLER_ID,
                    MODEL_STAGE,
                    logicalCallSequence.incrementAndGet(),
                    "你是数据库元数据助手，只输出简短中文描述。",
                    prompt
            )).content();
            String comment = StringUtils.hasText(generated) ? generated.trim() : "无描述";
            safeCacheComment(cacheKey, comment);
            return comment;
        } catch (PhysicalBillingException e) {
            throw e;
        } catch (Exception e) {
            skipModelComment[0] = true;
            log.warn("生成注释失败，本次同步剩余字段跳过模型注释: tenantId={}, firstFailure={}, reason={}",
                    tenantId, name, e.getMessage());
            return "无描述";
        }
    }

    private String safeGetCachedComment(String cacheKey) {
        try {
            return cacheService.getCachedComment(cacheKey);
        } catch (RuntimeException ex) {
            log.warn("读取注释缓存失败，已降级忽略: key={}, reason={}", cacheKey, ex.getMessage());
            return null;
        }
    }

    private void safeCacheComment(String cacheKey, String comment) {
        try {
            cacheService.cacheComment(cacheKey, comment);
        } catch (RuntimeException ex) {
            log.warn("写入注释缓存失败，已降级忽略: key={}, reason={}", cacheKey, ex.getMessage());
        }
    }

    private Set<String> parseCsv(String text) {
        Set<String> set = new HashSet<>();
        if (!StringUtils.hasText(text)) {
            return set;
        }
        String[] items = text.split(",");
        for (String item : items) {
            String value = item.trim();
            if (!value.isEmpty()) {
                set.add(value.toLowerCase(Locale.ROOT));
            }
        }
        return set;
    }
}
