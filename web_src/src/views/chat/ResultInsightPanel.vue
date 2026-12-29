<script setup lang="ts">
import {computed} from 'vue';
import {ElMessage} from 'element-plus';
import {
  analyzeResultRows,
  buildCsvContent,
  formatCompactNumber,
  formatExactNumber
} from '@/utils/chat-result-insight';

const props = defineProps<{
  rows: Array<Record<string, unknown>>;
  chartOption?: Record<string, unknown> | null;
}>();

const PIE_COLORS = [
  '#2563eb',
  '#0ea5e9',
  '#10b981',
  '#f59e0b',
  '#8b5cf6',
  '#ec4899',
  '#14b8a6',
  '#64748b'
];

const insight = computed(() => analyzeResultRows(props.rows, props.chartOption));
const chart = computed(() => insight.value?.chart);

const barPoints = computed(() => {
  if (!chart.value || chart.value.type !== 'bar') {
    return [];
  }
  const maxValue = Math.max(...chart.value.points.map((point) => point.value), 0);
  return chart.value.points.map((point) => ({
    ...point,
    ratio: maxValue > 0 && point.value > 0 ? Math.max((point.value / maxValue) * 100, 6) : 0
  }));
});

const lineChart = computed(() => {
  if (!chart.value || chart.value.type !== 'line') {
    return null;
  }
  const width = 640;
  const height = 236;
  const paddingLeft = 64;
  const paddingRight = 20;
  const paddingTop = 20;
  const paddingBottom = 24;
  const values = chart.value.points.map((point) => point.value);
  const maxValue = Math.max(...values);
  const minValue = Math.min(...values);
  const isFlat = maxValue === minValue;
  const span = isFlat ? 1 : maxValue - minValue;
  const usableWidth = width - paddingLeft - paddingRight;
  const usableHeight = height - paddingTop - paddingBottom;
  const stepX = chart.value.points.length > 1 ? usableWidth / (chart.value.points.length - 1) : usableWidth;
  const points = chart.value.points.map((point, index) => {
    const x = paddingLeft + index * stepX;
    const y = isFlat
      ? paddingTop + usableHeight / 2
      : paddingTop + (1 - (point.value - minValue) / span) * usableHeight;
    return {
      ...point,
      x,
      y
    };
  });
  const path = points.map((point, index) => `${index === 0 ? 'M' : 'L'} ${point.x} ${point.y}`).join(' ');
  const baselineY = paddingTop + usableHeight;
  const areaPath = points.length > 0
    ? `${path} L ${points[points.length - 1].x} ${baselineY} L ${points[0].x} ${baselineY} Z`
    : '';
  const guideValues = isFlat
    ? [maxValue]
    : [maxValue, (maxValue + minValue) / 2, minValue];
  const guideLines = guideValues.map((value, index) => ({
    id: `${index}-${value}`,
    value,
    y: isFlat
      ? paddingTop + usableHeight / 2
      : paddingTop + (1 - (value - minValue) / span) * usableHeight
  }));
  return {
    width,
    height,
    paddingLeft,
    rightX: width - paddingRight,
    points,
    path,
    areaPath,
    guideLines
  };
});

