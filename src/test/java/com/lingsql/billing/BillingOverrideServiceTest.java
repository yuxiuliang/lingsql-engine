package com.lingsql.billing;

import com.lingsql.billing.model.TenantBillingOverrideRequest;
import com.lingsql.billing.repository.TenantBillingOverrideRepository;
import com.lingsql.common.exception.BizException;
import com.lingsql.common.exception.ErrorCode;
import com.lingsql.tenant.repository.TenantRepository;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.math.BigDecimal;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.when;

/**
 * 租户计费覆盖校验测试。
 *
 * @author 余炘洋
 * @date 2026-12-29
 */
class BillingOverrideServiceTest {

    @Test
    void saveTenantOverrideShouldRejectNonPositiveMultiplierAndInvalidStatus() {
        TenantRepository tenantRepository = Mockito.mock(TenantRepository.class);
        TenantBillingOverrideRepository overrideRepository = Mockito.mock(TenantBillingOverrideRepository.class);
        when(tenantRepository.existsByTenantIdAndIsDeleted("tenant_a", 0)).thenReturn(true);
        when(overrideRepository.findByTenantId("tenant_a")).thenReturn(Optional.empty());
        BillingOverrideService service = new BillingOverrideService(tenantRepository, overrideRepository);

        TenantBillingOverrideRequest zeroMultiplier = new TenantBillingOverrideRequest();
        zeroMultiplier.setPriceMultiplier(BigDecimal.ZERO);
        BizException ex1 = assertThrows(BizException.class, () -> service.saveTenantOverride("tenant_a", zeroMultiplier));
        assertEquals(ErrorCode.INVALID_PARAM, ex1.getErrorCode());

        TenantBillingOverrideRequest negativeMultiplier = new TenantBillingOverrideRequest();
        negativeMultiplier.setPriceMultiplier(new BigDecimal("-0.5"));
        BizException ex2 = assertThrows(BizException.class, () -> service.saveTenantOverride("tenant_a", negativeMultiplier));
        assertEquals(ErrorCode.INVALID_PARAM, ex2.getErrorCode());

        TenantBillingOverrideRequest invalidStatus = new TenantBillingOverrideRequest();
        invalidStatus.setPriceMultiplier(new BigDecimal("1.2"));
        invalidStatus.setStatus(2);
        BizException ex3 = assertThrows(BizException.class, () -> service.saveTenantOverride("tenant_a", invalidStatus));
        assertEquals(ErrorCode.INVALID_PARAM, ex3.getErrorCode());
    }
}
