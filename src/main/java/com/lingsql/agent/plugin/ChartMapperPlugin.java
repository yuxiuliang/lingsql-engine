package com.lingsql.agent.plugin;

import com.lingsql.agent.orchestration.AgentExecutionContext;
import com.lingsql.agent.orchestration.AgentRunControl;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 服务端图表映射插件：将受限结果集确定性地映射为 ECharts 配置。
 *
 * <p>仅做结构映射，不做渲染与外部请求，保证可重复与可审计。</p>
 *
 * @author 余炘洋
 * @date 2026-10-05
 */
@Service
public class ChartMapperPlugin implements IAgentPlugin<ChartMapperPlugin.Request, ChartMapperPlugin.Result> {

    public static final String PLUGIN_ID = "chart_mapper";

    private static final Set<String> SUPPORTED_CHART_TYPES = Set.of("bar", "line", "pie");
    private static final int MAX_CHART_ROWS = 200;

    private static final AgentPluginDescriptor DESCRIPTOR = new AgentPluginDescriptor(
            PLUGIN_ID,
            "1.1.0",
            AgentPluginAccess.ORCHESTRATED,
            AgentPluginCost.LOW,
            true,
            "将查询结果映射为服务端图表配置"
    );

    @Override
    public AgentPluginDescriptor descriptor() {
        return DESCRIPTOR;
    }

    @Override
    public Class<Request> inputType() {
        return Request.class;
    }

    @Override
    public Class<Result> outputType() {
        return Result.class;
    }

    @Override
    public Result execute(AgentExecutionContext context, AgentRunControl control, Request input) {
        if (input == null || input.rows() == null || input.rows().isEmpty()) {
            throw new AgentPluginException(AgentPluginFailureReason.CONTRACT_VIOLATION, "结果集不能为空");
        }
        control.assertWithinDeadline();
        String chartType = resolveChartType(input.chartType());
        List<Map<String, Object>> validRows = input.rows().stream()
                .filter(row -> row != null && !row.isEmpty())
                .limit(MAX_CHART_ROWS)
                .toList();
        if (validRows.isEmpty()) {
            throw new AgentPluginException(AgentPluginFailureReason.CONTRACT_VIOLATION, "结果集不包含有效数据行");
        }
        List<String> columns = collectColumns(validRows);
        if (columns.size() < 2) {
            throw new AgentPluginException(AgentPluginFailureReason.CONTRACT_VIOLATION, "结果集至少需要两列（维度与指标）");
        }
        // 确定性启发式：容忍稀疏 null 单元格，优先选择非主键/标识类的业务数值列作为指标。
        String measureColumn = resolveMeasureColumn(columns, validRows);
        if (measureColumn == null) {
            throw new AgentPluginException(AgentPluginFailureReason.CONTRACT_VIOLATION, "未找到可作为指标的数值列");
        }
        String categoryColumn = resolveCategoryColumn(columns, measureColumn);
        if (categoryColumn == null) {
            throw new AgentPluginException(AgentPluginFailureReason.CONTRACT_VIOLATION, "未找到可作为维度的分类列");
        }
        Map<String, Object> option = "pie".equals(chartType)
                ? buildPieOption(input.title(), categoryColumn, measureColumn, validRows)
                : buildCartesianOption(input.title(), chartType, categoryColumn, measureColumn, validRows);
        return new Result(true, option);
    }

    private String resolveChartType(String rawChartType) {
        if (!StringUtils.hasText(rawChartType)) {
            return "bar";
        }
        String normalized = rawChartType.trim().toLowerCase(Locale.ROOT);
        if (!SUPPORTED_CHART_TYPES.contains(normalized)) {
            throw new AgentPluginException(AgentPluginFailureReason.CONTRACT_VIOLATION,
                    "不支持的图表类型: " + rawChartType + "（仅支持 bar / line / pie）");
        }
        return normalized;
    }

    private List<String> collectColumns(List<Map<String, Object>> rows) {
        Set<String> columnSet = new LinkedHashSet<>();
        for (Map<String, Object> row : rows) {
            for (String key : row.keySet()) {
                if (StringUtils.hasText(key)) {
                    columnSet.add(key);
                }
            }
        }
        return new ArrayList<>(columnSet);
    }

