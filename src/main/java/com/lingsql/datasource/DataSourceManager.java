package com.lingsql.datasource;

import com.lingsql.common.exception.BizException;
import com.lingsql.common.exception.ErrorCode;
import com.lingsql.config.LingSqlProperties;
import com.lingsql.datasource.model.TenantDbConfig;
import com.lingsql.datasource.repository.TenantDbConfigRepository;
import com.lingsql.executor.SqlTaskTracker;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import javax.sql.DataSource;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 多租户数据源管理器，负责懒加载 Hikari 连接池。
 *
 * <p>建连操作放在租户级细粒度锁内（移出 {@link ConcurrentHashMap#compute} 桶锁），避免慢连接阻塞其他租户；
 * 过期连接池在存在在途 SQL 任务时不得强行关闭，建池前二次复核 JDBC URL 与驱动安全策略。</p>
 *
 * @author 余炘洋
 * @date 2026-01-22
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DataSourceManager {

    private final TenantDbConfigRepository repository;
    private final LingSqlProperties properties;
    private final SqlTaskTracker sqlTaskTracker;
    private final TenantJdbcUrlValidator jdbcUrlValidator;

    /**
     * 缓存租户 ID 与对应的 HikariDataSource。
     */
    private final Map<String, CachedDataSource> dataSourceMap = new ConcurrentHashMap<>();

    /**
     * 租户级初始化锁，将网络建连移出 ConcurrentHashMap 桶锁。
     */
    private final Map<String, Object> tenantInitLocks = new ConcurrentHashMap<>();

    /**
     * 获取指定租户的数据源，如果不存在则动态创建。
     *
     * @param tenantId 租户标识
     * @return 数据源
     * @author 余炘洋
     * @date 2026-01-22
     */
    public DataSource getDataSource(String tenantId) {
        if (!StringUtils.hasText(tenantId)) {
            throw new BizException(ErrorCode.INVALID_PARAM, "租户ID不能为空");
        }
        String key = tenantId.trim();
        long now = System.currentTimeMillis();
        CachedDataSource existing = dataSourceMap.get(key);
        if (existing != null && !isExpired(existing, now)) {
            existing.touch(now);
            return existing.getDataSource();
        }

        Object lock = tenantInitLocks.computeIfAbsent(key, ignored -> new Object());
        CachedDataSource resolved;
        CachedDataSource toClose = null;
        synchronized (lock) {
            long lockedNow = System.currentTimeMillis();
            CachedDataSource current = dataSourceMap.get(key);
            if (current != null && !isExpired(current, lockedNow)) {
                current.touch(lockedNow);
                return current.getDataSource();
            }
            if (current != null && sqlTaskTracker.hasRunning(key)) {
                // 存在在途 SQL 查询时绝不强关连接池，延长访问时间等待空闲后再回收。
                current.touch(lockedNow);
                return current.getDataSource();
            }
            DataSource created = createTenantDataSource(key);
            resolved = new CachedDataSource(key, created, lockedNow);
            dataSourceMap.put(key, resolved);
            toClose = current;
        }
        if (toClose != null) {
            closeDataSource(toClose);
        }
        enforceCapacity(System.currentTimeMillis(), key);
        return resolved.getDataSource();
    }

    /**
     * 创建租户数据源（建池前二次复核 JDBC URL 与驱动类白名单）。
     *
     * @param tenantId 租户标识
     * @return 数据源
     * @author 余炘洋
     * @date 2026-01-22
     */
    protected DataSource createTenantDataSource(String tenantId) {
        log.info("开始为租户 [{}] 动态初始化连接池...", tenantId);

        TenantDbConfig config = repository.findByTenantId(tenantId)
                .orElseThrow(TenantDbConfigErrors::missingConfig);

        if (config.getStatus() != null && config.getStatus() == 0) {
            throw new BizException(ErrorCode.FORBIDDEN, "租户配置已禁用");
        }

        jdbcUrlValidator.validate(config.getJdbcUrl());
        String driverClass = jdbcUrlValidator.resolveDriverClass(config.getDriverClass());

        HikariConfig hikariConfig = new HikariConfig();
        hikariConfig.setJdbcUrl(config.getJdbcUrl());
        hikariConfig.setUsername(config.getUsername());
        hikariConfig.setPassword(config.getPassword());
        hikariConfig.setDriverClassName(driverClass);

        hikariConfig.setPoolName("HikariPool-" + tenantId);
        hikariConfig.setMaximumPoolSize(properties.getHikari().getMaximumPoolSize());
        hikariConfig.setMinimumIdle(properties.getHikari().getMinimumIdle());
        hikariConfig.setIdleTimeout(properties.getHikari().getIdleTimeout().toMillis());
        hikariConfig.setConnectionTimeout(properties.getHikari().getConnectionTimeout().toMillis());

        log.info("租户 [{}] 连接池初始化成功", tenantId);
        return new HikariDataSource(hikariConfig);
    }

    /**
     * 当配置变更时，用于刷新/移除旧的连接池。
     *
     * @param tenantId 租户标识
     * @author 余炘洋
     * @date 2026-01-22
     */
    public void removeDataSource(String tenantId) {
        if (!StringUtils.hasText(tenantId)) {
            return;
        }
        String key = tenantId.trim();
        CachedDataSource cached = dataSourceMap.remove(key);
        if (cached != null) {
            closeDataSource(cached);
        }
    }

    /**
     * 进程关闭时清理所有动态连接池，避免线程与连接泄漏。
     *
     * @author 余炘洋
     * @date 2026-02-28
     */
    @PreDestroy
    public void shutdownAllDataSources() {
        for (CachedDataSource cached : dataSourceMap.values()) {
            closeDataSource(cached);
        }
        dataSourceMap.clear();
        tenantInitLocks.clear();
    }

    public int activeTenantPoolCount() {
        return dataSourceMap.size();
    }

    public int maxTenantPoolSize() {
        return resolveMaxTenantPools();
    }

    public double tenantPoolUtilization() {
        int max = resolveMaxTenantPools();
        if (max <= 0) {
            return 0D;
        }
        double ratio = (double) dataSourceMap.size() / (double) max;
        if (ratio < 0D) {
            return 0D;
        }
        return Math.min(ratio, 1D);
    }

    @org.springframework.scheduling.annotation.Scheduled(
            fixedDelayString = "${lingsql.hikari.tenant-cache-clean-interval-ms:300000}")
    public void evictExpiredSources() {
        long now = System.currentTimeMillis();
        long ttlMs = resolveTenantCacheTtlMs();
        if (ttlMs <= 0) {
            return;
        }
        for (Map.Entry<String, CachedDataSource> entry : dataSourceMap.entrySet()) {
            CachedDataSource cached = entry.getValue();
            if (sqlTaskTracker.hasRunning(entry.getKey())) {
                continue;
            }
            if (cached != null && isExpired(cached, now)) {
                if (dataSourceMap.remove(entry.getKey(), cached)) {
                    closeDataSource(cached);
                }
            }
        }
    }

    private void enforceCapacity(long now, String protectedTenantId) {
        int maxPools = resolveMaxTenantPools();
        if (maxPools <= 0) {
            return;
        }
        if (dataSourceMap.size() <= maxPools) {
            return;
        }
        var entries = new ArrayList<>(dataSourceMap.entrySet());
        entries.sort(Comparator.comparingLong(entry -> entry.getValue().getLastAccessMs()));
        for (Map.Entry<String, CachedDataSource> entry : entries) {
            if (dataSourceMap.size() <= maxPools) {
                return;
            }
            if (entry.getKey().equals(protectedTenantId) || sqlTaskTracker.hasRunning(entry.getKey())) {
                continue;
            }
            if (dataSourceMap.remove(entry.getKey(), entry.getValue())) {
                closeDataSource(entry.getValue());
            }
        }
    }

    private boolean isExpired(CachedDataSource cached, long now) {
        long ttlMs = resolveTenantCacheTtlMs();
        if (ttlMs <= 0) {
            return false;
        }
        return now - cached.getLastAccessMs() >= ttlMs;
    }

    private long resolveTenantCacheTtlMs() {
        LingSqlProperties.Hikari hikari = properties.getHikari();
        if (hikari == null) {
            return 0;
        }
        Duration ttl = hikari.getTenantCacheTtl();
        if (ttl == null || ttl.isZero() || ttl.isNegative()) {
            return 0;
        }
        return ttl.toMillis();
    }

    private int resolveMaxTenantPools() {
        LingSqlProperties.Hikari hikari = properties.getHikari();
        if (hikari == null) {
            return 0;
        }
        return hikari.getMaxTenantPools();
    }

    private void closeDataSource(CachedDataSource cached) {
        DataSource ds = cached == null ? null : cached.getDataSource();
        if (ds instanceof HikariDataSource hds) {
            hds.close();
        } else if (ds instanceof AutoCloseable closeable) {
            try {
                closeable.close();
            } catch (Exception ex) {
                log.warn("关闭租户数据源失败: tenantId={}", cached.tenantId, ex);
            }
        }
    }

    /**
     * 缓存租户数据源与访问时间。
     *
     * @author 余炘洋
     * @date 2026-01-28
     */
    private static class CachedDataSource {
        private final String tenantId;
        private final DataSource dataSource;
        private volatile long lastAccessMs;

        private CachedDataSource(String tenantId, DataSource dataSource, long now) {
            this.tenantId = tenantId;
            this.dataSource = dataSource;
            this.lastAccessMs = now;
        }

        public DataSource getDataSource() {
            return dataSource;
        }

        public long getLastAccessMs() {
            return lastAccessMs;
        }

        public void touch(long now) {
            this.lastAccessMs = now;
        }
    }
}
