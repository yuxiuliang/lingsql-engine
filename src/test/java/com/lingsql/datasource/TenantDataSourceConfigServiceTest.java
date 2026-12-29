package com.lingsql.datasource;

import com.lingsql.common.exception.BizException;
import com.lingsql.common.exception.ErrorCode;
import com.lingsql.config.LingSqlProperties;
import com.lingsql.datasource.repository.TenantDbConfigRepository;
import com.lingsql.rbac.authorization.IAuthorizationSessionLifecycle;
import com.lingsql.schema.MetadataCacheService;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 租户数据源配置服务白名单可读性诊断测试。
 */
class TenantDataSourceConfigServiceTest {

    @Test
    void verifyAllowlistReadableShouldReportExactUnreadableTableName() throws Exception {
        TenantDataSourceConfigService service = new TenantDataSourceConfigService(
                mock(TenantDbConfigRepository.class),
                mock(DataSourceManager.class),
                mock(MetadataCacheService.class),
                mock(IAuthorizationSessionLifecycle.class),
                new TenantJdbcUrlValidator(new LingSqlProperties())
        );

        Statement statement = mock(Statement.class);
        ResultSet okRs = mock(ResultSet.class);
        when(statement.executeQuery("SELECT 1 FROM `orders` LIMIT 0")).thenReturn(okRs);
        when(statement.executeQuery("SELECT 1 FROM `missing_tbl` LIMIT 0"))
                .thenThrow(new SQLException("Table 'sales.missing_tbl' doesn't exist", "42S02", 1146));

        BizException ex = assertThrows(BizException.class,
                () -> service.verifyAllowlistReadable(statement, "orders, missing_tbl"));

        assertEquals(ErrorCode.CONFIG_INVALID, ex.getErrorCode());
        assertTrue(ex.getMessage().contains("missing_tbl"),
                "白名单表不可读时必须明确指出具体表名，实际: " + ex.getMessage());
    }
}