    private String resolveMeasureColumn(List<String> columns, List<Map<String, Object>> rows) {
        String fallbackIdentifierColumn = null;
        for (String column : columns) {
            if (!isNumericColumn(column, rows)) {
                continue;
            }
            if (isIdentifierLikeColumn(column)) {
                if (fallbackIdentifierColumn == null) {
                    fallbackIdentifierColumn = column;
                }
                continue;
            }
            return column;
        }
        return fallbackIdentifierColumn;
    }

    private boolean isNumericColumn(String column, List<Map<String, Object>> rows) {
        boolean hasNumericValue = false;
        for (Map<String, Object> row : rows) {
            Object value = row.get(column);
            if (value == null) {
                continue;
            }
            if (value instanceof Number number) {
                if (!Double.isFinite(number.doubleValue())) {
                    return false;
                }
                hasNumericValue = true;
            } else {
                return false;
            }
        }
        return hasNumericValue;
    }

    private boolean isIdentifierLikeColumn(String column) {
        String lower = column.toLowerCase(Locale.ROOT);
        int dotIndex = lower.lastIndexOf('.');
        String simple = dotIndex >= 0 ? lower.substring(dotIndex + 1) : lower;
        return "id".equals(simple)
                || simple.endsWith("_id")
                || "code".equals(simple)
                || simple.endsWith("_code")
                || "year".equals(simple);
    }

    private String resolveCategoryColumn(List<String> columns, String measureColumn) {
        for (String column : columns) {
            if (!column.equals(measureColumn) && !isIdentifierLikeColumn(column)) {
                return column;
            }
        }
        for (String column : columns) {
            if (!column.equals(measureColumn)) {
                return column;
            }
        }
        return null;
    }

    private Map<String, Object> buildCartesianOption(String title,
                                                     String chartType,
                                                     String categoryColumn,
                                                     String measureColumn,
                                                     List<Map<String, Object>> rows) {
        List<String> categories = new ArrayList<>(rows.size());
        List<Object> measures = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            Object rawCategory = row.get(categoryColumn);
            categories.add(rawCategory == null ? "-" : String.valueOf(rawCategory));
            measures.add(row.get(measureColumn));
        }
        Map<String, Object> seriesItem = new LinkedHashMap<>();
        seriesItem.put("name", measureColumn);
        seriesItem.put("type", chartType);
        seriesItem.put("data", measures);

        Map<String, Object> option = new LinkedHashMap<>();
        option.put("title", Map.of("text", title == null ? "" : title));
        option.put("tooltip", Map.of("trigger", "axis"));
        option.put("xAxis", Map.of("type", "category", "data", categories));
        option.put("yAxis", Map.of("type", "value"));
        option.put("series", List.of(seriesItem));
        return option;
    }

    private Map<String, Object> buildPieOption(String title,
                                               String categoryColumn,
                                               String measureColumn,
                                               List<Map<String, Object>> rows) {
        List<Map<String, Object>> pieData = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            Object rawValue = row.get(measureColumn);
            if (!(rawValue instanceof Number)) {
                continue;
            }
            Object rawCategory = row.get(categoryColumn);
            Map<String, Object> point = new LinkedHashMap<>();
            point.put("name", rawCategory == null ? "-" : String.valueOf(rawCategory));
            point.put("value", rawValue);
            pieData.add(point);
        }
        Map<String, Object> seriesItem = new LinkedHashMap<>();
        seriesItem.put("name", measureColumn);
        seriesItem.put("type", "pie");
        seriesItem.put("radius", "60%");
        seriesItem.put("data", pieData);

        Map<String, Object> option = new LinkedHashMap<>();
        option.put("title", Map.of("text", title == null ? "" : title));
        option.put("tooltip", Map.of("trigger", "item"));
        option.put("series", List.of(seriesItem));
        return option;
    }

    /**
     * 图表映射请求。
     *
     * @param title     图表标题
     * @param chartType 图表类型（默认 bar，支持 bar / line / pie）
     * @param rows      受限结果集
     */
    public record Request(String title, String chartType, List<Map<String, Object>> rows) {
    }

    /**
     * 图表映射结果。
     *
     * @param success 是否成功
     * @param option  ECharts 配置
     */
    public record Result(boolean success, Map<String, Object> option) {
    }
}
