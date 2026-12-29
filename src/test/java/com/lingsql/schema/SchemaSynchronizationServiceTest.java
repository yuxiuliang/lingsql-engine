package com.lingsql.schema;

import com.lingsql.common.exception.BizException;
import com.lingsql.common.exception.ErrorCode;
import com.lingsql.datasource.DataSourceManager;
import com.lingsql.datasource.model.TenantDbConfig;
import com.lingsql.datasource.repository.TenantDbConfigRepository;
import com.lingsql.schema.model.SchemaSynchronizationReceipt;
import com.lingsql.schema.model.TableInfo;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.Mockito;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionOperations;

import javax.sql.DataSource;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * SchemaSynchronizationService 事务提交顺序与缓存写入失败补偿测试。
 */
class SchemaSynchronizationServiceTest {

    @Test
    void synchronizeShouldWriteRedisCacheAfterDbCommit() {
        TenantDbConfigRepository repo = mock(TenantDbConfigRepository.class);
        DataSourceManager dsManager = mock(DataSourceManager.class);
        SchemaScanner scanner = mock(SchemaScanner.class);
        MetadataCacheService cacheService = mock(MetadataCacheService.class);
        SchemaWhitelistReceiptFactory receiptFactory = new SchemaWhitelistReceiptFactory();

        TenantDbConfig config = new TenantDbConfig();
        config.setTenantId("TENANT_A");
        config.setStatus(1);
        config.setWhiteListTables("orders");

        when(repo.findByTenantIdForUpdate("TENANT_A")).thenReturn(Optional.of(config));
        when(repo.saveAndFlush(any(TenantDbConfig.class))).thenAnswer(inv -> inv.getArgument(0));
        when(dsManager.getDataSource("TENANT_A")).thenReturn(mock(DataSource.class));
        TableInfo table = new TableInfo();
        table.setTableName("orders");
        when(scanner.scanSchema(eq("TENANT_A"), any(), eq("orders"))).thenReturn(List.of(table));

        TransactionOperations txOps = new ImmediateTransactionOperations();
        SchemaSynchronizationService service = new SchemaSynchronizationService(
                repo, dsManager, scanner, cacheService, receiptFactory, txOps);

        SchemaSynchronizationReceipt receipt = service.synchronize("TENANT_A");

        assertEquals(1, config.getSchemaSyncStatus());
        assertEquals(receipt.whitelistDigest(), config.getSchemaWhitelistDigest());
        // 验证 saveAndFlush（提交收据）先于 cacheSchemaRequired 执行
        InOrder inOrder = Mockito.inOrder(repo, cacheService);
        inOrder.verify(repo).saveAndFlush(config); // begin
        inOrder.verify(cacheService).evictSchema("TENANT_A");
        inOrder.verify(repo).saveAndFlush(config); // complete commit
        inOrder.verify(cacheService).cacheSchemaRequired(eq("TENANT_A"), any());
    }

    @Test
    void synchronizeShouldCompensateDbReceiptWhenRedisCacheWriteFailsAfterCommit() {
        TenantDbConfigRepository repo = mock(TenantDbConfigRepository.class);
        DataSourceManager dsManager = mock(DataSourceManager.class);
        SchemaScanner scanner = mock(SchemaScanner.class);
        MetadataCacheService cacheService = mock(MetadataCacheService.class);
        SchemaWhitelistReceiptFactory receiptFactory = new SchemaWhitelistReceiptFactory();

        TenantDbConfig config = new TenantDbConfig();
        config.setTenantId("TENANT_A");
        config.setStatus(1);
        config.setWhiteListTables("orders");

        when(repo.findByTenantIdForUpdate("TENANT_A")).thenReturn(Optional.of(config));
        when(repo.saveAndFlush(any(TenantDbConfig.class))).thenAnswer(inv -> inv.getArgument(0));
        when(dsManager.getDataSource("TENANT_A")).thenReturn(mock(DataSource.class));
        TableInfo table = new TableInfo();
        table.setTableName("orders");
        when(scanner.scanSchema(eq("TENANT_A"), any(), eq("orders"))).thenReturn(List.of(table));
        doThrow(new BizException(ErrorCode.SYSTEM_ERROR, "Schema 缓存失败，本次同步未生效"))
                .when(cacheService).cacheSchemaRequired(eq("TENANT_A"), any());

        SchemaSynchronizationService service = new SchemaSynchronizationService(
                repo, dsManager, scanner, cacheService, receiptFactory, new ImmediateTransactionOperations());

        assertThrows(BizException.class, () -> service.synchronize("TENANT_A"));
        assertEquals(0, config.getSchemaSyncStatus(), "Redis 写缓存失败后必须补偿回退 DB 同步状态为 0");
        assertNull(config.getSchemaWhitelistDigest());
    }

    private static final class ImmediateTransactionOperations implements TransactionOperations {
        @Override
        public <T> T execute(TransactionCallback<T> action) {
            return action.doInTransaction(mock(TransactionStatus.class));
        }

        @Override
        public void executeWithoutResult(Consumer<TransactionStatus> action) {
            action.accept(mock(TransactionStatus.class));
        }
    }
}
