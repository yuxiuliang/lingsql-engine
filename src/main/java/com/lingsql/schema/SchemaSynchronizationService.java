package com.lingsql.schema;

import com.lingsql.common.exception.BizException;
import com.lingsql.common.exception.ErrorCode;
import com.lingsql.datasource.DataSourceManager;
import com.lingsql.datasource.TenantDbConfigErrors;
import com.lingsql.datasource.model.TenantDbConfig;
import com.lingsql.datasource.repository.TenantDbConfigRepository;
import com.lingsql.schema.model.SchemaSynchronizationReceipt;
import com.lingsql.schema.model.TableInfo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

import javax.sql.DataSource;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Schema 同步深模块。同租户同步串行校验令牌，MySQL 事务提交后再写 Redis 缓存，缓存失败时自动补偿回退收据。
 *
 * @author 余炘洋
 * @date 2026-08-16
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SchemaSynchronizationService {

    private static final int ACTIVE = 1;
    private static final int NOT_SYNCED = 0;

    private final TenantDbConfigRepository repository;
    private final DataSourceManager dataSourceManager;
    private final SchemaScanner schemaScanner;
    private final MetadataCacheService cacheService;
    private final SchemaWhitelistReceiptFactory receiptFactory;
    private final TransactionOperations transactions;

    /**
     * 同步并发布持久收据。
     *
     * <p>开始事务先使旧收据失效，扫描校验通过后先提交 MySQL 收据，再写入 Redis 缓存；
     * 若提交后写缓存失败，则补偿回退为未同步状态，避免 DB 与缓存撕裂或回滚污染缓存。</p>
     *
     * @param tenantId 租户标识
     * @return 已发布收据
     */
    public SchemaSynchronizationReceipt synchronize(String tenantId) {
        String syncToken = UUID.randomUUID().toString();
        TenantDbConfig config = transactions.execute(status -> beginSynchronization(tenantId, syncToken));
        if (config == null) {
            throw new IllegalStateException("Schema 同步事务未返回数据源配置");
        }
        cacheService.evictSchema(config.getTenantId());
        DataSource dataSource = dataSourceManager.getDataSource(config.getTenantId());
        List<TableInfo> tables = schemaScanner.scanSchema(
                config.getTenantId(), dataSource, config.getWhiteListTables());
        SchemaWhitelistReceiptFactory.Snapshot snapshot = receiptFactory.verify(
                config.getWhiteListTables(), tables);
        SchemaSynchronizationReceipt receipt = transactions.execute(status -> completeSynchronization(
                config.getTenantId(), syncToken, snapshot));
        if (receipt == null) {
            throw new IllegalStateException("Schema 同步事务未返回完成收据");
        }
        try {
            cacheService.cacheSchemaRequired(config.getTenantId(), tables);
        } catch (RuntimeException cacheFailure) {
            compensateFailedCacheWrite(config.getTenantId(), receipt.syncedAt(), cacheFailure);
            throw cacheFailure;
        }
        return receipt;
    }

    private TenantDbConfig beginSynchronization(String tenantId, String syncToken) {
        TenantDbConfig config = repository.findByTenantIdForUpdate(tenantId)
                .orElseThrow(TenantDbConfigErrors::missingConfig);
        if (!Integer.valueOf(ACTIVE).equals(config.getStatus())) {
            throw new BizException(ErrorCode.CONFIG_INVALID, "数据源未启用，不能同步 Schema");
        }
        config.setSchemaSyncStatus(NOT_SYNCED);
        config.setLastSyncTime(null);
        config.setSchemaTableCount(null);
        config.setSchemaWhitelistTableCount(null);
        config.setSchemaWhitelistDigest(null);
        config.setSchemaSyncToken(syncToken);
        return repository.saveAndFlush(config);
    }

    private SchemaSynchronizationReceipt completeSynchronization(
            String tenantId,
            String syncToken,
            SchemaWhitelistReceiptFactory.Snapshot snapshot
    ) {
        TenantDbConfig config = repository.findByTenantIdForUpdate(tenantId)
                .orElseThrow(TenantDbConfigErrors::missingConfig);
        if (!syncToken.equals(config.getSchemaSyncToken())) {
            throw new BizException(ErrorCode.CONFLICT, "数据源配置已变化，本次 Schema 同步结果已丢弃");
        }
        LocalDateTime syncedAt = LocalDateTime.now();
        config.setSchemaSyncStatus(1);
        config.setLastSyncTime(syncedAt);
        config.setSchemaTableCount(snapshot.tableCount());
        config.setSchemaWhitelistTableCount(snapshot.whitelistTableCount());
        config.setSchemaWhitelistDigest(snapshot.whitelistDigest());
        config.setSchemaSyncToken(null);
        repository.saveAndFlush(config);
        return new SchemaSynchronizationReceipt(
                tenantId, snapshot.tableCount(), snapshot.whitelistTableCount(),
                snapshot.whitelistDigest(), syncedAt);
    }

    private void compensateFailedCacheWrite(String tenantId, LocalDateTime syncedAt, RuntimeException primaryFailure) {
        try {
            transactions.executeWithoutResult(status -> repository.findByTenantIdForUpdate(tenantId).ifPresent(config -> {
                if (Objects.equals(config.getLastSyncTime(), syncedAt) && config.getSchemaSyncToken() == null) {
                    config.setSchemaSyncStatus(NOT_SYNCED);
                    config.setLastSyncTime(null);
                    config.setSchemaTableCount(null);
                    config.setSchemaWhitelistTableCount(null);
                    config.setSchemaWhitelistDigest(null);
                    repository.saveAndFlush(config);
                }
            }));
        } catch (RuntimeException compensationFailure) {
            log.error("Schema 缓存失败后的收据补偿回退异常: tenantId={}", tenantId, compensationFailure);
            primaryFailure.addSuppressed(compensationFailure);
        }
    }
}
