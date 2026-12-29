package com.lingsql.metadata.service;

import com.lingsql.common.exception.BizException;
import com.lingsql.common.exception.ErrorCode;
import com.lingsql.llm.IModelGateway;
import com.lingsql.metadata.entity.MetadataExt;
import com.lingsql.metadata.repository.MetadataExtRepository;
import com.lingsql.rbac.authorization.IAuthorizationSessionLifecycle;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 元数据隔离字段标识符白名单校验测试。
 */
class MetadataExtServiceTest {

    @Test
    void updateIsolationFieldShouldRejectInjectableOrInvalidColumnNames() {
        MetadataExtRepository repository = Mockito.mock(MetadataExtRepository.class);
        IAuthorizationSessionLifecycle lifecycle = Mockito.mock(IAuthorizationSessionLifecycle.class);
        MetadataExtService service = new MetadataExtService(
                repository, Mockito.mock(IModelGateway.class), new ObjectMapper(), lifecycle);

        assertEquals(ErrorCode.INVALID_PARAM, assertThrows(BizException.class,
                () -> service.updateIsolationField("TENANT_A", "orders", "tenant_id' OR '1'='1", true)).getErrorCode());
        assertEquals(ErrorCode.INVALID_PARAM, assertThrows(BizException.class,
                () -> service.updateIsolationField("TENANT_A", "orders", "1invalid", true)).getErrorCode());
        assertEquals(ErrorCode.INVALID_PARAM, assertThrows(BizException.class,
                () -> service.updateIsolationField("TENANT_A", "orders;DROP TABLE x", "tenant_id", true)).getErrorCode());
    }

    @Test
    void updateIsolationFieldShouldAcceptValidIdentifier() {
        MetadataExtRepository repository = Mockito.mock(MetadataExtRepository.class);
        IAuthorizationSessionLifecycle lifecycle = Mockito.mock(IAuthorizationSessionLifecycle.class);
        when(lifecycle.publish(any(), any())).thenAnswer(inv -> ((Supplier<?>) inv.getArgument(1)).get());
        when(repository.findByTenantIdAndTableName("TENANT_A", "orders")).thenReturn(new ArrayList<>());
        when(repository.findByTenantIdAndTableNameAndColumnName("TENANT_A", "orders", "tenant_code"))
                .thenReturn(Optional.empty());
        MetadataExtService service = new MetadataExtService(
                repository, Mockito.mock(IModelGateway.class), new ObjectMapper(), lifecycle);

        service.updateIsolationField("TENANT_A", "orders", "tenant_code", true);

        verify(repository).saveAll(any(List.class));
    }
}