const pieSlices = computed(() => {
  if (!chart.value || chart.value.type !== 'pie') {
    return [];
  }
  const total = chart.value.points.reduce((sum, point) => sum + Math.max(point.value, 0), 0);
  if (total <= 0) {
    return [];
  }
  const cx = 100;
  const cy = 100;
  const radius = 82;
  let currentAngle = -Math.PI / 2;

  return chart.value.points.map((point, index) => {
    const safeValue = Math.max(point.value, 0);
    const ratio = safeValue / total;
    const sweepAngle = ratio * Math.PI * 2;
    const endAngle = currentAngle + sweepAngle;
    const isFullCircle = ratio >= 0.9999;

    let path = '';
    if (!isFullCircle && sweepAngle > 0) {
      const startX = cx + radius * Math.cos(currentAngle);
      const startY = cy + radius * Math.sin(currentAngle);
      const endX = cx + radius * Math.cos(endAngle);
      const endY = cy + radius * Math.sin(endAngle);
      const largeArcFlag = sweepAngle > Math.PI ? 1 : 0;
      path = `M ${cx} ${cy} L ${startX} ${startY} A ${radius} ${radius} 0 ${largeArcFlag} 1 ${endX} ${endY} Z`;
    }
    currentAngle = endAngle;
    return {
      ...point,
      color: PIE_COLORS[index % PIE_COLORS.length],
      percentText: `${(ratio * 100).toFixed(1)}%`,
      isFullCircle,
      path
    };
  });
});

const chartTypeLabel = computed(() => {
  if (!chart.value) {
    return '';
  }
  if (chart.value.type === 'line') {
    return '趋势折线图';
  }
  if (chart.value.type === 'pie') {
    return '占比饼图';
  }
  return '对比柱状图';
});

const chartSourceHint = computed(() => {
  if (!chart.value) {
    return '';
  }
  if (chart.value.source === 'server') {
    return `已按服务端图表配置生成${chartTypeLabel.value}`;
  }
  return `已按 ${chart.value.dimensionLabel} 与 ${chart.value.metricLabel} 自动生成${chartTypeLabel.value}`;
});

const truncateLabel = (label: string, limit = 10) => {
  return label.length > limit ? `${label.slice(0, limit)}...` : label;
};

const formatChartValue = (value: number) => {
  return formatCompactNumber(value, chart.value?.unit || '');
};

const formatTooltipValue = (value: number) => {
  return formatExactNumber(value, chart.value?.unit || '');
};

const buildReadableCsvFilename = (): string => {
  const now = new Date();
  const pad = (value: number) => String(value).padStart(2, '0');
  const datePart = `${now.getFullYear()}${pad(now.getMonth() + 1)}${pad(now.getDate())}`;
  const timePart = `${pad(now.getHours())}${pad(now.getMinutes())}${pad(now.getSeconds())}`;
  return `lingsql-result-${datePart}-${timePart}.csv`;
};

const exportCsv = () => {
  if (!props.rows.length) {
    ElMessage.warning('当前结果暂无可导出数据');
    return;
  }
  const csv = buildCsvContent(props.rows);
  if (!csv) {
    ElMessage.warning('当前结果暂无可导出数据');
    return;
  }
  const blob = new Blob([`\uFEFF${csv}`], {type: 'text/csv;charset=utf-8;'});
  const objectUrl = URL.createObjectURL(blob);
  const link = document.createElement('a');
  link.href = objectUrl;
  link.download = buildReadableCsvFilename();
  document.body.appendChild(link);
  link.click();
  document.body.removeChild(link);
  window.setTimeout(() => {
    URL.revokeObjectURL(objectUrl);
  }, 1000);
  ElMessage.success('CSV 已开始下载');
};
</script>

