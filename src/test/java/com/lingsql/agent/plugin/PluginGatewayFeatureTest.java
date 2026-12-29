package com.lingsql.agent.plugin;

import com.lingsql.agent.orchestration.AgentExecutionContext;
import com.lingsql.agent.orchestration.AgentCallerType;
import com.lingsql.agent.orchestration.AgentRunControl;
import com.lingsql.agent.orchestration.AgentRunPolicy;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 新插件与预算控制的单元测试。
 *
 * @author 余炘洋
 * @date 2026-10-05
 */
class PluginGatewayFeatureTest {

    private final CalculateMetricPlugin metricPlugin = new CalculateMetricPlugin();
    private final ChartMapperPlugin chartMapperPlugin = new ChartMapperPlugin();
    private final KnowledgeRetrievePlugin knowledgePlugin = new KnowledgeRetrievePlugin(java.util.List.of());

    private AgentExecutionContext context() {
        return new AgentExecutionContext("exec-1", "req-1", "tenant-1", 1L, "conv-1");
    }

    private AgentRunControl control() {
        return new AgentRunControl(new AgentRunPolicy(
                Set.of(CalculateMetricPlugin.PLUGIN_ID, ChartMapperPlugin.PLUGIN_ID, KnowledgeRetrievePlugin.PLUGIN_ID),
                10, AgentCallerType.SYSTEM, 10, 3, 60_000L, 10_000L, 1_000L));
    }

    @Test
    void calculateMetricEvaluatesAviatorExpression() {
        var result = metricPlugin.execute(context(), control(),
                new CalculateMetricPlugin.Request("a + b * 2", Map.of("a", 1, "b", 3)));
        assertTrue(result.success());
        assertEquals(7, ((Number) result.value()).intValue());
    }

    @Test
    void chartMapperProducesDeterministicOption() {
        var result = chartMapperPlugin.execute(context(), control(),
                new ChartMapperPlugin.Request("销售额", "bar", List.of(
                        Map.of("month", "一月", "amount", 100),
                        Map.of("month", "二月", "amount", 200)
                )));
        assertTrue(result.success());
        Map<?, ?> xAxis = (Map<?, ?>) result.option().get("xAxis");
        assertEquals(List.of("一月", "二月"), xAxis.get("data"));
    }

    @Test
    void chartMapperSkipsIdentifierColumnsToleratesNullCellsAndBuildsPie() {
        java.util.LinkedHashMap<String, Object> row1 = new java.util.LinkedHashMap<>();
        row1.put("id", 1);
        row1.put("region", "华东");
        row1.put("gmv", 120);
        java.util.LinkedHashMap<String, Object> row2 = new java.util.LinkedHashMap<>();
        row2.put("id", 2);
        row2.put("region", "华北");
        row2.put("gmv", null);
        java.util.List<Map<String, Object>> rowsWithNullRow = new java.util.ArrayList<>();
        rowsWithNullRow.add(null);
        rowsWithNullRow.add(row1);
        rowsWithNullRow.add(row2);

        var barResult = chartMapperPlugin.execute(context(), control(),
                new ChartMapperPlugin.Request("大区销售", "bar", rowsWithNullRow));
        List<?> barSeries = (List<?>) barResult.option().get("series");
        Map<?, ?> firstSeries = (Map<?, ?>) barSeries.get(0);
        assertEquals("gmv", firstSeries.get("name"));
        assertEquals(List.of("华东", "华北"), ((Map<?, ?>) barResult.option().get("xAxis")).get("data"));

        var pieResult = chartMapperPlugin.execute(context(), control(),
                new ChartMapperPlugin.Request("大区占比", "pie", List.of(row1)));
        assertFalse(pieResult.option().containsKey("xAxis"));
        assertFalse(pieResult.option().containsKey("yAxis"));
        List<?> pieSeries = (List<?>) pieResult.option().get("series");
        Map<?, ?> pieItem = (Map<?, ?>) pieSeries.get(0);
        assertEquals("pie", pieItem.get("type"));
        List<?> pieData = (List<?>) pieItem.get("data");
        assertEquals(1, pieData.size());
        assertEquals("华东", ((Map<?, ?>) pieData.get(0)).get("name"));
        assertEquals(120, ((Map<?, ?>) pieData.get(0)).get("value"));

        assertThrows(AgentPluginException.class, () -> chartMapperPlugin.execute(context(), control(),
                new ChartMapperPlugin.Request("非法图", "scatter", List.of(row1))));
    }

    @Test
    void knowledgeRetrieveFailsClosedWithoutCorpus() {
        var result = knowledgePlugin.execute(context(), control(),
                new KnowledgeRetrievePlugin.Request("查询", 5));
        assertFalse(result.success());
        assertEquals("NO_CORPUS_CONFIGURED", result.status());
    }

    @Test
    void agentRunControlEnforcesTokenBudget() {
        AgentRunControl control = new AgentRunControl(new AgentRunPolicy(
                Set.of(), 10, AgentCallerType.SYSTEM, 10, 3, 60_000L, 5L, 100L));
        control.recordUsage(4L, 0L);
        assertThrows(AgentPluginException.class, () -> control.recordUsage(2L, 0L));
    }
}
