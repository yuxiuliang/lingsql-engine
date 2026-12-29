package com.lingsql.agent.plugin;

import com.lingsql.agent.orchestration.AgentExecutionContext;
import com.lingsql.agent.orchestration.AgentRunControl;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * 统一 Agent 插件执行网关。
 *
 * @author 余炘洋
 * @date 2026-08-15
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentPluginExecutor {

    private final AgentPluginRegistry registry;
    private final com.lingsql.agent.service.PluginInvocationOutboxService pluginInvocationOutboxService;
    private final com.lingsql.agent.service.AgentPluginGrantService pluginGrantService;

    public <I, O> O execute(
            String pluginId,
            AgentExecutionContext context,
            AgentRunControl control,
            I input,
            Class<O> outputType
    ) {
        if (!StringUtils.hasText(pluginId)) {
            throw new AgentPluginException(AgentPluginFailureReason.CONTRACT_VIOLATION, "Agent 插件标识不能为空");
        }
        if (context == null || !StringUtils.hasText(context.tenantId())) {
            throw new AgentPluginException(AgentPluginFailureReason.CONTRACT_VIOLATION,
                    "Agent 插件执行上下文不完整: " + pluginId);
        }
        if (control == null) {
            throw new AgentPluginException(AgentPluginFailureReason.CONTRACT_VIOLATION,
                    "Agent 插件运行控制器不能为空: " + pluginId);
        }
        if (outputType == null) {
            throw new AgentPluginException(AgentPluginFailureReason.CONTRACT_VIOLATION,
                    "Agent 插件输出类型不能为空: " + pluginId);
        }
        IAgentPlugin<?, ?> plugin;
        try {
            plugin = registry.require(pluginId);
        } catch (IllegalArgumentException exception) {
            throw new AgentPluginException(AgentPluginFailureReason.CONTRACT_VIOLATION,
                    exception.getMessage(), exception);
        }
        if (input == null || !plugin.inputType().isInstance(input)) {
            throw new AgentPluginException(AgentPluginFailureReason.CONTRACT_VIOLATION,
                    "Agent 插件输入类型不匹配: " + pluginId);
        }
        if (!plugin.outputType().equals(outputType)) {
            throw new AgentPluginException(AgentPluginFailureReason.CONTRACT_VIOLATION,
                    "Agent 插件输出类型不匹配: " + pluginId);
        }
        assertTenantGrant(pluginId, plugin.descriptor(), context);
        control.beforePlugin(plugin.descriptor());
        try {
            O result = invoke(plugin, context, control, input, outputType);
            control.assertWithinDeadline();
            pluginInvocationOutboxService.record(context.tenantId(), context.executionId(), pluginId, "SUCCEEDED", plugin.descriptor().cost().units());
            return result;
        } catch (AgentPluginException exception) {
            recordFailureOutboxSafely(context, pluginId, plugin.descriptor().cost().units(), exception);
            throw exception;
        } catch (RuntimeException exception) {
            recordFailureOutboxSafely(context, pluginId, plugin.descriptor().cost().units(), exception);
            throw new AgentPluginException(AgentPluginFailureReason.PLUGIN_FAILED,
                    "Agent 插件执行失败: " + pluginId, exception);
        }
    }

    /**
     * 失败路径写 Outbox 时捕获次生存储异常，防止掩盖原始业务/安全/计费主异常。
     */
    private void recordFailureOutboxSafely(AgentExecutionContext context,
                                           String pluginId,
                                           int costUnits,
                                           RuntimeException primaryFailure) {
        try {
            pluginInvocationOutboxService.record(
                    context.tenantId(), context.executionId(), pluginId, "FAILED", costUnits);
        } catch (RuntimeException outboxFailure) {
            log.error("插件失败 Outbox 记录异常（保留原始主异常）: tenantId={}, executionId={}, pluginId={}",
                    context.tenantId(), context.executionId(), pluginId, outboxFailure);
            primaryFailure.addSuppressed(outboxFailure);
        }
    }

    @SuppressWarnings("unchecked")
    private <I, O> O invoke(
            IAgentPlugin<?, ?> plugin,
            AgentExecutionContext context,
            AgentRunControl control,
            I input,
            Class<O> outputType
    ) {
        IAgentPlugin<I, O> typedPlugin = (IAgentPlugin<I, O>) plugin;
        return outputType.cast(typedPlugin.execute(context, control, input));
    }

    /**
     * 校验租户插件授权：受控业务插件必须由租户显式授权，未授权一律拒绝且不消耗预算。
     *
     * <p>系统插件由受控工作流固定调用，不参与租户授权。</p>
     *
     * @param pluginId   插件标识
     * @param descriptor 插件元数据
     * @param context    执行上下文
     * @author 余炘洋
     * @date 2026-10-17
     */
    private void assertTenantGrant(String pluginId, AgentPluginDescriptor descriptor, AgentExecutionContext context) {
        if (descriptor.access() != AgentPluginAccess.ORCHESTRATED) {
            return;
        }
        if (!pluginGrantService.isGranted(context.tenantId(), pluginId)) {
            throw new AgentPluginException(AgentPluginFailureReason.POLICY_DENIED,
                    "租户未授权插件: " + pluginId);
        }
    }
}