<template>
  <div v-if="insight" class="insight-section" :class="{'compact-kpi': insight.compactSingleRow}">
    <div class="insight-header">
      <div>
        <div class="insight-title">{{ insight.compactSingleRow ? '核心指标结果' : '结果概览' }}</div>
        <div class="insight-subtitle">
          {{ insight.compactSingleRow ? '单行汇总结果，已提取关键指标并支持 CSV 导出' : '已自动提取主指标、主维度与图表建议' }}
        </div>
      </div>
      <div class="insight-actions">
        <span v-if="!insight.compactSingleRow" class="recommend-chip">{{ insight.recommendation }}</span>
        <button type="button" class="export-button" @click="exportCsv">导出 CSV</button>
      </div>
    </div>

    <div class="summary-grid">
      <div
        v-for="(card, index) in insight.summaryCards"
        :key="`${index}-${card.label}`"
        class="summary-card"
        :class="card.tone"
      >
        <div class="summary-label" :title="card.label">{{ card.label }}</div>
        <div class="summary-value" :title="card.value">{{ card.value }}</div>
      </div>
    </div>

    <div v-if="chart" class="chart-card">
      <div class="chart-card-header">
        <div>
          <div class="chart-card-title">{{ chart.title }}</div>
          <div class="chart-card-subtitle">
            {{ chartSourceHint }}
            <span v-if="chart.truncated">，当前仅展示前 {{ chart.points.length }} 个数据点</span>
          </div>
        </div>
        <span class="chart-type-chip">{{ chartTypeLabel }}</span>
      </div>

      <div v-if="chart.type === 'bar'" class="bar-chart">
        <div
          v-for="(point, index) in barPoints"
          :key="`${index}-${point.label}`"
          class="bar-item"
          :title="`${point.label}：${formatTooltipValue(point.value)}`"
        >
          <div class="bar-value">{{ formatChartValue(point.value) }}</div>
          <div class="bar-track">
            <div
              class="bar-fill"
              :class="{'is-zero': point.value === 0}"
              :style="{height: `${point.ratio}%`}"
            ></div>
          </div>
          <div class="bar-label" :title="point.label">{{ truncateLabel(point.label) }}</div>
        </div>
      </div>

      <div v-else-if="chart.type === 'line' && lineChart" class="line-chart-wrapper">
        <svg
          class="line-chart"
          :viewBox="`0 0 ${lineChart.width} ${lineChart.height}`"
          role="img"
          :aria-label="chart.title"
        >
          <g v-for="guide in lineChart.guideLines" :key="guide.id">
            <line
              :x1="lineChart.paddingLeft"
              :y1="guide.y"
              :x2="lineChart.rightX"
              :y2="guide.y"
              class="line-guide"
            />
            <text
              :x="lineChart.paddingLeft - 8"
              :y="guide.y + 4"
              text-anchor="end"
              class="line-axis-label"
            >
              {{ formatChartValue(guide.value) }}
            </text>
          </g>
          <path v-if="lineChart.areaPath" :d="lineChart.areaPath" class="line-area"/>
          <path :d="lineChart.path" class="line-path"/>
          <g v-for="(point, index) in lineChart.points" :key="`${index}-${point.label}`">
            <circle
              :cx="point.x"
              :cy="point.y"
              r="4.5"
              class="line-point"
            />
            <circle
              :cx="point.x"
              :cy="point.y"
              r="12"
              class="line-hit-target"
            >
              <title>{{ `${point.label}：${formatTooltipValue(point.value)}` }}</title>
            </circle>
          </g>
        </svg>
        <div class="line-labels">
          <div
            v-for="(point, index) in lineChart.points"
            :key="`${index}-${point.label}`"
            class="line-label-item"
            :title="`${point.label}：${formatTooltipValue(point.value)}`"
          >
            <div class="line-label-text">{{ truncateLabel(point.label, 10) }}</div>
            <div class="line-label-value">{{ formatChartValue(point.value) }}</div>
          </div>
        </div>
      </div>

      <div v-else-if="chart.type === 'pie' && pieSlices.length" class="pie-chart-wrapper">
        <svg class="pie-svg" viewBox="0 0 200 200" role="img" :aria-label="chart.title">
          <template v-for="(slice, index) in pieSlices" :key="`${index}-${slice.label}`">
            <circle
              v-if="slice.isFullCircle"
              cx="100"
              cy="100"
              r="82"
              :fill="slice.color"
              class="pie-slice"
            >
              <title>{{ `${slice.label}：${formatTooltipValue(slice.value)}（${slice.percentText}）` }}</title>
            </circle>
            <path
              v-else-if="slice.path"
              :d="slice.path"
              :fill="slice.color"
              class="pie-slice"
            >
              <title>{{ `${slice.label}：${formatTooltipValue(slice.value)}（${slice.percentText}）` }}</title>
            </path>
          </template>
          <circle cx="100" cy="100" r="46" fill="#ffffff"/>
        </svg>
        <div class="pie-legend">
          <div
            v-for="(slice, index) in pieSlices"
            :key="`${index}-${slice.label}`"
            class="pie-legend-item"
            :title="`${slice.label}：${formatTooltipValue(slice.value)}（${slice.percentText}）`"
          >
            <span class="pie-legend-dot" :style="{backgroundColor: slice.color}"></span>
            <span class="pie-legend-name">{{ truncateLabel(slice.label, 14) }}</span>
            <span class="pie-legend-value">{{ formatChartValue(slice.value) }}</span>
            <span class="pie-legend-percent">{{ slice.percentText }}</span>
          </div>
        </div>
      </div>
    </div>

    <div v-else-if="!insight.compactSingleRow" class="chart-empty">
      <div class="chart-empty-title">暂不推荐图表</div>
      <div class="chart-empty-text">当前结果更适合直接查看明细表格，已保留 CSV 导出能力。</div>
    </div>
  </div>
