package com.lingsql.agent.tool;

import com.lingsql.agent.knowledge.KnowledgeReferenceRenderer;
import com.lingsql.agent.orchestration.AgentCallerType;
import com.lingsql.agent.orchestration.AgentExecutionContext;
import com.lingsql.agent.orchestration.AgentRunControl;
import com.lingsql.agent.orchestration.AgentRunPolicy;
import com.lingsql.agent.plugin.AgentPluginExecutor;
import com.lingsql.agent.plugin.CalculateMetricPlugin;
import com.lingsql.agent.plugin.KnowledgeRetrievePlugin;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 声明式工具提供者：把内置插件暴露为 Spring AI ToolCallback。
 *
 * <p>安全边界：</p>
 * <ul>
 *     <li>调用统一经过 {@link AgentPluginExecutor} 网关，受策略白名单、租户插件授权、
 *     预算、截止时间与调用 Outbox 约束。</li>
 *     <li>租户标识严禁作为 LLM 可控工具入参暴露，必须由服务端通过 Spring AI {@link ToolContext}
 *     注入；缺失或为空时 fail-closed 直接拒绝，防止提示词注入引发跨租户越权访问。</li>
 * </ul>
 *
 * @author 余炘洋
 * @date 2026-10-05
 */
@Service
public class AgentToolProvider {

    /** 服务端 ToolContext 中租户标识键名。 */
    public static final String TENANT_ID_CONTEXT_KEY = "tenantId";
    /** 服务端 ToolContext 中执行标识键名（可选）。 */
    public static final String EXECUTION_ID_CONTEXT_KEY = "executionId";
    /** 服务端 ToolContext 中请求链路标识键名（可选）。 */
    public static final String REQUEST_ID_CONTEXT_KEY = "requestId";

    // 说明：图表映射需要完整受限结果集，无法作为无参工具暴露，必须经插件网关直接使用 chart_mapper。

    private final AgentPluginExecutor pluginExecutor;

    public AgentToolProvider(AgentPluginExecutor pluginExecutor) {
        this.pluginExecutor = pluginExecutor;
    }

    @Tool(description = "执行受控数值表达式指标计算")
    public String calculateMetric(String expression, ToolContext toolContext) {
        CalculateMetricPlugin.Result result = pluginExecutor.execute(
                CalculateMetricPlugin.PLUGIN_ID,
                toolContext(toolContext, CalculateMetricPlugin.PLUGIN_ID),
                toolControl(CalculateMetricPlugin.PLUGIN_ID),
                new CalculateMetricPlugin.Request(expression, Map.of()),
                CalculateMetricPlugin.Result.class
        );
        return String.valueOf(result.value());
    }

    @Tool(description = "受控知识检索（租户/权限/版本过滤，返回带来源与版本的参考数据）")
    public String knowledgeRetrieve(String query, int maxResults, ToolContext toolContext) {
        KnowledgeRetrievePlugin.Result result = pluginExecutor.execute(
                KnowledgeRetrievePlugin.PLUGIN_ID,
                toolContext(toolContext, KnowledgeRetrievePlugin.PLUGIN_ID),
                toolControl(KnowledgeRetrievePlugin.PLUGIN_ID),
                new KnowledgeRetrievePlugin.Request(query, maxResults),
                KnowledgeRetrievePlugin.Result.class
        );
        if (result == null) {
            return KnowledgeReferenceRenderer.NO_KNOWLEDGE;
        }
        // 说明：有命中时返回带溯源标注的参考数据；无命中时只回状态码，便于调用方区分“无内容”与“无权限/未配置”。
        return KnowledgeReferenceRenderer.hasKnowledge(result)
                ? KnowledgeReferenceRenderer.render(result)
                : result.status();
    }

    private AgentExecutionContext toolContext(ToolContext toolContext, String pluginId) {
        Map<String, Object> contextMap = toolContext == null ? null : toolContext.getContext();
        Object rawTenant = contextMap == null ? null : contextMap.get(TENANT_ID_CONTEXT_KEY);
        String tenantId = rawTenant == null ? null : String.valueOf(rawTenant).trim();
        if (!StringUtils.hasText(tenantId)) {
            throw new IllegalArgumentException("工具调用必须由服务端 ToolContext 显式提供租户标识: " + pluginId);
        }
        String executionId = resolveOptionalContextValue(contextMap, EXECUTION_ID_CONTEXT_KEY);
        String requestId = resolveOptionalContextValue(contextMap, REQUEST_ID_CONTEXT_KEY);
        return new AgentExecutionContext(
                StringUtils.hasText(executionId) ? executionId : UUID.randomUUID().toString(),
                StringUtils.hasText(requestId) ? requestId : UUID.randomUUID().toString(),
                tenantId,
                null,
                null
        );
    }

    private String resolveOptionalContextValue(Map<String, Object> contextMap, String key) {
        if (contextMap == null) {
            return null;
        }
        Object value = contextMap.get(key);
        return value == null ? null : String.valueOf(value).trim();
    }

    private AgentRunControl toolControl(String pluginId) {
        return new AgentRunControl(new AgentRunPolicy(
                Set.of(pluginId), 1, AgentCallerType.SYSTEM, 3, 3, 10_000L));
    }
}
