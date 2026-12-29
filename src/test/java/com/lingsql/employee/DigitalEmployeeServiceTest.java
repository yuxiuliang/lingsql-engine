package com.lingsql.employee;

import com.lingsql.agent.orchestration.AgentExecutionContext;
import com.lingsql.agent.orchestration.AgentRunControl;
import com.lingsql.agent.orchestration.SqlQueryTask;
import com.lingsql.agent.plugin.AgentPluginException;
import com.lingsql.agent.plugin.AgentPluginExecutor;
import com.lingsql.agent.plugin.AgentPluginFailureReason;
import com.lingsql.billing.invocation.PhysicalBillingException;
import com.lingsql.common.pagination.PageParamResolver;
import com.lingsql.context.SessionInfo;
import com.lingsql.context.TenantContext;
import com.lingsql.employee.entity.DigitalEmployee;
import com.lingsql.employee.entity.DigitalEmployeeRunLog;
import com.lingsql.employee.model.DigitalEmployeeCreateRequest;
import com.lingsql.employee.model.DigitalEmployeeRunRequest;
import com.lingsql.employee.model.DigitalEmployeeRunResult;
import com.lingsql.employee.repository.DigitalEmployeeRepository;
import com.lingsql.employee.repository.DigitalEmployeeRunLogRepository;
import com.lingsql.executor.ResultRefiner;
import com.lingsql.executor.SmartSqlExecutor;
import com.lingsql.executor.SqlExecutionResult;
import com.lingsql.ops.OpsAlertService;
import com.lingsql.ops.model.AlertDispatchChannelResult;
import com.lingsql.ops.model.AlertDispatchResult;
import com.lingsql.tenant.entity.TenantInfo;
import com.lingsql.tenant.repository.TenantRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mockito;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

class DigitalEmployeeServiceTest {

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    void shouldGenerateEmployeeCodeWhenCreateRequestCodeIsNull() {
        DigitalEmployeeRepository employeeRepository = Mockito.mock(DigitalEmployeeRepository.class);
        DigitalEmployeeRunLogRepository runLogRepository = Mockito.mock(DigitalEmployeeRunLogRepository.class);
        AgentPluginExecutor pluginExecutor = Mockito.mock(AgentPluginExecutor.class);
        ResultRefiner resultRefiner = Mockito.mock(ResultRefiner.class);
        PageParamResolver pageParamResolver = Mockito.mock(PageParamResolver.class);
        OpsAlertService opsAlertService = Mockito.mock(OpsAlertService.class);
        TenantRepository tenantRepository = Mockito.mock(TenantRepository.class);

        when(employeeRepository.existsByTenantIdAndEmployeeCodeAndIsDeleted(anyString(), anyString(), eq(0))).thenReturn(false);
        when(employeeRepository.save(any(DigitalEmployee.class))).thenAnswer(invocation -> {
            DigitalEmployee employee = invocation.getArgument(0);
            employee.setId(1L);
            return employee;
        });

        DigitalEmployeeService service = new DigitalEmployeeService(
                employeeRepository,
                runLogRepository,
                pluginExecutor,
                resultRefiner,
                pageParamResolver,
                opsAlertService,
                tenantRepository
        );
        DigitalEmployeeCreateRequest request = new DigitalEmployeeCreateRequest();
        request.setTenantId("TENANT_A");
        request.setEmployeeName("运营助理");
        request.setDefaultQuestion("统计昨日订单金额");
        request.setStatus(null);

        var view = service.createEmployee(request);
        assertNotNull(view);
        assertTrue(view.getEmployeeCode().startsWith("EMP"));
        assertEquals(1, view.getStatus());
        assertEquals(0L, view.getRunCount());
        assertEquals(0L, view.getSuccessCount());
        assertEquals(0, view.getScheduleEnabled());
        assertEquals(0, view.getAlertEnabled());
        assertEquals(0, view.getPushEnabled());
        assertTrue(view.getPushChannels() == null || view.getPushChannels().isEmpty());
        assertNull(view.getPushTitleTemplate());
        assertNull(view.getPushMessageTemplate());
    }

