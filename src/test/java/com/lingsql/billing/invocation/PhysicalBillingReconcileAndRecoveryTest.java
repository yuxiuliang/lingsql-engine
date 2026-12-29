package com.lingsql.billing.invocation;

import com.lingsql.billing.BillingBalanceService;
import com.lingsql.billing.BillingLedgerReconcileService;
import com.lingsql.billing.BillingLedgerService;
import com.lingsql.billing.BillingPolicy;
import com.lingsql.billing.BillingReconcileLogService;
import com.lingsql.billing.entity.BillingLedgerEvent;
import com.lingsql.billing.repository.BillingLedgerEventRepository;
import com.lingsql.billing.repository.TenantBillingOverrideRepository;
import com.lingsql.config.LingSqlProperties;
import com.lingsql.tenant.repository.TenantRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

import java.lang.reflect.Method;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 计费对账、UNKNOWN 双路径裁决与超时恢复毒丸隔离联合单元测试。
 *
 * @author 余炘洋
 * @date 2026-12-29
 */
class PhysicalBillingReconcileAndRecoveryTest {

    private static final String INVOCATION_ID = "c".repeat(64);
    private static final String EVIDENCE_HASH = "d".repeat(64);

    @Test
    void reconcileCandidateQueryMustExcludePhysicalInvocationLedgerRows() throws Exception {
        Method method = BillingLedgerEventRepository.class.getMethod(
                "findReconcileCandidates", LocalDateTime.class, Pageable.class);
        Query query = method.getAnnotation(Query.class);

        assertTrue(query != null && query.value().contains("invocation_id IS NULL"),
                "旧式对账候选 SQL 必须过滤 invocation_id IS NULL，避免误触物理调用账本");
    }

    @Test
    void recoverMissingCloseMustRefusePhysicalInvocationReserveEvents() {
        BillingLedgerEventRepository ledgerEventRepository = mock(BillingLedgerEventRepository.class);
        TenantRepository tenantRepository = mock(TenantRepository.class);
        BillingBalanceService balanceService = mock(BillingBalanceService.class);
        BillingLedgerService ledgerService = new BillingLedgerService(
                ledgerEventRepository, tenantRepository, balanceService);

        BillingLedgerEvent physicalReserve = new BillingLedgerEvent();
        physicalReserve.setTenantId("tenant_a");
        physicalReserve.setRequestId(INVOCATION_ID);
        physicalReserve.setInvocationId(INVOCATION_ID);
        physicalReserve.setEventSeq(1);
        physicalReserve.setEventType(0);
        physicalReserve.setModelName("GPT-4O");
        physicalReserve.setTokenCount(500);
        physicalReserve.setUnitCost(8L);
        physicalReserve.setCostAmount(4000L);
        physicalReserve.setBillingVersion("v1");

        when(ledgerEventRepository.findByTenantIdAndRequestIdAndEventTypeOrderByIdAsc("tenant_a", INVOCATION_ID, 2))
                .thenReturn(List.of());
        when(ledgerEventRepository.findByTenantIdAndRequestIdAndEventTypeOrderByIdAsc("tenant_a", INVOCATION_ID, 0))
                .thenReturn(List.of(physicalReserve));

        boolean recovered = ledgerService.recoverMissingClose(INVOCATION_ID, "tenant_a");

        assertFalse(recovered, "含 invocationId 的物理调用 RESERVE 账本绝不能被旧式对账伪造 CLOSE");
        verify(ledgerEventRepository, never()).saveAllAndFlush(any());
    }

