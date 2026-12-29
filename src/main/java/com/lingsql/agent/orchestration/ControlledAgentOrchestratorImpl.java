package com.lingsql.agent.orchestration;

import com.lingsql.agent.collaboration.AgentRole;
import com.lingsql.agent.entity.AgentApprovalNode;
import com.lingsql.agent.entity.AgentCheckpoint;
import com.lingsql.agent.plugin.AgentPluginException;
import com.lingsql.agent.plugin.AgentPluginExecutor;
import com.lingsql.agent.plugin.ChartMapperPlugin;
import com.lingsql.agent.service.AgentApprovalService;
import com.lingsql.agent.service.AgentCheckpointService;
import com.lingsql.billing.invocation.PhysicalBillingException;
import com.lingsql.chat.model.ChatTraceStep;
import com.lingsql.chat.service.ChatHistoryService;
import com.lingsql.chat.service.ChatMemoryService;
import com.lingsql.common.exception.BizException;
import com.lingsql.common.exception.ErrorCode;
import com.lingsql.config.LingSqlProperties;
import com.lingsql.executor.ResultRefinement;
import com.lingsql.executor.ResultRefiner;
import com.lingsql.executor.SmartSqlExecutor;
import com.lingsql.executor.SqlExecutionResult;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 固定类型化状态机的受控 Agent 编排实现。
 *
 * <p>当前工作流固定为 SQL 架构师、强制 SQL 安全执行链、业务分析师。动态规划不能改变或绕过 SQL 安全顺序。</p>
 *
 * @author 余炘洋
 * @date 2026-08-15
 */
@Slf4j
@Service
public class ControlledAgentOrchestratorImpl implements IControlledAgentOrchestrator {

    private static final String WORKFLOW_VERSION = "text-to-sql-v1";
    private static final String EXECUTION_ERROR_MESSAGE = "SQL 执行失败，请检查查询条件";
    private static final String TENANT_DB_CONFIG_USER_MESSAGE = "当前租户未完成数据源配置，请联系管理员补充数据库连接信息";
    private static final String PENDING_APPROVAL_MESSAGE = "本次查询已提交人工审批，审批通过后由管理员在审批工作台发起续跑。";
    private static final String NO_SCHEMA_MATCH_SQL = "ERROR:NO_SCHEMA_MATCH";
    private static final String NO_SCHEMA_MATCH_INTERNAL_MSG = "未匹配到可用表结构";
    private static final int MIN_SQL_ATTEMPTS = 1;
    private static final int MAX_SQL_ATTEMPTS = 5;
    private static final int DEFAULT_SQL_ATTEMPTS = 3;
    private static final long DEFAULT_RUN_DEADLINE_MS = 120_000L;
    private static final AgentRunPolicy CHART_MAPPER_POLICY = new AgentRunPolicy(
            Set.of(ChartMapperPlugin.PLUGIN_ID),
            1,
            AgentCallerType.SYSTEM,
            1,
            1,
            5_000L
    );

    private final AgentPluginExecutor pluginExecutor;
    private final ResultRefiner resultRefiner;
    private final AgentCheckpointService checkpointService;
    private final AgentApprovalService approvalService;
    private final ObjectMapper objectMapper;
    private final LingSqlProperties properties;
    private final ChatHistoryService chatHistoryService;
    private final ChatMemoryService chatMemoryService;

    /**
     * 兼容构造：用于未装配全局配置与历史服务的单元测试。
     */
    public ControlledAgentOrchestratorImpl(
            AgentPluginExecutor pluginExecutor,
            ResultRefiner resultRefiner,
            AgentCheckpointService checkpointService,
            AgentApprovalService approvalService,
            ObjectMapper objectMapper
    ) {
        this(pluginExecutor, resultRefiner, checkpointService, approvalService, objectMapper,
                new LingSqlProperties(), null, null);
    }

