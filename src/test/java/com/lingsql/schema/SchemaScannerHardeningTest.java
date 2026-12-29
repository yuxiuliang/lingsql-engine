package com.lingsql.schema;

import com.lingsql.billing.invocation.BillingAccessDeniedException;
import com.lingsql.common.exception.BizException;
import com.lingsql.common.exception.ErrorCode;
import com.lingsql.llm.IModelGateway;
import com.lingsql.llm.ModelCallResult;
import com.lingsql.schema.model.TableInfo;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * SchemaScanner 短连接释放、计费异常透传与 SQLState 分类诊断测试。
 */
class SchemaScannerHardeningTest {

    @Test
    void scanSchemaShouldCloseConnectionBeforeCallingModelGateway() throws Exception {
        MetadataCacheService cacheService = mock(MetadataCacheService.class);
        IModelGateway modelGateway = mock(IModelGateway.class);
        AtomicBoolean connectionClosed = new AtomicBoolean(false);
        DataSource dataSource = stubSingleTableDataSource("orders", "order_id", connectionClosed);

        when(modelGateway.chat(any())).thenAnswer(invocation -> {
            assertTrue(connectionClosed.get(), "调用模型补全注释前必须先关闭租户 JDBC 连接");
            return new ModelCallResult("订单表", "p", "m", "v", 10, 1L, "inv-1", "v1", 1);
        });

        SchemaScanner scanner = new SchemaScanner(cacheService, modelGateway);
        List<TableInfo> tables = scanner.scanSchema("TENANT_A", dataSource, "orders");

        assertEquals(1, tables.size());
        assertTrue(connectionClosed.get());
    }

    @Test
    void scanSchemaShouldPropagatePhysicalBillingExceptionInsteadOfWrappingIntoSystemError() throws Exception {
        MetadataCacheService cacheService = mock(MetadataCacheService.class);
        IModelGateway modelGateway = mock(IModelGateway.class);
        DataSource dataSource = stubSingleTableDataSource("orders", "order_id", new AtomicBoolean(false));

        when(modelGateway.chat(any())).thenThrow(new BillingAccessDeniedException("余额不足，请升级套餐"));

        SchemaScanner scanner = new SchemaScanner(cacheService, modelGateway);

        assertThrows(BillingAccessDeniedException.class,
                () -> scanner.scanSchema("TENANT_A", dataSource, "orders"),
                "物理计费异常不得被外层 catch 吞成系统异常");
    }

    @Test
    void scanSchemaShouldClassifySqlExceptionsIntoDiagnosticMessages() throws Exception {
        MetadataCacheService cacheService = mock(MetadataCacheService.class);
        IModelGateway modelGateway = mock(IModelGateway.class);
        SchemaScanner scanner = new SchemaScanner(cacheService, modelGateway);

        DataSource authFailDs = mock(DataSource.class);
        when(authFailDs.getConnection()).thenThrow(new SQLException("Access denied for user 'ro'@'10.0.0.1'", "28000", 1045));
        BizException authEx = assertThrows(BizException.class, () -> scanner.scanSchema("TENANT_A", authFailDs, "orders"));
        assertEquals(ErrorCode.CONFIG_INVALID, authEx.getErrorCode());
        assertTrue(authEx.getMessage().contains("认证失败"));

        DataSource unknownDbDs = mock(DataSource.class);
        when(unknownDbDs.getConnection()).thenThrow(new SQLException("Unknown database 'missing_db'", "42000", 1049));
        BizException dbEx = assertThrows(BizException.class, () -> scanner.scanSchema("TENANT_A", unknownDbDs, "orders"));
        assertEquals(ErrorCode.CONFIG_INVALID, dbEx.getErrorCode());
        assertTrue(dbEx.getMessage().contains("数据库不存在"));

        DataSource networkDs = mock(DataSource.class);
        when(networkDs.getConnection()).thenThrow(new SQLException("Communications link failure", "08S01", 0));
        BizException netEx = assertThrows(BizException.class, () -> scanner.scanSchema("TENANT_A", networkDs, "orders"));
        assertEquals(ErrorCode.CONFIG_INVALID, netEx.getErrorCode());
        assertTrue(netEx.getMessage().contains("无法连接目标数据库"));
    }

    private DataSource stubSingleTableDataSource(String tableName, String colName, AtomicBoolean closedFlag) throws Exception {
        DataSource dataSource = mock(DataSource.class);
        Connection conn = mock(Connection.class);
        DatabaseMetaData metaData = mock(DatabaseMetaData.class);
        ResultSet tablesRs = mock(ResultSet.class);
        ResultSet pkRs = mock(ResultSet.class);
        ResultSet colsRs = mock(ResultSet.class);

        when(dataSource.getConnection()).thenReturn(conn);
        when(conn.getMetaData()).thenReturn(metaData);
        when(conn.getCatalog()).thenReturn("sales");
        doAnswer(inv -> {
            closedFlag.set(true);
            return null;
        }).when(conn).close();

        when(metaData.getTables(eq("sales"), isNull(), isNull(), any())).thenReturn(tablesRs);
        when(tablesRs.next()).thenReturn(true, false);
        when(tablesRs.getString("TABLE_NAME")).thenReturn(tableName);
        when(tablesRs.getString("REMARKS")).thenReturn("");

        when(metaData.getPrimaryKeys("sales", null, tableName)).thenReturn(pkRs);
        when(pkRs.next()).thenReturn(false);

        when(metaData.getColumns("sales", null, tableName, null)).thenReturn(colsRs);
        when(colsRs.next()).thenReturn(true, false);
        when(colsRs.getString("COLUMN_NAME")).thenReturn(colName);
        when(colsRs.getString("TYPE_NAME")).thenReturn("BIGINT");
        when(colsRs.getString("REMARKS")).thenReturn("主键");
        return dataSource;
    }
}