    @Test
    void shouldRunEmployeeSuccessfullyAndUpdateStats() {
        DigitalEmployeeRepository employeeRepository = Mockito.mock(DigitalEmployeeRepository.class);
        DigitalEmployeeRunLogRepository runLogRepository = Mockito.mock(DigitalEmployeeRunLogRepository.class);
        AgentPluginExecutor pluginExecutor = Mockito.mock(AgentPluginExecutor.class);
        ResultRefiner resultRefiner = Mockito.mock(ResultRefiner.class);
        PageParamResolver pageParamResolver = Mockito.mock(PageParamResolver.class);
        OpsAlertService opsAlertService = Mockito.mock(OpsAlertService.class);
        TenantRepository tenantRepository = Mockito.mock(TenantRepository.class);

        DigitalEmployee employee = new DigitalEmployee();
        employee.setId(7L);
        employee.setTenantId("TENANT_A");
        employee.setEmployeeCode("EMP001");
        employee.setEmployeeName("销售分析师");
        employee.setDefaultQuestion("统计昨日销售额");
        employee.setStatus(1);
        employee.setRunCount(0L);
        employee.setSuccessCount(0L);
        employee.setIsDeleted(0);

        when(employeeRepository.findByIdAndIsDeleted(eq(7L), eq(0))).thenReturn(Optional.of(employee));
        when(pluginExecutor.execute(eq(SmartSqlExecutor.PLUGIN_ID), any(AgentExecutionContext.class),
                any(AgentRunControl.class), any(SqlQueryTask.class), eq(SqlExecutionResult.class)))
                .thenReturn(SqlExecutionResult.success("SELECT SUM(amount) AS total FROM orders LIMIT 100", List.of(Map.of("total", 1024))));
        when(resultRefiner.refine(any(AgentExecutionContext.class), anyString(), any(SqlExecutionResult.class)))
                .thenReturn("昨日销售额为1024");
        when(runLogRepository.save(any(DigitalEmployeeRunLog.class))).thenAnswer(invocation -> {
            DigitalEmployeeRunLog log = invocation.getArgument(0);
            log.setId(99L);
            return log;
        });
        when(employeeRepository.save(any(DigitalEmployee.class))).thenAnswer(invocation -> invocation.getArgument(0));

        DigitalEmployeeService service = new DigitalEmployeeService(
                employeeRepository,
                runLogRepository,
                pluginExecutor,
                resultRefiner,
                pageParamResolver,
                opsAlertService,
                tenantRepository
        );

        DigitalEmployeeRunResult result = service.run(7L, new DigitalEmployeeRunRequest());
        assertNotNull(result);
        assertTrue(Boolean.TRUE.equals(result.getSuccess()));
        assertEquals(99L, result.getRunLogId());
        assertEquals("昨日销售额为1024", result.getAnswer());
        assertEquals("统计昨日销售额", result.getQuestion());
        assertNotNull(result.getExecuteTime());

        ArgumentCaptor<SqlQueryTask> taskCaptor = ArgumentCaptor.forClass(SqlQueryTask.class);
        Mockito.verify(pluginExecutor).execute(eq(SmartSqlExecutor.PLUGIN_ID), any(AgentExecutionContext.class),
                any(AgentRunControl.class), taskCaptor.capture(), eq(SqlExecutionResult.class));
        assertEquals("统计昨日销售额", taskCaptor.getValue().question());
        assertEquals("DIGITAL_EMPLOYEE", taskCaptor.getValue().requestSource());

        ArgumentCaptor<DigitalEmployee> employeeCaptor = ArgumentCaptor.forClass(DigitalEmployee.class);
        Mockito.verify(employeeRepository, Mockito.atLeastOnce()).save(employeeCaptor.capture());
        DigitalEmployee updated = employeeCaptor.getValue();
        assertEquals(1L, updated.getRunCount());
        assertEquals(1L, updated.getSuccessCount());
        assertEquals(1, updated.getLastRunStatus());
        assertNull(updated.getLastErrorMessage());
    }

    @Test
    void shouldMaskFailureMessageWhenRunEmployeeFailed() {
        DigitalEmployeeRepository employeeRepository = Mockito.mock(DigitalEmployeeRepository.class);
        DigitalEmployeeRunLogRepository runLogRepository = Mockito.mock(DigitalEmployeeRunLogRepository.class);
        AgentPluginExecutor pluginExecutor = Mockito.mock(AgentPluginExecutor.class);
        ResultRefiner resultRefiner = Mockito.mock(ResultRefiner.class);
        PageParamResolver pageParamResolver = Mockito.mock(PageParamResolver.class);
        OpsAlertService opsAlertService = Mockito.mock(OpsAlertService.class);
        TenantRepository tenantRepository = Mockito.mock(TenantRepository.class);

        DigitalEmployee employee = new DigitalEmployee();
        employee.setId(8L);
        employee.setTenantId("TENANT_B");
        employee.setEmployeeCode("EMP002");
        employee.setEmployeeName("经营复盘助理");
        employee.setDefaultQuestion("统计近7天利润");
        employee.setStatus(1);
        employee.setRunCount(3L);
        employee.setSuccessCount(2L);
        employee.setIsDeleted(0);

        when(employeeRepository.findByIdAndIsDeleted(eq(8L), eq(0))).thenReturn(Optional.of(employee));
        when(pluginExecutor.execute(eq(SmartSqlExecutor.PLUGIN_ID), any(AgentExecutionContext.class),
                any(AgentRunControl.class), any(SqlQueryTask.class), eq(SqlExecutionResult.class)))
                .thenThrow(new RuntimeException("JDBC timeout"));
        when(runLogRepository.save(any(DigitalEmployeeRunLog.class))).thenAnswer(invocation -> {
            DigitalEmployeeRunLog log = invocation.getArgument(0);
            log.setId(100L);
            return log;
        });
        when(employeeRepository.save(any(DigitalEmployee.class))).thenAnswer(invocation -> invocation.getArgument(0));

        DigitalEmployeeService service = new DigitalEmployeeService(
                employeeRepository,
                runLogRepository,
                pluginExecutor,
                resultRefiner,
                pageParamResolver,
                opsAlertService,
                tenantRepository
        );

        DigitalEmployeeRunResult result = service.run(8L, new DigitalEmployeeRunRequest());
        assertNotNull(result);
        assertFalse(Boolean.TRUE.equals(result.getSuccess()));
        assertEquals("数字员工执行失败，请检查任务配置", result.getErrorMessage());
        assertEquals("数字员工执行失败，请检查任务配置", result.getAnswer());
        // AGENTS.md §5：失败结果不得进入业务分析师模型
        Mockito.verifyNoInteractions(resultRefiner);

        ArgumentCaptor<DigitalEmployee> employeeCaptor = ArgumentCaptor.forClass(DigitalEmployee.class);
        Mockito.verify(employeeRepository, Mockito.atLeastOnce()).save(employeeCaptor.capture());
        DigitalEmployee updated = employeeCaptor.getValue();
        assertEquals(4L, updated.getRunCount());
        assertEquals(2L, updated.getSuccessCount());
        assertEquals(0, updated.getLastRunStatus());
        assertEquals("数字员工执行失败，请检查任务配置", updated.getLastErrorMessage());
    }