    /**
     * 完整构造：注入受控配置与聊天历史/记忆服务，以支持可配置自愈轮次与审批续跑结果回写。
     */
    @Autowired
    public ControlledAgentOrchestratorImpl(
            AgentPluginExecutor pluginExecutor,
            ResultRefiner resultRefiner,
            AgentCheckpointService checkpointService,
            AgentApprovalService approvalService,
            ObjectMapper objectMapper,
            LingSqlProperties properties,
            ChatHistoryService chatHistoryService,
            ChatMemoryService chatMemoryService
    ) {
        this.pluginExecutor = pluginExecutor;
        this.resultRefiner = resultRefiner;
        this.checkpointService = checkpointService;
        this.approvalService = approvalService;
        this.objectMapper = objectMapper;
        this.properties = properties == null ? new LingSqlProperties() : properties;
        this.chatHistoryService = chatHistoryService;
        this.chatMemoryService = chatMemoryService;
    }

    @Override
    public AgentRunResult run(AgentRunCommand command) {
        validate(command);
        long start = System.currentTimeMillis();
        String executionId = UUID.randomUUID().toString();
        if (command.requireHumanApproval()) {
            return awaitApproval(command, executionId, start);
        }
        return executePipeline(command, executionId, start);
    }

    @Override
    public AgentRunResult resume(AgentResumeCommand command) {
        validateResume(command);
        long start = System.currentTimeMillis();
        AgentCheckpoint checkpoint = checkpointService.latest(command.tenantId(), command.executionId())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "未找到可恢复的检查点"));
        AgentRunStage stage = AgentRunStage.parse(checkpoint.getStage());
        if (!stage.isResumable()) {
            throw new BizException(ErrorCode.CONFLICT, "当前阶段不允许恢复，禁止从安全查询模块之后重新进入");
        }
        AgentApprovalNode approval = approvalService.latest(command.tenantId(), command.executionId())
                .orElseThrow(() -> new BizException(ErrorCode.CONFLICT, "该执行没有人工审批节点，禁止恢复"));
        if (!AgentApprovalService.STATUS_APPROVED.equals(approval.getStatus())) {
            throw new BizException(ErrorCode.CONFLICT, "人工审批未通过，禁止续跑");
        }
        AgentRunCommand original = decodeCommand(checkpoint);
        // 原子抢占续跑权：在触发任何模型调用或 SQL 执行前完成提交，防止并发重复续跑导致双计费与双执行。
        approvalService.claimForResume(approval);
        log.info("人工审批续跑: tenantId={}, executionId={}, approverId={}",
                command.tenantId(), command.executionId(), command.approverId());
        AgentRunResult result = executePipeline(original, command.executionId(), start);
        checkpointService.save(command.tenantId(), command.executionId(), original.conversationId(),
                AgentRunStage.RESUME_COMPLETED.name(), result.status().name(),
                encodeApprover(command.approverId()));
        writeBackResumedResult(original, result);
        return result;
    }

    private AgentRunResult executePipeline(AgentRunCommand command, String executionId, long start) {
        AgentExecutionContext executionContext = new AgentExecutionContext(
                executionId,
                command.requestId(),
                command.tenantId(),
                command.userId(),
                command.conversationId()
        );
        AgentRunControl runControl = new AgentRunControl(buildRunPolicy());
        SqlExecutionResult executionResult;
        try {
            checkpointService.save(command.tenantId(), executionId, command.conversationId(),
                    AgentRunStage.SQL_ARCHITECT.name(), "DISPATCHED", null);
            executionResult = pluginExecutor.execute(
                    SmartSqlExecutor.PLUGIN_ID,
                    executionContext,
                    runControl,
                    new SqlQueryTask(command.question().trim(), command.requestSource()),
                    SqlExecutionResult.class
            );
        } catch (Exception exception) {
            log.error("Agent 工作流执行失败: executionId={}, requestId={}, tenantId={}, userId={}",
                    executionId, command.requestId(), command.tenantId(), command.userId(), exception);
            checkpointService.save(command.tenantId(), executionId, command.conversationId(),
                    AgentRunStage.SECURE_QUERY.name(), "FAILED", null);
            AgentFailureCode failureCode = resolveFailureCode(exception);
            return buildFailedRun(
                    executionId,
                    buildFailureResult(exception, failureCode),
                    failureCode,
                    start
            );
        }
        AgentFailureCode rawFailureCode = resolveResultFailureCode(executionResult);
        SqlExecutionResult publicResult = sanitizeForUser(executionResult);
        if (publicResult == null || !publicResult.isSuccess()) {
            checkpointService.save(command.tenantId(), executionId, command.conversationId(),
                    AgentRunStage.SECURE_QUERY.name(), "FAILED", null);
            return buildFailedRun(executionId, publicResult, rawFailureCode, start);
        }
        checkpointService.save(command.tenantId(), executionId, command.conversationId(),
                AgentRunStage.SECURE_QUERY.name(), "SUCCEEDED", null);

        Map<String, Object> chartOption = tryBuildChartOption(
                executionContext, command.question().trim(), publicResult.getData());

        ResultRefinement refinement;
        try {
            runControl.assertWithinDeadline();
            refinement = resultRefiner.refineWithMetadata(
                    executionContext,
                    command.question().trim(),
                    publicResult
            );
            runControl.assertWithinDeadline();
        } catch (Exception exception) {
            log.error("Agent 分析阶段执行失败: executionId={}, requestId={}, tenantId={}, userId={}",
                    executionId, command.requestId(), command.tenantId(), command.userId(), exception);
            checkpointService.save(command.tenantId(), executionId, command.conversationId(),
                    AgentRunStage.ANALYST.name(), "FAILED", null);
            AgentFailureCode failureCode = resolveFailureCode(exception);
            return buildFailedRun(
                    executionId,
                    buildFailureResult(exception, failureCode),
                    failureCode,
                    start
            );
        }
        List<ChatTraceStep> trace = appendAnalystTrace(publicResult, refinement);
        AgentRunStatus status = refinement.success()
                ? AgentRunStatus.SUCCEEDED
                : AgentRunStatus.SUCCEEDED_WITH_DEGRADATION;
        checkpointService.save(command.tenantId(), executionId, command.conversationId(),
                AgentRunStage.ANALYST.name(), status.name(), null);
        return new AgentRunResult(
                executionId,
                WORKFLOW_VERSION,
                status,
                refinement.answer(),
                publicResult.getSql(),
                publicResult.getData(),
                trace,
                null,
                System.currentTimeMillis() - start,
                chartOption
        );
    }

    /**
     * 按配置动态构造受控运行策略，确保 1–5 轮自愈配置不被硬编码截断。
     */
    private AgentRunPolicy buildRunPolicy() {
        return new AgentRunPolicy(
                Set.of(SmartSqlExecutor.PLUGIN_ID),
                1,
                AgentCallerType.SYSTEM,
                3,
                resolveMaxSqlAttempts(),
                DEFAULT_RUN_DEADLINE_MS
        );
    }

    private int resolveMaxSqlAttempts() {
        if (properties == null || properties.getSqlExecution() == null) {
            return DEFAULT_SQL_ATTEMPTS;
        }
        int configured = properties.getSqlExecution().getSelfHealingMaxAttempts();
        return Math.max(MIN_SQL_ATTEMPTS, Math.min(MAX_SQL_ATTEMPTS, configured));
    }

    /**
     * 尝试经受控插件网关调用 {@code chart_mapper} 生成服务端图表配置。
     *
     * <p>未授权、结果不具备图表结构或插件异常时静默降级为 null，绝不阻断问答主链。</p>
     */
    private Map<String, Object> tryBuildChartOption(AgentExecutionContext context,
                                                    String question,
                                                    List<Map<String, Object>> data) {
        if (data == null || data.isEmpty()) {
            return null;
        }
        Map<String, Object> firstRow = data.stream()
                .filter(row -> row != null && !row.isEmpty())
                .findFirst()
                .orElse(null);
        if (firstRow == null || firstRow.size() < 2) {
            return null;
        }
        try {
            String title = question != null && question.length() > 40
                    ? question.substring(0, 40) + "…"
                    : question;
            ChartMapperPlugin.Result mapped = pluginExecutor.execute(
                    ChartMapperPlugin.PLUGIN_ID,
                    context,
                    new AgentRunControl(CHART_MAPPER_POLICY),
                    new ChartMapperPlugin.Request(title, "bar", data),
                    ChartMapperPlugin.Result.class
            );
            if (mapped == null || !mapped.success() || mapped.option() == null || mapped.option().isEmpty()) {
                return null;
            }
            return mapped.option();
        } catch (Exception ex) {
            log.debug("图表映射插件未生效或已降级: tenantId={}, executionId={}, reason={}",
                    context.tenantId(), context.executionId(), ex.getMessage());
            return null;
        }
    }

    /**
     * 审批续跑完成后回写原用户的聊天历史与会话记忆，确保用户端可见审批后的最终结果。
     */
    private void writeBackResumedResult(AgentRunCommand original, AgentRunResult result) {
        if (original == null || result == null || original.userId() == null) {
            return;
        }
        if (result.querySucceeded() && chatMemoryService != null) {
            try {
                chatMemoryService.saveSuccessExchange(
                        original.tenantId(),
                        original.userId(),
                        original.conversationId(),
                        original.question(),
                        result.answer(),
                        result.sql(),
                        result.data()
                );
            } catch (Exception ex) {
                log.warn("审批续跑回写会话记忆失败（已忽略）: tenantId={}, executionId={}, reason={}",
                        original.tenantId(), result.executionId(), ex.getMessage());
            }
        }
        if (chatHistoryService != null) {
            try {
                chatHistoryService.saveHistory(
                        original.tenantId(),
                        original.userId(),
                        original.conversationId(),
                        original.question(),
                        result.answer(),
                        result.sql(),
                        result.data(),
                        result.trace(),
                        result.chartOption()
                );
            } catch (Exception ex) {
                log.warn("审批续跑回写聊天历史失败（已忽略）: tenantId={}, executionId={}, reason={}",
                        original.tenantId(), result.executionId(), ex.getMessage());
            }
        }
    }

    private void validate(AgentRunCommand command) {
        if (command == null
                || !StringUtils.hasText(command.tenantId())
                || !StringUtils.hasText(command.question())
                || !StringUtils.hasText(command.requestSource())
                || !StringUtils.hasText(command.requestId())) {
            throw new BizException(ErrorCode.INVALID_PARAM, "Agent 运行上下文不完整");
        }
    }

    /**
     * 进入人工审批等待。
     *
     * <p>审批通过前不调用任何模型，也不执行 SQL；检查点保存续跑所需的最小上下文。</p>
     *
     * @param command     运行命令
     * @param executionId 执行标识
     * @param start       起始时间
     * @return 待审批结果
     * @author 余炘洋
     * @date 2026-10-17
     */
    private AgentRunResult awaitApproval(AgentRunCommand command, String executionId, long start) {
        approvalService.requestApproval(command.tenantId(), executionId, AgentRunStage.APPROVAL_REQUESTED);
        checkpointService.save(command.tenantId(), executionId, command.conversationId(),
                AgentRunStage.APPROVAL_REQUESTED.name(), AgentApprovalService.STATUS_PENDING,
                encodePayload(command));
        List<ChatTraceStep> trace = List.of(
                new ChatTraceStep("THOUGHT", "接收用户问题", "系统已接收问题并识别为需要人工审批的查询。", "SUCCESS", 1),
                new ChatTraceStep("OBSERVATION", "等待人工审批", "审批通过前不会调用模型，也不会执行任何 SQL。", "SUCCESS", 1),
                new ChatTraceStep("FINAL", "已提交人工审批", PENDING_APPROVAL_MESSAGE, "SUCCESS", 1)
        );
        return new AgentRunResult(
                executionId,
                WORKFLOW_VERSION,
                AgentRunStatus.PENDING_APPROVAL,
                PENDING_APPROVAL_MESSAGE,
                null,
                List.of(),
                trace,
                null,
                System.currentTimeMillis() - start,
                null
        );
    }

    private void validateResume(AgentResumeCommand command) {
        if (command == null
                || !StringUtils.hasText(command.tenantId())
                || !StringUtils.hasText(command.executionId())) {
            throw new BizException(ErrorCode.INVALID_PARAM, "续跑上下文不完整");
        }
    }

    private String encodePayload(AgentRunCommand command) {
        try {
            return objectMapper.writeValueAsString(new ApprovalPayload(
                    command.question(),
                    command.requestSource(),
                    command.requestId(),
                    command.userId(),
                    command.conversationId()
            ));
        } catch (Exception exception) {
            throw new BizException(ErrorCode.SYSTEM_ERROR, "审批载荷写入失败", exception);
        }
    }

    private AgentRunCommand decodeCommand(AgentCheckpoint checkpoint) {
        String payload = checkpoint.getPayloadJson();
        if (!StringUtils.hasText(payload)) {
            throw new BizException(ErrorCode.CONFLICT, "审批检查点缺少运行命令，禁止恢复");
        }
        try {
            ApprovalPayload decoded = objectMapper.readValue(payload, ApprovalPayload.class);
            if (!StringUtils.hasText(decoded.question()) || !StringUtils.hasText(decoded.requestSource())) {
                throw new BizException(ErrorCode.CONFLICT, "审批检查点载荷不完整，禁止恢复");
            }
            return new AgentRunCommand(
                    checkpoint.getTenantId(),
                    decoded.userId(),
                    decoded.conversationId(),
                    decoded.question(),
                    decoded.requestSource(),
                    decoded.requestId()
            );
        } catch (BizException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new BizException(ErrorCode.CONFLICT, "审批检查点载荷无法解析，禁止恢复", exception);
        }
    }

    private String encodeApprover(String approverId) {
        try {
            return objectMapper.writeValueAsString(Map.of("approverId", approverId == null ? "" : approverId));
        } catch (Exception exception) {
            log.warn("续跑审批人记录失败: {}", exception.getMessage());
            return null;
        }
    }

    /**
     * 审批检查点载荷：只保存续跑必需的最小上下文，不包含任何凭据或查询结果。
     */
    private record ApprovalPayload(String question, String requestSource, String requestId,
                                   Long userId, String conversationId) {
    }

    private AgentRunResult buildFailedRun(
            String executionId,
            SqlExecutionResult result,
            AgentFailureCode classifiedFailure,
            long start
    ) {
        AgentFailureCode failureCode = result != null && TENANT_DB_CONFIG_USER_MESSAGE.equals(result.getErrorMessage())
                ? AgentFailureCode.TENANT_DATABASE_NOT_CONFIGURED
                : (classifiedFailure == null ? AgentFailureCode.INTERNAL_ERROR : classifiedFailure);
        String message = resolvePublicFailureMessage(failureCode);
        String sql = "ERROR:" + message;
        List<ChatTraceStep> trace = result == null || result.getTrace() == null || result.getTrace().isEmpty()
                ? buildFailureTrace(failureCode, message)
                : result.getTrace();
        return new AgentRunResult(
                executionId,
                WORKFLOW_VERSION,
                AgentRunStatus.FAILED,
                message,
                sql,
                List.of(),
                trace,
                failureCode,
                System.currentTimeMillis() - start,
                null
        );
    }

    /**
     * 客户可见失败文案白名单映射：只输出受控业务引导，严禁透出 Prompt、CoT、堆栈或底层数据库异常。
     */
    private String resolvePublicFailureMessage(AgentFailureCode failureCode) {
        if (failureCode == null) {
            return EXECUTION_ERROR_MESSAGE;
        }
        return switch (failureCode) {
            case TENANT_DATABASE_NOT_CONFIGURED -> TENANT_DB_CONFIG_USER_MESSAGE;
            case SECURITY_WRITE_BLOCKED -> "当前平台仅支持只读查询，写操作已被安全策略拦截";
            case SECURITY_TENANT_SCOPE_BLOCKED -> "查询未满足租户数据隔离要求，已被安全策略拦截";
            case SECURITY_ALLOWLIST_BLOCKED -> "查询涉及未授权的表或字段，已被安全策略拦截";
            case SECURITY_VIOLATION -> "检测到疑似不安全指令，请使用业务语言重新描述查询需求";
            case BILLING_SETTLEMENT_FAILED -> "当前租户模型配额不足或计费校验未通过，请联系管理员处理";
            case MODEL_UNAVAILABLE -> "当前模型服务暂时不可用，请稍后重试或联系管理员检查模型配置";
            case DEADLINE_EXCEEDED -> "查询处理超时，请缩小查询范围后重试";
            case BUDGET_EXHAUSTED -> "本次查询已超出执行预算上限，请拆分问题后重试";
            case PLUGIN_POLICY_DENIED -> "当前查询涉及未授权的能力插件，请联系管理员检查授权配置";
            case NO_SCHEMA_MATCH -> "未在当前已同步的数据表中找到匹配的业务结构，请补充更明确的表或指标名称";
            case INVALID_REQUEST -> "请求参数不完整，请补充后重试";
            case AUDIT_PERSIST_FAILED, PLUGIN_EXECUTION_FAILED, SQL_EXECUTION_FAILED, INTERNAL_ERROR -> EXECUTION_ERROR_MESSAGE;
        };
    }

    private AgentFailureCode resolveResultFailureCode(SqlExecutionResult executionResult) {
        if (executionResult == null || executionResult.isSuccess()) {
            return null;
        }
        if (TENANT_DB_CONFIG_USER_MESSAGE.equals(executionResult.getErrorMessage())) {
            return AgentFailureCode.TENANT_DATABASE_NOT_CONFIGURED;
        }
        if (NO_SCHEMA_MATCH_SQL.equalsIgnoreCase(executionResult.getSql())
                || NO_SCHEMA_MATCH_INTERNAL_MSG.equals(executionResult.getErrorMessage())) {
            return AgentFailureCode.NO_SCHEMA_MATCH;
        }
        return AgentFailureCode.SQL_EXECUTION_FAILED;
    }

    private SqlExecutionResult sanitizeForUser(SqlExecutionResult executionResult) {
        if (executionResult == null || executionResult.isSuccess()) {
            return executionResult;
        }
        if (TENANT_DB_CONFIG_USER_MESSAGE.equals(executionResult.getErrorMessage())) {
            return executionResult;
        }
        return SqlExecutionResult.failure(executionResult.getSql(), EXECUTION_ERROR_MESSAGE, executionResult.getTrace());
    }

    private SqlExecutionResult buildFailureResult(Exception exception, AgentFailureCode failureCode) {
        List<ChatTraceStep> preservedTrace = extractPreservedTrace(exception);
        if (preservedTrace != null && !preservedTrace.isEmpty()) {
            return SqlExecutionResult.failure(null, resolvePublicFailureMessage(failureCode), preservedTrace);
        }
        if (failureCode == AgentFailureCode.TENANT_DATABASE_NOT_CONFIGURED) {
            return SqlExecutionResult.failure(null, TENANT_DB_CONFIG_USER_MESSAGE, buildTenantConfigMissingTrace());
        }
        String message = resolvePublicFailureMessage(failureCode);
        return SqlExecutionResult.failure(null, message, buildFailureTrace(failureCode, message));
    }

    private List<ChatTraceStep> extractPreservedTrace(Throwable exception) {
        Throwable current = exception;
        while (current != null) {
            if (current instanceof AgentSecurityBlockedException securityBlocked
                    && securityBlocked.getTrace() != null
                    && !securityBlocked.getTrace().isEmpty()) {
                return securityBlocked.getTrace();
            }
            current = current.getCause();
        }
        return null;
    }

    private AgentFailureCode resolveFailureCode(Exception exception) {
        Throwable current = exception;
        AgentFailureCode pluginFailure = null;
        while (current != null) {
            if (current instanceof AgentBillingSettlementException
                    || current instanceof PhysicalBillingException) {
                return AgentFailureCode.BILLING_SETTLEMENT_FAILED;
            }
            if (current instanceof AgentAuditPersistenceException) {
                return AgentFailureCode.AUDIT_PERSIST_FAILED;
            }
            if (current instanceof BizException bizException && bizException.getErrorCode() != null) {
                AgentFailureCode mapped = switch (bizException.getErrorCode()) {
                    case TENANT_DB_CONFIG_NOT_FOUND -> AgentFailureCode.TENANT_DATABASE_NOT_CONFIGURED;
                    case SECURITY_WRITE_BLOCKED -> AgentFailureCode.SECURITY_WRITE_BLOCKED;
                    case SECURITY_TENANT_SCOPE_BLOCKED -> AgentFailureCode.SECURITY_TENANT_SCOPE_BLOCKED;
                    case SECURITY_ALLOWLIST_BLOCKED -> AgentFailureCode.SECURITY_ALLOWLIST_BLOCKED;
                    case SECURITY_VIOLATION -> AgentFailureCode.SECURITY_VIOLATION;
                    case MODEL_UNAVAILABLE, MODEL_NOT_FOUND -> AgentFailureCode.MODEL_UNAVAILABLE;
                    case BILLING_BALANCE_INSUFFICIENT, BILLING_QUOTA_EXCEEDED, BILLING_INVALID ->
                            AgentFailureCode.BILLING_SETTLEMENT_FAILED;
                    default -> null;
                };
                if (mapped != null) {
                    return mapped;
                }
            }
            if (current instanceof AgentPluginException pluginException) {
                AgentFailureCode classified = switch (pluginException.getReason()) {
                    case POLICY_DENIED -> AgentFailureCode.PLUGIN_POLICY_DENIED;
                    case BUDGET_EXHAUSTED -> AgentFailureCode.BUDGET_EXHAUSTED;
                    case DEADLINE_EXCEEDED -> AgentFailureCode.DEADLINE_EXCEEDED;
                    case CONTRACT_VIOLATION, PLUGIN_FAILED -> AgentFailureCode.PLUGIN_EXECUTION_FAILED;
                };
                if (pluginException.getReason() != com.lingsql.agent.plugin.AgentPluginFailureReason.PLUGIN_FAILED) {
                    return classified;
                }
                pluginFailure = classified;
            }
            current = current.getCause();
        }
        return pluginFailure == null ? AgentFailureCode.INTERNAL_ERROR : pluginFailure;
    }

    private List<ChatTraceStep> appendAnalystTrace(SqlExecutionResult result, ResultRefinement refinement) {
        List<ChatTraceStep> trace = new ArrayList<>();
        if (result.getTrace() != null) {
            trace.addAll(result.getTrace());
        }
        int attempt = resolveLastAttempt(trace);
        String status = refinement.success() ? "SUCCESS" : "FAILURE";
        String content = refinement.success()
                ? "业务分析师已基于通过审计的查询结果生成面向用户的答复。"
                : "业务分析师未能完成模型答复，系统已使用稳定降级答复。";
        trace.add(new ChatTraceStep(
                "FINAL",
                "业务分析师生成答复",
                content,
                status,
                attempt,
                AgentRole.ANALYST.name(),
                refinement.durationMs()
        ));
        return List.copyOf(trace);
    }

    private int resolveLastAttempt(List<ChatTraceStep> trace) {
        return trace.stream()
                .map(ChatTraceStep::getAttempt)
                .filter(attempt -> attempt != null && attempt > 0)
                .max(Integer::compareTo)
                .orElse(1);
    }

    private List<ChatTraceStep> buildFailureTrace(AgentFailureCode failureCode, String message) {
        if (failureCode == AgentFailureCode.TENANT_DATABASE_NOT_CONFIGURED) {
            return buildTenantConfigMissingTrace();
        }
        if (failureCode == AgentFailureCode.SECURITY_VIOLATION
                || failureCode == AgentFailureCode.SECURITY_WRITE_BLOCKED
                || failureCode == AgentFailureCode.SECURITY_TENANT_SCOPE_BLOCKED
                || failureCode == AgentFailureCode.SECURITY_ALLOWLIST_BLOCKED) {
            return List.of(
                    new ChatTraceStep("THOUGHT", "接收用户问题", "系统已接收问题并准备启动受控查询链路。", "SUCCESS", 1),
                    new ChatTraceStep("OBSERVATION", "安全策略拦截", message, "FAILURE", 1, AgentRole.AUDITOR.name(), null),
                    new ChatTraceStep("FINAL", "结束处理", "本次查询已被安全策略拦截，未执行数据库操作。", "FAILURE", 1, AgentRole.SYSTEM.name(), null)
            );
        }
        if (failureCode == AgentFailureCode.DEADLINE_EXCEEDED
                || failureCode == AgentFailureCode.BUDGET_EXHAUSTED
                || failureCode == AgentFailureCode.BILLING_SETTLEMENT_FAILED
                || failureCode == AgentFailureCode.MODEL_UNAVAILABLE
                || failureCode == AgentFailureCode.PLUGIN_POLICY_DENIED) {
            return List.of(
                    new ChatTraceStep("THOUGHT", "接收用户问题", "系统已接收问题并准备启动受控查询链路。", "SUCCESS", 1),
                    new ChatTraceStep("OBSERVATION", "执行条件未满足", message, "FAILURE", 1, AgentRole.SYSTEM.name(), null),
                    new ChatTraceStep("FINAL", "结束处理", "本次请求未完成，请按提示处理后重试。", "FAILURE", 1, AgentRole.SYSTEM.name(), null)
            );
        }
        return buildFallbackTrace();
    }

    private List<ChatTraceStep> buildFallbackTrace() {
        return List.of(
                new ChatTraceStep("THOUGHT", "接收用户问题", "系统已接收问题并准备启动 SQL 执行链路。", "SUCCESS", 1),
                new ChatTraceStep("OBSERVATION", "执行链路异常", "后端在启动执行链路时发生异常，已返回安全失败提示。", "FAILURE", 1),
                new ChatTraceStep("FINAL", "结束处理", "本次请求未能完成查询，请稍后重试或补充更明确的筛选条件。", "FAILURE", 1)
        );
    }

    private List<ChatTraceStep> buildTenantConfigMissingTrace() {
        return List.of(
                new ChatTraceStep("THOUGHT", "接收用户问题", "系统已接收问题并准备启动 SQL 执行链路。", "SUCCESS", 1),
                new ChatTraceStep("OBSERVATION", "租户数据源未配置", "当前租户尚未完成数据库连接配置，系统未进入 SQL 生成与执行流程。", "FAILURE", 1),
                new ChatTraceStep("FINAL", "结束处理", "请联系管理员补充当前租户的数据源配置后重试。", "FAILURE", 1)
        );
    }
}