</template>

<style scoped>
.insight-section {
  margin-bottom: 14px;
  padding: 14px;
  border-radius: 14px;
  background: linear-gradient(180deg, rgba(248, 250, 252, 0.98) 0%, rgba(255, 255, 255, 0.98) 100%);
  border: 1px solid rgba(226, 232, 240, 0.9);
  box-shadow: inset 0 0 0 1px rgba(255, 255, 255, 0.75);
}

.insight-section.compact-kpi {
  padding: 12px 14px;
}

.insight-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}

.insight-title {
  font-size: 13px;
  font-weight: 700;
  color: #0f172a;
}

.insight-subtitle {
  margin-top: 4px;
  font-size: 12px;
  color: #64748b;
}

.insight-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.recommend-chip,
.chart-type-chip {
  display: inline-flex;
  align-items: center;
  height: 26px;
  padding: 0 10px;
  border-radius: 999px;
  background: #e0f2fe;
  color: #0369a1;
  font-size: 12px;
  font-weight: 600;
}

.chart-type-chip {
  background: #dbeafe;
  color: #1d4ed8;
}

.export-button {
  appearance: none;
  border: none;
  height: 28px;
  padding: 0 12px;
  border-radius: 999px;
  background: #0f172a;
  color: #ffffff;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
}

.export-button:hover {
  background: #1e293b;
}

.summary-grid {
  margin-top: 12px;
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(132px, 1fr));
  gap: 10px;
}

.summary-card {
  padding: 11px 12px;
  border-radius: 12px;
  border: 1px solid rgba(226, 232, 240, 0.85);
  background: #ffffff;
}