    @Test
    void shouldSendAlertWhenScheduledRunHitConfiguredRule() {
        DigitalEmployeeRepository employeeRepository = Mockito.mock(DigitalEmployeeRepository.class);
        DigitalEmployeeRunLogRepository runLogRepository = Mockito.mock(DigitalEmployeeRunLogRepository.class);
        AgentPluginExecutor pluginExecutor = Mockito.mock(AgentPluginExecutor.class);
        ResultRefiner resultRefiner = Mockito.mock(ResultRefiner.class);
        PageParamResolver pageParamResolver = Mockito.mock(PageParamResolver.class);
        OpsAlertService opsAlertService = Mockito.mock(OpsAlertService.class);
        TenantRepository tenantRepository = Mockito.mock(TenantRepository.class);

        DigitalEmployee employee = new DigitalEmployee();
        employee.setId(9L);
        employee.setTenantId("TENANT_C");
        employee.setEmployeeCode("EMP003");
        employee.setEmployeeName("异常巡检助手");
        employee.setScenario("异常清单");
        employee.setDefaultQuestion("筛选异常订单");
        employee.setStatus(1);
        employee.setScheduleEnabled(1);
        employee.setScheduleCron("0 0/30 * * * ?");
        employee.setAlertEnabled(1);
        employee.setAlertRuleType("RESULT_ROWS_GT");
        employee.setAlertThreshold(0);
        employee.setRunCount(0L);
        employee.setSuccessCount(0L);
        employee.setIsDeleted(0);

        when(employeeRepository.findByIdAndIsDeleted(eq(9L), eq(0))).thenReturn(Optional.of(employee));
        when(pluginExecutor.execute(eq(SmartSqlExecutor.PLUGIN_ID), any(AgentExecutionContext.class),
                any(AgentRunControl.class), any(SqlQueryTask.class), eq(SqlExecutionResult.class)))
                .thenReturn(SqlExecutionResult.success("SELECT * FROM t_order WHERE abnormal_flag = 1 LIMIT 100", List.of(Map.of("order_id", 1))));
        when(resultRefiner.refine(any(AgentExecutionContext.class), anyString(), any(SqlExecutionResult.class)))
                .thenReturn("发现 1 条异常订单");
        when(runLogRepository.save(any(DigitalEmployeeRunLog.class))).thenAnswer(invocation -> {
            DigitalEmployeeRunLog log = invocation.getArgument(0);
            log.setId(101L);
            return log;
        });
        when(employeeRepository.save(any(DigitalEmployee.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(opsAlertService.sendAlertWithResult(anyString(), anyString(), anyMap()))
                .thenReturn(AlertDispatchResult.completed(true, List.of(
                        AlertDispatchChannelResult.success("webhook", 200)
                )));

        DigitalEmployeeService service = new DigitalEmployeeService(
                employeeRepository,
                runLogRepository,
                pluginExecutor,
                resultRefiner,
                pageParamResolver,
                opsAlertService,
                tenantRepository
        );

        DigitalEmployeeRunResult result = service.runScheduled(9L, java.time.LocalDateTime.of(2026, 4, 14, 9, 0, 0));

        assertNotNull(result);
        assertTrue(Boolean.TRUE.equals(result.getSuccess()));
        Mockito.verify(opsAlertService).sendAlertWithResult(eq("数字员工订阅告警"), anyString(), anyMap());
        ArgumentCaptor<DigitalEmployeeRunLog> runLogCaptor = ArgumentCaptor.forClass(DigitalEmployeeRunLog.class);
        Mockito.verify(runLogRepository).save(runLogCaptor.capture());
        assertEquals(1, runLogCaptor.getValue().getAlertDeliveryStatus());
        assertTrue(runLogCaptor.getValue().getAlertDeliveryDetail().contains("Webhook=成功"));
    }

    @Test
    void shouldSendPushWhenScheduledRunSucceededAndPushEnabled() {
        DigitalEmployeeRepository employeeRepository = Mockito.mock(DigitalEmployeeRepository.class);
        DigitalEmployeeRunLogRepository runLogRepository = Mockito.mock(DigitalEmployeeRunLogRepository.class);
        AgentPluginExecutor pluginExecutor = Mockito.mock(AgentPluginExecutor.class);
        ResultRefiner resultRefiner = Mockito.mock(ResultRefiner.class);
        PageParamResolver pageParamResolver = Mockito.mock(PageParamResolver.class);
        OpsAlertService opsAlertService = Mockito.mock(OpsAlertService.class);
        TenantRepository tenantRepository = Mockito.mock(TenantRepository.class);

        DigitalEmployee employee = new DigitalEmployee();
        employee.setId(10L);
        employee.setTenantId("TENANT_D");
        employee.setEmployeeCode("EMP004");
        employee.setEmployeeName("日报推送助手");
        employee.setScenario("经营日报");
        employee.setDefaultQuestion("统计昨日销售额");
        employee.setStatus(1);
        employee.setScheduleEnabled(1);
        employee.setScheduleCron("0 0 8 * * ?");
        employee.setPushEnabled(1);
        employee.setPushChannels("dingtalk,wecom");
        employee.setPushMaxRows(2);
        employee.setPushTitleTemplate("[{scenario}] {employeeName} 完成，结果 {resultRows} 行");
        employee.setPushMessageTemplate("时间 {executeTime}，问题 {question}，摘要 {answer}");
        employee.setRunCount(0L);
        employee.setSuccessCount(0L);
        employee.setIsDeleted(0);

        when(employeeRepository.findByIdAndIsDeleted(eq(10L), eq(0))).thenReturn(Optional.of(employee));
        when(pluginExecutor.execute(eq(SmartSqlExecutor.PLUGIN_ID), any(AgentExecutionContext.class),
                any(AgentRunControl.class), any(SqlQueryTask.class), eq(SqlExecutionResult.class)))
                .thenReturn(SqlExecutionResult.success(
                        "SELECT region, amount FROM t_order LIMIT 100",
                        List.of(Map.of("region", "华东", "amount", 1200), Map.of("region", "华南", "amount", 980))
                ));
        when(resultRefiner.refine(any(AgentExecutionContext.class), anyString(), any(SqlExecutionResult.class)))
                .thenReturn("昨日销售额已汇总");
        when(runLogRepository.save(any(DigitalEmployeeRunLog.class))).thenAnswer(invocation -> {
            DigitalEmployeeRunLog log = invocation.getArgument(0);
            log.setId(102L);
            return log;
        });
        when(employeeRepository.save(any(DigitalEmployee.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(opsAlertService.sendAlertToChannelsWithResult(anyString(), anyString(), anyMap(), anyList(), anyString()))
                .thenReturn(AlertDispatchResult.completed(true, List.of(
                        AlertDispatchChannelResult.success("dingtalk", 200),
                        AlertDispatchChannelResult.success("wecom", 200)
                )));

        DigitalEmployeeService service = new DigitalEmployeeService(
                employeeRepository,
                runLogRepository,
                pluginExecutor,
                resultRefiner,
                pageParamResolver,
                opsAlertService,
                tenantRepository
        );

        DigitalEmployeeRunResult result = service.runScheduled(10L, java.time.LocalDateTime.of(2026, 4, 14, 8, 0, 0));

        assertNotNull(result);
        assertTrue(Boolean.TRUE.equals(result.getSuccess()));
        ArgumentCaptor<Map<String, Object>> detailsCaptor = ArgumentCaptor.forClass(Map.class);
        ArgumentCaptor<String> titleCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> messageCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<List<String>> channelsCaptor = ArgumentCaptor.forClass(List.class);
        Mockito.verify(opsAlertService).sendAlertToChannelsWithResult(titleCaptor.capture(), messageCaptor.capture(), detailsCaptor.capture(), channelsCaptor.capture(), eq("INFO"));
        assertTrue(titleCaptor.getValue().contains("[经营日报] 日报推送助手 完成"));
        assertTrue(messageCaptor.getValue().contains("问题 统计昨日销售额"));
        assertEquals(List.of("dingtalk", "wecom"), channelsCaptor.getValue());
        @SuppressWarnings("unchecked")
        List<String> previewRows = (List<String>) detailsCaptor.getValue().get("previewRows");
        assertNotNull(previewRows);
        assertEquals(2, previewRows.size());
        assertTrue(previewRows.get(0).contains("region=华东"));
        assertEquals(2, ((Number) detailsCaptor.getValue().get("resultRows")).intValue());
        assertFalse(detailsCaptor.getValue().containsKey("tenantId"), "客户可见推送不得携带租户标识");
        assertFalse(detailsCaptor.getValue().containsKey("employeeId"), "客户可见推送不得携带内部任务标识");
        assertFalse(detailsCaptor.getValue().containsKey("pushChannels"), "客户可见推送不得携带通道配置");
        assertFalse(detailsCaptor.getValue().containsKey("triggerSource"), "客户可见推送不得携带触发来源");
        assertFalse(detailsCaptor.getValue().containsKey("sql"), "客户可见推送不得携带生成 SQL");
        ArgumentCaptor<DigitalEmployeeRunLog> runLogCaptor = ArgumentCaptor.forClass(DigitalEmployeeRunLog.class);
        Mockito.verify(runLogRepository).save(runLogCaptor.capture());
        assertEquals(1, runLogCaptor.getValue().getPushDeliveryStatus());
        assertTrue(runLogCaptor.getValue().getPushDeliveryDetail().contains("钉钉=成功"));
    }

    @Test
    void shouldFallbackToTenantDefaultChannelsWhenEmployeeChannelsEmpty() {
        DigitalEmployeeRepository employeeRepository = Mockito.mock(DigitalEmployeeRepository.class);
        DigitalEmployeeRunLogRepository runLogRepository = Mockito.mock(DigitalEmployeeRunLogRepository.class);
        AgentPluginExecutor pluginExecutor = Mockito.mock(AgentPluginExecutor.class);
        ResultRefiner resultRefiner = Mockito.mock(ResultRefiner.class);
        PageParamResolver pageParamResolver = Mockito.mock(PageParamResolver.class);
        OpsAlertService opsAlertService = Mockito.mock(OpsAlertService.class);
        TenantRepository tenantRepository = Mockito.mock(TenantRepository.class);

        DigitalEmployee employee = new DigitalEmployee();
        employee.setId(11L);
        employee.setTenantId("TENANT_E");
        employee.setEmployeeCode("EMP005");
        employee.setEmployeeName("租户默认通道助手");
        employee.setScenario("库存日报");
        employee.setDefaultQuestion("统计昨日库存");
        employee.setStatus(1);
        employee.setScheduleEnabled(1);
        employee.setScheduleCron("0 0 8 * * ?");
        employee.setPushEnabled(1);
        employee.setPushChannels(null);
        employee.setPushMaxRows(1);
        employee.setIsDeleted(0);

        TenantInfo tenant = new TenantInfo();
        tenant.setTenantId("TENANT_E");
        tenant.setNotificationChannels("webhook");

        when(employeeRepository.findByIdAndIsDeleted(eq(11L), eq(0))).thenReturn(Optional.of(employee));
        when(tenantRepository.findByTenantIdAndIsDeleted(eq("TENANT_E"), eq(0))).thenReturn(Optional.of(tenant));
        when(pluginExecutor.execute(eq(SmartSqlExecutor.PLUGIN_ID), any(AgentExecutionContext.class),
                any(AgentRunControl.class), any(SqlQueryTask.class), eq(SqlExecutionResult.class)))
                .thenReturn(SqlExecutionResult.success("SELECT sku, qty FROM t_stock LIMIT 100", List.of(Map.of("sku", "SKU-1", "qty", 18))));
        when(resultRefiner.refine(any(AgentExecutionContext.class), anyString(), any(SqlExecutionResult.class)))
                .thenReturn("库存结果已生成");
        when(runLogRepository.save(any(DigitalEmployeeRunLog.class))).thenAnswer(invocation -> {
            DigitalEmployeeRunLog log = invocation.getArgument(0);
            log.setId(103L);
            return log;
        });
        when(employeeRepository.save(any(DigitalEmployee.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(opsAlertService.sendAlertToChannelsWithResult(anyString(), anyString(), anyMap(), anyList(), anyString()))
                .thenReturn(AlertDispatchResult.completed(true, List.of(
                        AlertDispatchChannelResult.success("webhook", 200)
                )));

        DigitalEmployeeService service = new DigitalEmployeeService(
                employeeRepository,
                runLogRepository,
                pluginExecutor,
                resultRefiner,
                pageParamResolver,
                opsAlertService,
                tenantRepository
        );

        service.runScheduled(11L, java.time.LocalDateTime.of(2026, 4, 15, 8, 0, 0));

        ArgumentCaptor<List<String>> channelsCaptor = ArgumentCaptor.forClass(List.class);
        Mockito.verify(opsAlertService).sendAlertToChannelsWithResult(anyString(), anyString(), anyMap(), channelsCaptor.capture(), eq("INFO"));
        assertEquals(List.of("webhook"), channelsCaptor.getValue());
    }

    @Test
    void shouldPropagatePhysicalBillingFailureFromPluginGateway() {
        DigitalEmployeeRepository employeeRepository = Mockito.mock(DigitalEmployeeRepository.class);
        DigitalEmployeeRunLogRepository runLogRepository = Mockito.mock(DigitalEmployeeRunLogRepository.class);
        AgentPluginExecutor pluginExecutor = Mockito.mock(AgentPluginExecutor.class);
        ResultRefiner resultRefiner = Mockito.mock(ResultRefiner.class);
        PageParamResolver pageParamResolver = Mockito.mock(PageParamResolver.class);
        OpsAlertService opsAlertService = Mockito.mock(OpsAlertService.class);
        TenantRepository tenantRepository = Mockito.mock(TenantRepository.class);

        DigitalEmployee employee = new DigitalEmployee();
        employee.setId(12L);
        employee.setTenantId("TENANT_F");
        employee.setEmployeeCode("EMP006");
        employee.setEmployeeName("对账助手");
        employee.setDefaultQuestion("统计昨日销售额");
        employee.setStatus(1);
        employee.setIsDeleted(0);

        when(employeeRepository.findByIdAndIsDeleted(eq(12L), eq(0))).thenReturn(Optional.of(employee));
        PhysicalBillingException billingException = new PhysicalBillingException("计费结果不确定");
        when(pluginExecutor.execute(eq(SmartSqlExecutor.PLUGIN_ID), any(AgentExecutionContext.class),
                any(AgentRunControl.class), any(SqlQueryTask.class), eq(SqlExecutionResult.class)))
                .thenThrow(new AgentPluginException(AgentPluginFailureReason.PLUGIN_FAILED, "Agent 插件执行失败", billingException));

        DigitalEmployeeService service = new DigitalEmployeeService(
                employeeRepository,
                runLogRepository,
                pluginExecutor,
                resultRefiner,
                pageParamResolver,
                opsAlertService,
                tenantRepository
        );

        PhysicalBillingException thrown = assertThrows(PhysicalBillingException.class,
                () -> service.run(12L, new DigitalEmployeeRunRequest()));
        assertEquals("计费结果不确定", thrown.getMessage());
        Mockito.verifyNoInteractions(runLogRepository);
    }

    @Test
    void shouldIsolateTenantContextWithoutLeakingAdminUserIdOrConversationId() {
        DigitalEmployeeRepository employeeRepository = Mockito.mock(DigitalEmployeeRepository.class);
        DigitalEmployeeRunLogRepository runLogRepository = Mockito.mock(DigitalEmployeeRunLogRepository.class);
        AgentPluginExecutor pluginExecutor = Mockito.mock(AgentPluginExecutor.class);
        ResultRefiner resultRefiner = Mockito.mock(ResultRefiner.class);
        PageParamResolver pageParamResolver = Mockito.mock(PageParamResolver.class);
        OpsAlertService opsAlertService = Mockito.mock(OpsAlertService.class);
        TenantRepository tenantRepository = Mockito.mock(TenantRepository.class);

        DigitalEmployee employee = new DigitalEmployee();
        employee.setId(13L);
        employee.setTenantId("TENANT_TARGET");
        employee.setEmployeeCode("EMP013");
        employee.setEmployeeName("上下文隔离助手");
        employee.setDefaultQuestion("统计订单数");
        employee.setStatus(1);
        employee.setIsDeleted(0);

        AtomicReference<String> capturedTenant = new AtomicReference<>();
        AtomicReference<Long> capturedUserId = new AtomicReference<>(999L);
        AtomicReference<String> capturedConvId = new AtomicReference<>("dirty");

        when(employeeRepository.findByIdAndIsDeleted(eq(13L), eq(0))).thenReturn(Optional.of(employee));
        when(pluginExecutor.execute(eq(SmartSqlExecutor.PLUGIN_ID), any(AgentExecutionContext.class),
                any(AgentRunControl.class), any(SqlQueryTask.class), eq(SqlExecutionResult.class)))
                .thenAnswer(invocation -> {
                    capturedTenant.set(TenantContext.getTenantId());
                    capturedUserId.set(TenantContext.getUserId());
                    capturedConvId.set(TenantContext.getConversationId());
                    return SqlExecutionResult.success("SELECT COUNT(*) AS cnt FROM orders LIMIT 100", List.of(Map.of("cnt", 5)));
                });
        when(resultRefiner.refine(any(AgentExecutionContext.class), anyString(), any(SqlExecutionResult.class)))
                .thenReturn("订单数为 5");
        when(runLogRepository.save(any(DigitalEmployeeRunLog.class))).thenAnswer(invocation -> {
            DigitalEmployeeRunLog log = invocation.getArgument(0);
            log.setId(113L);
            return log;
        });
        when(employeeRepository.save(any(DigitalEmployee.class))).thenAnswer(invocation -> invocation.getArgument(0));

        TenantContext.setSessionInfo(new SessionInfo("ADMIN_TENANT", 888L));
        TenantContext.setConversationId("admin-conv-1");

        DigitalEmployeeService service = new DigitalEmployeeService(
                employeeRepository, runLogRepository, pluginExecutor, resultRefiner,
                pageParamResolver, opsAlertService, tenantRepository);
        service.run(13L, new DigitalEmployeeRunRequest());

        assertEquals("TENANT_TARGET", capturedTenant.get());
        assertNull(capturedUserId.get(), "手动执行数字员工不得携带管理员 userId");
        assertNull(capturedConvId.get(), "手动执行数字员工不得携带管理员 conversationId");
        assertEquals("ADMIN_TENANT", TenantContext.getTenantId(), "执行结束后必须精确还原调用方租户");
        assertEquals(888L, TenantContext.getUserId(), "执行结束后必须精确还原调用方 userId");
        assertEquals("admin-conv-1", TenantContext.getConversationId(), "执行结束后必须精确还原 conversationId");
    }

    @Test
    void shouldForceManualTriggerSourceEvenIfClientSpoofsScheduled() {
        DigitalEmployeeRepository employeeRepository = Mockito.mock(DigitalEmployeeRepository.class);
        DigitalEmployeeRunLogRepository runLogRepository = Mockito.mock(DigitalEmployeeRunLogRepository.class);
        AgentPluginExecutor pluginExecutor = Mockito.mock(AgentPluginExecutor.class);
        ResultRefiner resultRefiner = Mockito.mock(ResultRefiner.class);
        PageParamResolver pageParamResolver = Mockito.mock(PageParamResolver.class);
        OpsAlertService opsAlertService = Mockito.mock(OpsAlertService.class);
        TenantRepository tenantRepository = Mockito.mock(TenantRepository.class);

        DigitalEmployee employee = new DigitalEmployee();
        employee.setId(14L);
        employee.setTenantId("TENANT_G");
        employee.setEmployeeCode("EMP014");
        employee.setEmployeeName("防伪造助手");
        employee.setDefaultQuestion("统计订单数");
        employee.setStatus(1);
        employee.setAlertEnabled(1);
        employee.setAlertRuleType("RESULT_ROWS_GT");
        employee.setAlertThreshold(0);
        employee.setPushEnabled(1);
        employee.setPushChannels("dingtalk");
        employee.setIsDeleted(0);

        when(employeeRepository.findByIdAndIsDeleted(eq(14L), eq(0))).thenReturn(Optional.of(employee));
        when(pluginExecutor.execute(eq(SmartSqlExecutor.PLUGIN_ID), any(AgentExecutionContext.class),
                any(AgentRunControl.class), any(SqlQueryTask.class), eq(SqlExecutionResult.class)))
                .thenReturn(SqlExecutionResult.success("SELECT COUNT(*) AS cnt FROM orders LIMIT 100", List.of(Map.of("cnt", 9))));
        when(resultRefiner.refine(any(AgentExecutionContext.class), anyString(), any(SqlExecutionResult.class)))
                .thenReturn("共 9 条");
        when(runLogRepository.save(any(DigitalEmployeeRunLog.class))).thenAnswer(invocation -> {
            DigitalEmployeeRunLog log = invocation.getArgument(0);
            log.setId(114L);
            return log;
        });
        when(employeeRepository.save(any(DigitalEmployee.class))).thenAnswer(invocation -> invocation.getArgument(0));

        DigitalEmployeeRunRequest request = new DigitalEmployeeRunRequest();
        request.setTriggerSource("SCHEDULED");

        DigitalEmployeeService service = new DigitalEmployeeService(
                employeeRepository, runLogRepository, pluginExecutor, resultRefiner,
                pageParamResolver, opsAlertService, tenantRepository);
        DigitalEmployeeRunResult result = service.run(14L, request);

        assertEquals("MANUAL", result.getTriggerSource());
        Mockito.verifyNoInteractions(opsAlertService);
    }

    @Test
    void shouldPreventSecondOrderTemplateInjectionAndStripInternalVariablesInCustomerPush() {
        DigitalEmployeeRepository employeeRepository = Mockito.mock(DigitalEmployeeRepository.class);
        DigitalEmployeeRunLogRepository runLogRepository = Mockito.mock(DigitalEmployeeRunLogRepository.class);
        AgentPluginExecutor pluginExecutor = Mockito.mock(AgentPluginExecutor.class);
        ResultRefiner resultRefiner = Mockito.mock(ResultRefiner.class);
        PageParamResolver pageParamResolver = Mockito.mock(PageParamResolver.class);
        OpsAlertService opsAlertService = Mockito.mock(OpsAlertService.class);
        TenantRepository tenantRepository = Mockito.mock(TenantRepository.class);

        DigitalEmployee employee = new DigitalEmployee();
        employee.setId(15L);
        employee.setTenantId("SECRET_TENANT");
        employee.setEmployeeCode("EMP015");
        employee.setEmployeeName("安全推送助手");
        employee.setScenario("经营日报");
        employee.setDefaultQuestion("统计销售额 {sql}");
        employee.setStatus(1);
        employee.setScheduleEnabled(1);
        employee.setScheduleCron("0 0 8 * * ?");
        employee.setPushEnabled(1);
        employee.setPushChannels("dingtalk");
        employee.setPushMaxRows(2);
        employee.setPushTitleTemplate("{employeeName} - {tenantId} - {sql} - {pushChannels}");
        employee.setPushMessageTemplate("问题：{question}；摘要：{answer}");
        employee.setIsDeleted(0);

        when(employeeRepository.findByIdAndIsDeleted(eq(15L), eq(0))).thenReturn(Optional.of(employee));
        when(pluginExecutor.execute(eq(SmartSqlExecutor.PLUGIN_ID), any(AgentExecutionContext.class),
                any(AgentRunControl.class), any(SqlQueryTask.class), eq(SqlExecutionResult.class)))
                .thenReturn(SqlExecutionResult.success(
                        "SELECT secret_col FROM internal_table WHERE tenant_id='SECRET_TENANT' LIMIT 100",
                        List.of(Map.of("amount", 100))
                ));
        when(resultRefiner.refine(any(AgentExecutionContext.class), anyString(), any(SqlExecutionResult.class)))
                .thenReturn("销售额 $100 \\ok，占位符 {employeeName} {sql} {tenantId}");
        when(runLogRepository.save(any(DigitalEmployeeRunLog.class))).thenAnswer(invocation -> {
            DigitalEmployeeRunLog log = invocation.getArgument(0);
            log.setId(115L);
            return log;
        });
        when(employeeRepository.save(any(DigitalEmployee.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(opsAlertService.sendAlertToChannelsWithResult(anyString(), anyString(), anyMap(), anyList(), anyString()))
                .thenReturn(AlertDispatchResult.completed(true, List.of(
                        AlertDispatchChannelResult.success("dingtalk", 200)
                )));

        DigitalEmployeeService service = new DigitalEmployeeService(
                employeeRepository, runLogRepository, pluginExecutor, resultRefiner,
                pageParamResolver, opsAlertService, tenantRepository);
        service.runScheduled(15L, java.time.LocalDateTime.of(2026, 4, 16, 8, 0, 0));

        ArgumentCaptor<String> titleCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> messageCaptor = ArgumentCaptor.forClass(String.class);
        Mockito.verify(opsAlertService).sendAlertToChannelsWithResult(
                titleCaptor.capture(), messageCaptor.capture(), anyMap(), anyList(), eq("INFO"));
        assertFalse(titleCaptor.getValue().contains("SECRET_TENANT"), "不得替换 tenantId");
        assertFalse(titleCaptor.getValue().contains("internal_table"), "不得替换 sql");
        assertFalse(titleCaptor.getValue().contains("dingtalk"), "不得替换 pushChannels");
        assertFalse(messageCaptor.getValue().contains("internal_table"), "answer 中的 {sql} 不得触发二阶注入");
        assertFalse(messageCaptor.getValue().contains("SECRET_TENANT"), "answer 中的 {tenantId} 不得触发二阶注入");
        assertTrue(messageCaptor.getValue().contains("$100 \\ok"), "含 $ 与反斜杠的答案必须原样保留");
        assertTrue(messageCaptor.getValue().contains("{employeeName}"), "二阶占位符不得被再次替换");
    }

    @Test
    void shouldExecuteLlmOutsideShortWriteTransaction() {
        DigitalEmployeeRepository employeeRepository = Mockito.mock(DigitalEmployeeRepository.class);
        DigitalEmployeeRunLogRepository runLogRepository = Mockito.mock(DigitalEmployeeRunLogRepository.class);
        AgentPluginExecutor pluginExecutor = Mockito.mock(AgentPluginExecutor.class);
        ResultRefiner resultRefiner = Mockito.mock(ResultRefiner.class);
        PageParamResolver pageParamResolver = Mockito.mock(PageParamResolver.class);
        OpsAlertService opsAlertService = Mockito.mock(OpsAlertService.class);
        TenantRepository tenantRepository = Mockito.mock(TenantRepository.class);
        PlatformTransactionManager txManager = Mockito.mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any(TransactionDefinition.class))).thenReturn(new SimpleTransactionStatus());

        ObjectProvider<PlatformTransactionManager> txProvider = new ObjectProvider<>() {
            @Override
            public PlatformTransactionManager getObject() {
                return txManager;
            }

            @Override
            public PlatformTransactionManager getIfAvailable() {
                return txManager;
            }
        };

        DigitalEmployee employee = new DigitalEmployee();
        employee.setId(16L);
        employee.setTenantId("TENANT_TX");
        employee.setEmployeeCode("EMP016");
        employee.setEmployeeName("短事务助手");
        employee.setDefaultQuestion("统计订单");
        employee.setStatus(1);
        employee.setIsDeleted(0);

        when(employeeRepository.findByIdAndIsDeleted(eq(16L), eq(0))).thenReturn(Optional.of(employee));
        when(pluginExecutor.execute(eq(SmartSqlExecutor.PLUGIN_ID), any(AgentExecutionContext.class),
                any(AgentRunControl.class), any(SqlQueryTask.class), eq(SqlExecutionResult.class)))
                .thenReturn(SqlExecutionResult.success("SELECT 1 LIMIT 1", List.of(Map.of("v", 1))));
        when(resultRefiner.refine(any(AgentExecutionContext.class), anyString(), any(SqlExecutionResult.class)))
                .thenReturn("结果 1");
        when(runLogRepository.save(any(DigitalEmployeeRunLog.class))).thenAnswer(invocation -> {
            DigitalEmployeeRunLog log = invocation.getArgument(0);
            log.setId(116L);
            return log;
        });
        when(employeeRepository.save(any(DigitalEmployee.class))).thenAnswer(invocation -> invocation.getArgument(0));

        DigitalEmployeeService service = new DigitalEmployeeService(
                employeeRepository, runLogRepository, pluginExecutor, resultRefiner,
                pageParamResolver, opsAlertService, tenantRepository, txProvider);
        service.run(16L, new DigitalEmployeeRunRequest());

        InOrder order = Mockito.inOrder(pluginExecutor, resultRefiner, txManager, runLogRepository);
        order.verify(pluginExecutor).execute(eq(SmartSqlExecutor.PLUGIN_ID), any(), any(), any(), eq(SqlExecutionResult.class));
        order.verify(resultRefiner).refine(any(), anyString(), any());
        order.verify(txManager).getTransaction(any(TransactionDefinition.class));
        order.verify(runLogRepository).save(any(DigitalEmployeeRunLog.class));
        order.verify(txManager).commit(any());
    }

    @Test
    void shouldFilterEmployeesAndOverviewOnDatabaseSide() {
        DigitalEmployeeRepository employeeRepository = Mockito.mock(DigitalEmployeeRepository.class);
        DigitalEmployeeRunLogRepository runLogRepository = Mockito.mock(DigitalEmployeeRunLogRepository.class);
        AgentPluginExecutor pluginExecutor = Mockito.mock(AgentPluginExecutor.class);
        ResultRefiner resultRefiner = Mockito.mock(ResultRefiner.class);
        PageParamResolver pageParamResolver = Mockito.mock(PageParamResolver.class);
        OpsAlertService opsAlertService = Mockito.mock(OpsAlertService.class);
        TenantRepository tenantRepository = Mockito.mock(TenantRepository.class);

        when(employeeRepository.searchEmployees(eq(0), eq("TENANT_A"), eq(1), eq("order\\_100\\%")))
                .thenReturn(List.of());
        when(employeeRepository.findByIsDeletedAndTenantId(eq(0), eq("TENANT_A")))
                .thenReturn(List.of());
        when(runLogRepository.countInWindow(eq("TENANT_A"), any(), any())).thenReturn(0L);
        when(runLogRepository.countSuccessInWindow(eq("TENANT_A"), any(), any())).thenReturn(0L);
        when(runLogRepository.findTopRunEmployees(eq("TENANT_A"), any(), any(), eq(5))).thenReturn(List.of());

        DigitalEmployeeService service = new DigitalEmployeeService(
                employeeRepository, runLogRepository, pluginExecutor, resultRefiner,
                pageParamResolver, opsAlertService, tenantRepository);

        service.listEmployees("TENANT_A", "order_100%", 1);
        service.overview("TENANT_A", 24);

        Mockito.verify(employeeRepository).searchEmployees(0, "TENANT_A", 1, "order\\_100\\%");
        Mockito.verify(employeeRepository).findByIsDeletedAndTenantId(0, "TENANT_A");
        Mockito.verify(employeeRepository, Mockito.never()).findByIsDeleted(0);
    }
}
