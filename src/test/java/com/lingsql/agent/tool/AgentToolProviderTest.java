package com.lingsql.agent.tool;

import com.lingsql.agent.plugin.AgentPluginException;
import com.lingsql.agent.plugin.AgentPluginExecutor;
import com.lingsql.agent.plugin.AgentPluginRegistry;
import com.lingsql.agent.plugin.CalculateMetricPlugin;
import com.lingsql.agent.plugin.KnowledgeRetrievePlugin;
import com.lingsql.agent.service.AgentPluginGrantService;
import com.lingsql.agent.service.PluginInvocationOutboxService;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * AgentToolProvider 单元测试：强制由服务端 ToolContext 注入租户并统一经过插件网关，严禁向 LLM 暴露 tenantId 入参。
 *
 * @author 余炘洋
 * @date 2026-10-05
 */
class AgentToolProviderTest {

    private final AgentPluginGrantService grantService = mock(AgentPluginGrantService.class);

    private final AgentPluginExecutor pluginExecutor = new AgentPluginExecutor(
            new AgentPluginRegistry(List.of(
                    new CalculateMetricPlugin(),
                    new KnowledgeRetrievePlugin(List.of()))),
            mock(PluginInvocationOutboxService.class),
            grantService);

    private final AgentToolProvider provider = new AgentToolProvider(pluginExecutor);

    @Test
    void toolMethodsMustNotExposeTenantIdAsLlmParameter() {
        for (Method method : AgentToolProvider.class.getDeclaredMethods()) {
            if (!method.isAnnotationPresent(Tool.class)) {
                continue;
            }
            for (Parameter parameter : method.getParameters()) {
                assertFalse("tenantId".equalsIgnoreCase(parameter.getName()),
                        "@Tool 方法不得暴露 LLM 可控 tenantId 参数: " + method.getName());
            }
        }
    }

    @Test
    void calculateMetricRejectsMissingTenantContext() {
        assertThrows(IllegalArgumentException.class, () -> provider.calculateMetric("1+1", null));
        assertThrows(IllegalArgumentException.class, () -> provider.calculateMetric("1+1", new ToolContext(Map.of())));
        assertThrows(IllegalArgumentException.class, () -> provider.calculateMetric("1+1", tenantContext("   ")));
    }

    @Test
    void calculateMetricReturnsValueWithServerTenantContext() {
        when(grantService.isGranted("tenant-a", CalculateMetricPlugin.PLUGIN_ID)).thenReturn(true);

        assertEquals("3.0", provider.calculateMetric("1+2", tenantContext("tenant-a")));
    }

    @Test
    void calculateMetricRejectsTenantWithoutGrant() {
        when(grantService.isGranted(anyString(), anyString())).thenReturn(false);

        assertThrows(AgentPluginException.class, () -> provider.calculateMetric("1+2", tenantContext("tenant-a")));
    }

    @Test
    void knowledgeRetrieveFailsClosedWithoutCorpus() {
        when(grantService.isGranted("tenant-a", KnowledgeRetrievePlugin.PLUGIN_ID)).thenReturn(true);

        assertEquals("NO_CORPUS_CONFIGURED", provider.knowledgeRetrieve("口径", 3, tenantContext("tenant-a")));
    }

    @Test
    void knowledgeRetrieveRejectsMissingTenantContext() {
        assertThrows(IllegalArgumentException.class, () -> provider.knowledgeRetrieve("口径", 3, null));
    }

    @Test
    void knowledgeRetrieveReturnsTraceableContentWithServerTenantContext() {
        when(grantService.isGranted("tenant-a", KnowledgeRetrievePlugin.PLUGIN_ID)).thenReturn(true);
        KnowledgeRetrievePlugin.KnowledgeCorpusProvider corpusProvider = (tenantId, query, maxResults) -> {
            assertEquals("tenant-a", tenantId);
            return new KnowledgeRetrievePlugin.Result(true, "OK", List.of(
                    new KnowledgeRetrievePlugin.KnowledgeHit(
                            "7", "销售额口径", "1.0", "DB_CORPUS", "按自然月统计")));
        };
        AgentPluginExecutor executor = new AgentPluginExecutor(
                new AgentPluginRegistry(List.of(new KnowledgeRetrievePlugin(List.of(corpusProvider)))),
                mock(PluginInvocationOutboxService.class),
                grantService);
        AgentToolProvider toolProvider = new AgentToolProvider(executor);

        String output = toolProvider.knowledgeRetrieve("口径", 3, tenantContext("tenant-a"));

        // 说明：工具结果必须携带来源、版本与文档标识，保证模型引用的知识可回溯。
        assertTrue(output.contains("销售额口径（版本 1.0）"));
        assertTrue(output.contains("来源 DB_CORPUS，文档 7"));
        assertTrue(output.contains("按自然月统计"));
    }

    private ToolContext tenantContext(String tenantId) {
        return new ToolContext(Map.of(AgentToolProvider.TENANT_ID_CONTEXT_KEY, tenantId));
    }
}
