package com.lingsql.datasource;

import com.lingsql.common.exception.BizException;
import com.lingsql.common.exception.ErrorCode;
import com.lingsql.config.LingSqlProperties;
import com.lingsql.datasource.model.TenantDbConfig;
import com.lingsql.datasource.repository.TenantDbConfigRepository;
import com.lingsql.executor.SqlTaskTracker;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import javax.sql.DataSource;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * DataSourceManager 并发隔离、过期在途保护与 URL 二次复核测试。
 */
class DataSourceManagerTest {

    @Test
    void getDataSourceShouldRevalidateJdbcUrlBeforeOpeningPool() {
        TenantDbConfigRepository repository = mock(TenantDbConfigRepository.class);
        LingSqlProperties properties = new LingSqlProperties();
        SqlTaskTracker tracker = new SqlTaskTracker();
        TenantJdbcUrlValidator validator = new TenantJdbcUrlValidator(properties);

        TenantDbConfig evilConfig = new TenantDbConfig();
        evilConfig.setTenantId("TENANT_A");
        evilConfig.setStatus(1);
        evilConfig.setJdbcUrl("jdbc:mysql://169.254.169.254:3306/sales?queryInterceptors=com.evil.Hook");
        evilConfig.setDriverClass(TenantJdbcUrlValidator.DEFAULT_DRIVER_CLASS);
        when(repository.findByTenantId("TENANT_A")).thenReturn(Optional.of(evilConfig));

        DataSourceManager manager = new DataSourceManager(repository, properties, tracker, validator);

        BizException ex = assertThrows(BizException.class, () -> manager.getDataSource("TENANT_A"));
        assertEquals(ErrorCode.CONFIG_INVALID, ex.getErrorCode());
    }

    @Test
    void getDataSourceShouldNotCloseExpiredPoolWhileQueryIsRunning() throws Exception {
        TenantDbConfigRepository repository = mock(TenantDbConfigRepository.class);
        LingSqlProperties properties = new LingSqlProperties();
        properties.getHikari().setTenantCacheTtl(Duration.ofMillis(10));
        SqlTaskTracker tracker = new SqlTaskTracker();
        TenantJdbcUrlValidator validator = new TenantJdbcUrlValidator(properties);

        AtomicInteger createCount = new AtomicInteger();
        AtomicInteger closeCount = new AtomicInteger();
        DataSourceManager manager = new DataSourceManager(repository, properties, tracker, validator) {
            @Override
            protected DataSource createTenantDataSource(String tenantId) {
                createCount.incrementAndGet();
                return new CloseableStubDataSource(closeCount);
            }
        };

        DataSource first = manager.getDataSource("TENANT_A");
        tracker.start("TENANT_A");
        Thread.sleep(30);

        DataSource duringRunning = manager.getDataSource("TENANT_A");

        assertSame(first, duringRunning, "存在在途 SQL 查询时过期连接池不得被强行替换或关闭");
        assertEquals(1, createCount.get());
        assertEquals(0, closeCount.get());

        tracker.finish("TENANT_A");
        Thread.sleep(30);
        manager.getDataSource("TENANT_A");
        assertEquals(2, createCount.get());
        assertEquals(1, closeCount.get(), "无在途任务后再重建应关闭旧池");
    }

    @Test
    void slowInitForOneTenantShouldNotBlockDifferentTenant() throws Exception {
        TenantDbConfigRepository repository = mock(TenantDbConfigRepository.class);
        LingSqlProperties properties = new LingSqlProperties();
        SqlTaskTracker tracker = new SqlTaskTracker();
        TenantJdbcUrlValidator validator = new TenantJdbcUrlValidator(properties);

        CountDownLatch slowEntered = new CountDownLatch(1);
        CountDownLatch releaseSlow = new CountDownLatch(1);

        DataSourceManager manager = new DataSourceManager(repository, properties, tracker, validator) {
            @Override
            protected DataSource createTenantDataSource(String tenantId) {
                if ("SLOW_TENANT".equals(tenantId)) {
                    slowEntered.countDown();
                    try {
                        releaseSlow.await(3, TimeUnit.SECONDS);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                }
                return mock(DataSource.class);
            }
        };

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<DataSource> slowFuture = pool.submit(() -> manager.getDataSource("SLOW_TENANT"));
            assertTrue(slowEntered.await(2, TimeUnit.SECONDS));

            Future<DataSource> fastFuture = pool.submit(() -> manager.getDataSource("FAST_TENANT"));
            DataSource fast = fastFuture.get(1, TimeUnit.SECONDS);
            assertTrue(fast != null, "其他租户的建连不应被慢租户阻塞");

            releaseSlow.countDown();
            assertTrue(slowFuture.get(2, TimeUnit.SECONDS) != null);
        } finally {
            pool.shutdownNow();
        }
    }

    private interface CloseableDataSource extends DataSource, AutoCloseable {
    }

    private static final class CloseableStubDataSource implements CloseableDataSource {
        private final AtomicInteger closeCount;

        private CloseableStubDataSource(AtomicInteger closeCount) {
            this.closeCount = closeCount;
        }

        @Override
        public void close() {
            closeCount.incrementAndGet();
        }

        @Override
        public java.sql.Connection getConnection() {
            return null;
        }

        @Override
        public java.sql.Connection getConnection(String username, String password) {
            return null;
        }

        @Override
        public java.io.PrintWriter getLogWriter() {
            return null;
        }

        @Override
        public void setLogWriter(java.io.PrintWriter out) {
        }

        @Override
        public void setLoginTimeout(int seconds) {
        }

        @Override
        public int getLoginTimeout() {
            return 0;
        }

        @Override
        public java.util.logging.Logger getParentLogger() {
            return null;
        }

        @Override
        public <T> T unwrap(Class<T> iface) {
            return null;
        }

        @Override
        public boolean isWrapperFor(Class<?> iface) {
            return false;
        }
    }
}