.summary-card.primary {
  background: linear-gradient(180deg, rgba(219, 234, 254, 0.72) 0%, #ffffff 100%);
}

.summary-card.success {
  background: linear-gradient(180deg, rgba(220, 252, 231, 0.72) 0%, #ffffff 100%);
}

.summary-card.warning {
  background: linear-gradient(180deg, rgba(254, 240, 138, 0.45) 0%, #ffffff 100%);
}

.summary-card.info {
  background: linear-gradient(180deg, rgba(226, 232, 240, 0.72) 0%, #ffffff 100%);
}

.summary-label {
  font-size: 12px;
  color: #64748b;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.summary-value {
  margin-top: 6px;
  font-size: 16px;
  font-weight: 700;
  color: #0f172a;
  word-break: break-word;
}

.chart-card,
.chart-empty {
  margin-top: 14px;
  padding: 14px;
  border-radius: 14px;
  background: rgba(255, 255, 255, 0.9);
  border: 1px solid rgba(191, 219, 254, 0.85);
}

.chart-card-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}

.chart-card-title,
.chart-empty-title {
  font-size: 13px;
  font-weight: 700;
  color: #0f172a;
}

.chart-card-subtitle,
.chart-empty-text {
  margin-top: 4px;
  font-size: 12px;
  line-height: 1.6;
  color: #64748b;
}

.bar-chart {
  margin-top: 14px;
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(68px, 1fr));
  gap: 10px;
  align-items: end;
}

.bar-item {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
}

.bar-value {
  font-size: 12px;
  font-weight: 600;
  color: #0f172a;
}

.bar-track {
  width: 100%;
  height: 160px;
  display: flex;
  align-items: flex-end;
  justify-content: center;
  padding: 8px;
  border-radius: 12px;
  background: linear-gradient(180deg, rgba(219, 234, 254, 0.42) 0%, rgba(248, 250, 252, 0.92) 100%);
}

.bar-fill {
  width: 100%;
  max-width: 42px;
  min-height: 8px;
  border-radius: 10px 10px 4px 4px;
  background: linear-gradient(180deg, #38bdf8 0%, #2563eb 100%);
  box-shadow: 0 10px 18px rgba(37, 99, 235, 0.22);
  transition: height 0.2s ease;
}

.bar-fill.is-zero {
  min-height: 0;
  box-shadow: none;
  background: transparent;
}

.bar-label {
  width: 100%;
  font-size: 12px;
  line-height: 1.5;
  color: #334155;
  text-align: center;
  word-break: break-word;
}

.line-chart-wrapper {
  margin-top: 14px;
}

.line-chart {
  width: 100%;
  height: auto;
  max-height: 240px;
  display: block;
}

.line-guide {
  stroke: rgba(148, 163, 184, 0.35);
  stroke-dasharray: 4 4;
  stroke-width: 1;
}

.line-axis-label {
  font-size: 11px;
  fill: #64748b;
}

.line-area {
  fill: rgba(14, 165, 233, 0.1);
}

.line-path {
  fill: none;
  stroke: #0ea5e9;
  stroke-width: 2.5;
  stroke-linecap: round;
  stroke-linejoin: round;
}

.line-point {
  fill: #ffffff;
  stroke: #2563eb;
  stroke-width: 2;
}

.line-hit-target {
  fill: transparent;
  cursor: pointer;
}

.line-labels {
  margin-top: 10px;
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(84px, 1fr));
  gap: 8px;
}

.line-label-item {
  padding: 8px 10px;
  border-radius: 10px;
  background: #f8fafc;
  border: 1px solid rgba(226, 232, 240, 0.9);
}

.line-label-text {
  font-size: 12px;
  color: #334155;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.line-label-value {
  margin-top: 4px;
  font-size: 12px;
  font-weight: 700;
  color: #0f172a;
}

.pie-chart-wrapper {
  margin-top: 14px;
  display: flex;
  align-items: center;
  gap: 20px;
  flex-wrap: wrap;
}

.pie-svg {
  width: 176px;
  height: 176px;
  flex: 0 0 176px;
}

.pie-slice {
  stroke: #ffffff;
  stroke-width: 1.5;
  cursor: pointer;
}

.pie-legend {
  flex: 1;
  min-width: 200px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.pie-legend-item {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 6px 10px;
  border-radius: 10px;
  background: #f8fafc;
  font-size: 12px;
}

.pie-legend-dot {
  width: 10px;
  height: 10px;
  border-radius: 50%;
  flex: 0 0 10px;
}

.pie-legend-name {
  flex: 1;
  color: #334155;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.pie-legend-value {
  font-weight: 700;
  color: #0f172a;
}

.pie-legend-percent {
  color: #64748b;
  min-width: 44px;
  text-align: right;
}

@media (max-width: 640px) {
  .insight-header,
  .chart-card-header {
    flex-direction: column;
  }

  .insight-actions {
    width: 100%;
  }

  .export-button {
    width: 100%;
  }
}
</style>