    @Test
    void hasRefundEventMustVerifyRefundEventTypeAndEventNameInsteadOfOnlySeq2() {
        NamedParameterJdbcTemplate jdbcTemplate = mock(NamedParameterJdbcTemplate.class);
        PhysicalBillingLedgerRepository repository = new PhysicalBillingLedgerRepository(jdbcTemplate);
        when(jdbcTemplate.queryForObject(anyString(), any(MapSqlParameterSource.class), eq(Integer.class)))
                .thenReturn(0);

        boolean result = repository.hasRefundEvent(INVOCATION_ID);

        assertFalse(result);
        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<MapSqlParameterSource> paramCaptor = ArgumentCaptor.forClass(MapSqlParameterSource.class);
        verify(jdbcTemplate).queryForObject(sqlCaptor.capture(), paramCaptor.capture(), eq(Integer.class));
        String sql = sqlCaptor.getValue();
        assertTrue(sql.contains("event_type = :refundEventType"), "必须校验 event_type = 1");
        assertTrue(sql.contains("event_name IN ('REFUND', 'CANCEL')"), "必须校验 event_name 为 REFUND 或 CANCEL");
        assertEquals(1, paramCaptor.getValue().getValue("refundEventType"));
        assertEquals(INVOCATION_ID, paramCaptor.getValue().getValue("invocationId"));
    }

    @Test
    void unknownInvocationAfterReconcileShouldStillSettleAndCancelCleanly() {
        // 1. 模拟对账任务扫到遗留候选（即使外部意外传入物理调用），recoverMissingClose 拒绝写假 CLOSE
        BillingLedgerEventRepository ledgerEventRepository = mock(BillingLedgerEventRepository.class);
        TenantRepository tenantRepository = mock(TenantRepository.class);
        BillingBalanceService balanceService = mock(BillingBalanceService.class);
        BillingLedgerService ledgerService = new BillingLedgerService(
                ledgerEventRepository, tenantRepository, balanceService);
        BillingReconcileLogService reconcileLogService = mock(BillingReconcileLogService.class);
        LingSqlProperties properties = new LingSqlProperties();
        properties.getBilling().setCloseRecoveryDelay(Duration.ofMinutes(10));
        BillingLedgerReconcileService reconcileService = new BillingLedgerReconcileService(
                ledgerEventRepository, properties, reconcileLogService, ledgerService);

        BillingLedgerEvent physicalReserve = new BillingLedgerEvent();
        physicalReserve.setTenantId("tenant_a");
        physicalReserve.setRequestId(INVOCATION_ID);
        physicalReserve.setInvocationId(INVOCATION_ID);
        physicalReserve.setEventSeq(1);
        physicalReserve.setEventType(0);
        physicalReserve.setModelName("GPT-4O");
        physicalReserve.setTokenCount(100);
        physicalReserve.setUnitCost(10L);
        physicalReserve.setCostAmount(1000L);
        physicalReserve.setBillingVersion("v1");

        BillingLedgerEventRepository.LedgerReconcileProjection projection = mock(
                BillingLedgerEventRepository.LedgerReconcileProjection.class);
        when(projection.getRequestId()).thenReturn(INVOCATION_ID);
        when(projection.getTenantId()).thenReturn("tenant_a");
        when(projection.getReserveTotal()).thenReturn(1000L);
        when(projection.getCloseTotal()).thenReturn(0L);
        when(projection.getLatestTime()).thenReturn(LocalDateTime.now().minusMinutes(30));

        when(ledgerEventRepository.findReconcileCandidates(any(), any())).thenReturn(List.of(projection));
        when(ledgerEventRepository.findByTenantIdAndRequestIdAndEventTypeOrderByIdAsc("tenant_a", INVOCATION_ID, 2))
                .thenReturn(List.of());
        when(ledgerEventRepository.findByTenantIdAndRequestIdAndEventTypeOrderByIdAsc("tenant_a", INVOCATION_ID, 0))
                .thenReturn(List.of(physicalReserve));

        reconcileService.reconcileLedger();
        verify(ledgerEventRepository, never()).saveAllAndFlush(any());

        // 2. 随后分别验证 UNKNOWN 裁决的两条路径（CONFIRMED_NOT_BILLED 退全款、CONFIRMED_USAGE 退差额并结算）
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));

        // 路径 A：CONFIRMED_NOT_BILLED
        BillingInvocationRepository invRepoCancel = mock(BillingInvocationRepository.class);
        BillingInvocationResolutionRepository resRepoCancel = mock(BillingInvocationResolutionRepository.class);
        PhysicalBillingLedgerRepository physLedgerCancel = mock(PhysicalBillingLedgerRepository.class);
        TenantRepository tenantRepoCancel = mock(TenantRepository.class);
        BillingInvocationEntity unknownForCancel = unknownInvocation(INVOCATION_ID, "tenant_a", 100, 10L, 1000L);
        when(invRepoCancel.findByInvocationIdForUpdate(INVOCATION_ID)).thenReturn(Optional.of(unknownForCancel));
        when(resRepoCancel.findByInvocationId(INVOCATION_ID)).thenReturn(Optional.empty());
        when(resRepoCancel.saveAndFlush(any())).thenAnswer(i -> i.getArgument(0));
        when(physLedgerCancel.hasRefundEvent(INVOCATION_ID)).thenReturn(false);
        when(tenantRepoCancel.increaseBalance(eq("tenant_a"), eq(1000L), eq(0), any())).thenReturn(1);

        PhysicalBillingResolutionImpl resolutionCancel = new PhysicalBillingResolutionImpl(
                invRepoCancel, resRepoCancel, physLedgerCancel, tenantRepoCancel, balanceService, txManager);
        PhysicalBillingResolutionReceipt cancelReceipt = resolutionCancel.resolve(
                new PhysicalBillingResolutionCommand(INVOCATION_ID, "admin", EVIDENCE_HASH, "req-cancel",
                        PhysicalBillingResolutionType.CONFIRMED_NOT_BILLED, null));

        assertEquals(BillingInvocationState.CANCELLED, cancelReceipt.state());
        assertEquals(1000L, cancelReceipt.refundAmount());
        verify(tenantRepoCancel).increaseBalance(eq("tenant_a"), eq(1000L), eq(0), any());
        verify(physLedgerCancel).appendCancel(eq(unknownForCancel), any());

        // 路径 B：CONFIRMED_USAGE（实际 40 tokens -> 400 分，退差额 600 分）
        BillingInvocationRepository invRepoSettle = mock(BillingInvocationRepository.class);
        BillingInvocationResolutionRepository resRepoSettle = mock(BillingInvocationResolutionRepository.class);
        PhysicalBillingLedgerRepository physLedgerSettle = mock(PhysicalBillingLedgerRepository.class);
        TenantRepository tenantRepoSettle = mock(TenantRepository.class);
        BillingInvocationEntity unknownForSettle = unknownInvocation(INVOCATION_ID, "tenant_a", 100, 10L, 1000L);
        when(invRepoSettle.findByInvocationIdForUpdate(INVOCATION_ID)).thenReturn(Optional.of(unknownForSettle));
        when(resRepoSettle.findByInvocationId(INVOCATION_ID)).thenReturn(Optional.empty());
        when(resRepoSettle.saveAndFlush(any())).thenAnswer(i -> i.getArgument(0));
        when(tenantRepoSettle.increaseBalance(eq("tenant_a"), eq(600L), eq(0), any())).thenReturn(1);

        PhysicalBillingResolutionImpl resolutionSettle = new PhysicalBillingResolutionImpl(
                invRepoSettle, resRepoSettle, physLedgerSettle, tenantRepoSettle, balanceService, txManager);
        PhysicalBillingResolutionReceipt settleReceipt = resolutionSettle.resolve(
                new PhysicalBillingResolutionCommand(INVOCATION_ID, "admin", EVIDENCE_HASH, "req-settle",
                        PhysicalBillingResolutionType.CONFIRMED_USAGE, 40));

        assertEquals(BillingInvocationState.SETTLED, settleReceipt.state());
        assertEquals(400L, settleReceipt.actualAmount());
        assertEquals(600L, settleReceipt.refundAmount());
        verify(tenantRepoSettle).increaseBalance(eq("tenant_a"), eq(600L), eq(0), any());
        verify(physLedgerSettle).appendRefund(eq(unknownForSettle), eq(600L), any());
        verify(physLedgerSettle).appendClose(eq(unknownForSettle), eq(40), eq(400L), any());
    }

    @Test
    void recoverStaleShouldIsolatePoisonPillAndContinueRemainingRecords() {
        BillingInvocationRepository invocationRepository = mock(BillingInvocationRepository.class);
        PhysicalBillingLedgerRepository ledgerRepository = mock(PhysicalBillingLedgerRepository.class);
        TenantRepository tenantRepository = mock(TenantRepository.class);
        TenantBillingOverrideRepository overrideRepository = mock(TenantBillingOverrideRepository.class);
        BillingPolicy billingPolicy = mock(BillingPolicy.class);
        BillingBalanceService balanceService = mock(BillingBalanceService.class);
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));

        PhysicalModelBillingImpl billing = new PhysicalModelBillingImpl(
                invocationRepository, ledgerRepository, tenantRepository, overrideRepository,
                billingPolicy, balanceService, txManager);

        BillingInvocationEntity poisonedReserved = unknownInvocation("inv-poison", "deleted_tenant", 100, 1L, 100L);
        poisonedReserved.setState(BillingInvocationState.RESERVED.name());
        BillingInvocationEntity healthyReserved = unknownInvocation("inv-good-reserved", "active_tenant", 100, 1L, 100L);
        healthyReserved.setState(BillingInvocationState.RESERVED.name());
        BillingInvocationEntity staleDispatched = unknownInvocation("inv-stale-dispatched", "active_tenant", 100, 1L, 100L);
        staleDispatched.setState(BillingInvocationState.DISPATCHED.name());

        when(invocationRepository.findByStateAndReservedAtBeforeOrderByIdAsc(
                eq(BillingInvocationState.RESERVED.name()), any(), any()))
                .thenReturn(List.of(poisonedReserved, healthyReserved));
        when(invocationRepository.findByStateAndDispatchedAtBeforeOrderByIdAsc(
                eq(BillingInvocationState.DISPATCHED.name()), any(), any()))
                .thenReturn(List.of(staleDispatched));

        when(invocationRepository.findByInvocationIdForUpdate("inv-poison")).thenReturn(Optional.of(poisonedReserved));
        when(invocationRepository.findByInvocationIdForUpdate("inv-good-reserved")).thenReturn(Optional.of(healthyReserved));
        when(invocationRepository.findByInvocationIdForUpdate("inv-stale-dispatched")).thenReturn(Optional.of(staleDispatched));

        // 第一条因租户已软删除导致退回余额返回 0 抛异常，不得阻断第二条和 DISPATCHED 恢复
        when(tenantRepository.increaseBalance(eq("deleted_tenant"), anyLong(), anyInt(), any())).thenReturn(0);
        when(tenantRepository.increaseBalance(eq("active_tenant"), eq(100L), eq(0), any())).thenReturn(1);

        LocalDateTime now = LocalDateTime.now();
        billing.recoverStale(now.minusMinutes(5), now.minusMinutes(10), 100);

        assertEquals(BillingInvocationState.CANCELLED.name(), healthyReserved.getState(),
                "毒丸之后的正常超时 RESERVED 记录必须继续取消并退款");
        assertEquals(BillingInvocationState.UNKNOWN.name(), staleDispatched.getState(),
                "超时 DISPATCHED 记录必须继续转入 UNKNOWN");
        verify(ledgerRepository, times(1)).appendCancel(eq(healthyReserved), any());
        verify(invocationRepository).saveAndFlush(staleDispatched);
    }

    private BillingInvocationEntity unknownInvocation(String invocationId,
                                                      String tenantId,
                                                      int maxTokens,
                                                      long unitCost,
                                                      long reservedAmount) {
        BillingInvocationEntity entity = new BillingInvocationEntity();
        entity.setInvocationId(invocationId);
        entity.setTenantId(tenantId);
        entity.setWorkflowRequestId("wf-1");
        entity.setStage("SQL_ARCHITECT");
        entity.setLogicalCallNo(1);
        entity.setModelName("GPT-4O");
        entity.setMaxBillableTokens(maxTokens);
        entity.setUnitCost(unitCost);
        entity.setBillingWeight(java.math.BigDecimal.ONE);
        entity.setReservedAmount(reservedAmount);
        entity.setState(BillingInvocationState.UNKNOWN.name());
        entity.setCreateTime(LocalDateTime.now());
        return entity;
    }
}
