export interface ResultSummaryCard {
  label: string;
  value: string;
  tone: 'primary' | 'success' | 'warning' | 'info';
}

export interface ResultChartPoint {
  label: string;
  value: number;
}

export interface ResultChartModel {
  type: 'bar' | 'line' | 'pie';
  title: string;
  dimensionLabel: string;
  metricLabel: string;
  points: ResultChartPoint[];
  truncated: boolean;
  source?: 'server' | 'auto';
  unit?: string;
}

export interface ResultInsight {
  recommendation: string;
  summaryCards: ResultSummaryCard[];
  chart?: ResultChartModel;
  /** 单行极简 KPI 结果（无多点图表意义），使用紧凑视图替代大块空图占位 */
  compactSingleRow?: boolean;
}

const compactNumberFormatter = new Intl.NumberFormat('zh-CN', {
  maximumFractionDigits: 1
});

const exactNumberFormatter = new Intl.NumberFormat('zh-CN', {
  maximumFractionDigits: 4
});

const IDENTIFIER_COLUMN_PATTERN =
  /^(?:id|user_?id|tenant_?id|order_?id|customer_?id|product_?id|org_?id|dept_?id|record_?id|history_?id|approval_?id|execution_?id|year|month|quarter|week|code|seq|status|flag|version)$|(?:^|_)(?:id|code|no|phone|mobile|tel|zip|postal|year|month|quarter|seq|status|flag)$|(?:编号|主键|序号|编码|代码|手机号|电话|年份|年度|月份|状态)$/i;

const YEAR_COLUMN_PATTERN = /^(?:year|yr|biz_year|stat_year)$|(?:_year|年份|年度)$/i;

const RATE_OR_AVG_COLUMN_PATTERN =
  /(?:^|_)(?:rate|ratio|pct|percent|percentage|avg|mean|average|price|unit_price|score|age)$|(?:率|占比|比例|均值|平均|单价|得分|年龄)$/i;

/**
 * 合并结果集中所有行出现过的列名，按首次出现顺序去重返回，避免稀疏行导致列丢失。
 *
 * @param rows 查询结果行
 * @return 列名列表
 * @author 余炘洋
 * @date 2026-12-29
 */
export const collectAllColumns = (rows?: Array<Record<string, unknown>>): string[] => {
  if (!rows || rows.length === 0) {
    return [];
  }
  const seen = new Set<string>();
  const columns: string[] = [];
  for (const row of rows) {
    if (!row || typeof row !== 'object') {
      continue;
    }
    for (const key of Object.keys(row)) {
      if (!seen.has(key)) {
        seen.add(key);
        columns.push(key);
      }
    }
  }
  return columns;
};

/**
 * 格式化单元格展示文本（处理 null/undefined/Date/对象，避免 [object Object]）。
 *
 * @param value 单元格原始值
 * @return 展示文本
 * @author 余炘洋
 * @date 2026-12-29
 */
export const formatCellValue = (value: unknown): string => {
  return normalizeDisplayValue(value);
};

/**
 * 分析查询结果行并优先采纳服务端受控 chartOption，无有效服务端配置时回落本地启发式。
 *
 * @param rows 查询结果行
 * @param serverChartOption 服务端 chart_mapper 透传配置
 * @return 结果洞察视图
 * @author 余炘洋
 * @date 2026-12-29
 */
export const analyzeResultRows = (
  rows?: Array<Record<string, unknown>>,
  serverChartOption?: Record<string, unknown> | null
): ResultInsight | null => {
  if (!rows || rows.length === 0) {
    return null;
  }
  const columns = collectAllColumns(rows);
  if (!columns.length) {
    return null;
  }
  const temporalColumns = columns.filter((column) => isTemporalColumn(rows, column));
  const rawNumericColumns = columns.filter(
    (column) => !temporalColumns.includes(column) && isNumericColumn(rows, column)
  );
  const metricColumns = rawNumericColumns.filter((column) => !isIdentifierOrCodeColumn(column));
  const dimensionColumns = columns.filter((column) => !metricColumns.includes(column));

  const serverChart = parseServerChartOption(serverChartOption);
  const chart = serverChart || buildChartModel(rows, metricColumns, temporalColumns, dimensionColumns);
  const recommendation = resolveRecommendation(chart);
  const compactSingleRow = rows.length === 1 && !chart;

  return {
    recommendation,
    summaryCards: buildSummaryCards(
      rows,
      columns,
      metricColumns,
      temporalColumns,
      dimensionColumns,
      recommendation
    ),
    chart,
    compactSingleRow
  };
};

export const buildCsvContent = (rows: Array<Record<string, unknown>>): string => {
  if (!rows.length) {
    return '';
  }
  const columns = collectAllColumns(rows);
  if (!columns.length) {
    return '';
  }
  const header = columns.map((column) => escapeCsvValue(column)).join(',');
  const body = rows.map((row) => {
    return columns.map((column) => escapeCsvValue(row?.[column])).join(',');
  });
  return [header, ...body].join('\r\n');
};

export const formatCompactNumber = (value: number, unit = ''): string => {
  if (!Number.isFinite(value)) {
    return '--';
  }
  if (unit === '%') {
    return `${compactNumberFormatter.format(value)}%`;
  }
  const absoluteValue = Math.abs(value);
  let formatted: string;
  if (absoluteValue >= 100000000) {
    formatted = `${compactNumberFormatter.format(value / 100000000)}亿`;
  } else if (absoluteValue >= 10000) {
    formatted = `${compactNumberFormatter.format(value / 10000)}万`;
  } else {
    formatted = compactNumberFormatter.format(value);
  }
  return unit ? `${formatted}${unit}` : formatted;
};

export const formatExactNumber = (value: number, unit = ''): string => {
  if (!Number.isFinite(value)) {
    return '--';
  }
  const formatted = exactNumberFormatter.format(value);
  return unit ? `${formatted}${unit}` : formatted;
};

const parseServerChartOption = (
  option?: Record<string, unknown> | null
): ResultChartModel | undefined => {
  if (!option || typeof option !== 'object') {
    return undefined;
  }
  const seriesList = Array.isArray(option.series) ? option.series : [];
  const firstSeries = seriesList[0];
  if (!firstSeries || typeof firstSeries !== 'object') {
    return undefined;
  }
  const seriesRecord = firstSeries as Record<string, unknown>;
  const rawType = typeof seriesRecord.type === 'string' ? seriesRecord.type.toLowerCase() : '';
  if (rawType !== 'bar' && rawType !== 'line' && rawType !== 'pie') {
    return undefined;
  }
  const titleObj = option.title && typeof option.title === 'object'
    ? (option.title as Record<string, unknown>)
    : null;
  const rawTitle = typeof titleObj?.text === 'string' ? titleObj.text.trim() : '';
  const metricLabel = typeof seriesRecord.name === 'string' && seriesRecord.name.trim()
    ? seriesRecord.name.trim()
    : '指标值';
  const rawData = Array.isArray(seriesRecord.data) ? seriesRecord.data : [];
  if (rawData.length < 2) {
    return undefined;
  }

  let rawPoints: ResultChartPoint[] = [];
  if (rawType === 'pie') {
    rawPoints = rawData
      .map((item) => {
        if (!item || typeof item !== 'object') {
          return null;
        }
        const entry = item as Record<string, unknown>;
        const label = normalizeDisplayValue(entry.name);
        const value = parseNumericValue(entry.value);
        if (value === null || value < 0 || !label || label === '--') {
          return null;
        }
        return {label, value};
      })
      .filter((point): point is ResultChartPoint => point !== null);
  } else {
    const xAxisRaw = Array.isArray(option.xAxis) ? option.xAxis[0] : option.xAxis;
    const xAxisObj = xAxisRaw && typeof xAxisRaw === 'object'
      ? (xAxisRaw as Record<string, unknown>)
      : null;
    const categories = Array.isArray(xAxisObj?.data) ? xAxisObj.data : [];
    const count = Math.min(categories.length, rawData.length);
    for (let i = 0; i < count; i += 1) {
      const label = normalizeDisplayValue(categories[i]);
      const dataItem = rawData[i];
      const rawValue = dataItem && typeof dataItem === 'object' && 'value' in (dataItem as Record<string, unknown>)
        ? (dataItem as Record<string, unknown>).value
        : dataItem;
      const value = parseNumericValue(rawValue);
      if (value !== null && label && label !== '--') {
        rawPoints.push({label, value});
      }
    }
    if (rawType === 'bar' && rawPoints.some((point) => point.value < 0)) {
      return undefined;
    }
  }

  if (rawPoints.length < 2) {
    return undefined;
  }
  if (rawType === 'pie' && rawPoints.every((point) => point.value <= 0)) {
    return undefined;
  }

  const maxPoints = rawType === 'line' ? 12 : 8;
  return {
    type: rawType,
    title: rawTitle || `${metricLabel}可视化`,
    dimensionLabel: '维度',
    metricLabel,
    points: rawPoints.slice(0, maxPoints),
    truncated: rawPoints.length > maxPoints,
    source: 'server'
  };
};

const buildSummaryCards = (
  rows: Array<Record<string, unknown>>,
  columns: string[],
  metricColumns: string[],
  temporalColumns: string[],
  dimensionColumns: string[],
  recommendation: string
): ResultSummaryCard[] => {
  if (rows.length === 1 && columns.length <= 4) {
    const singleRowCards: ResultSummaryCard[] = columns.map((column, index) => {
      const raw = rows[0]?.[column];
      const isPercent = isPercentageColumn(rows, column);
      const numeric = parseNumericValue(raw);
      const displayValue =
        numeric !== null && !isIdentifierOrCodeColumn(column)
          ? formatCompactNumber(numeric, isPercent ? '%' : '')
          : normalizeDisplayValue(raw);
      return {
        label: column,
        value: displayValue,
        tone: index === 0 ? 'primary' : 'success'
      };
    });
    return singleRowCards;
  }

  const cards: ResultSummaryCard[] = [
    {
      label: '结果规模',
      value: `${rows.length} 行`,
      tone: 'primary'
    },
    {
      label: '字段结构',
      value: `${columns.length} 列 / ${metricColumns.length} 个指标字段`,
      tone: 'info'
    }
  ];
  const primaryDimension = temporalColumns[0] || dimensionColumns[0];
  if (primaryDimension) {
    cards.push({
      label: temporalColumns.includes(primaryDimension) ? '主时间轴' : '主维度',
      value: primaryDimension,
      tone: 'success'
    });
  }
  const summableMetrics = metricColumns.filter((column) => !isRateOrAvgColumn(rows, column));
  const primaryMetric = summableMetrics[0] || metricColumns[0];
  if (primaryMetric) {
    const metricValues = rows
      .map((row) => parseNumericValue(row?.[primaryMetric]))
      .filter((value): value is number => value !== null);
    if (metricValues.length > 0) {
      const isPercent = isPercentageColumn(rows, primaryMetric);
      const unit = isPercent ? '%' : '';
      if (isRateOrAvgColumn(rows, primaryMetric)) {
        const avg = metricValues.reduce((total, current) => total + current, 0) / metricValues.length;
        const min = Math.min(...metricValues);
        const max = Math.max(...metricValues);
        cards.push({
          label: `${primaryMetric}均值`,
          value: `${formatCompactNumber(avg, unit)}（${formatCompactNumber(min, unit)} ~ ${formatCompactNumber(max, unit)}）`,
          tone: 'success'
        });
      } else {
        cards.push({
          label: `${primaryMetric}合计`,
          value: formatCompactNumber(metricValues.reduce((total, current) => total + current, 0), unit),
          tone: 'success'
        });
      }
    }
  }
  cards.push({
    label: '图表建议',
    value: recommendation,
    tone: 'warning'
  });
  return cards;
};

const buildChartModel = (
  rows: Array<Record<string, unknown>>,
  metricColumns: string[],
  temporalColumns: string[],
  dimensionColumns: string[]
): ResultChartModel | undefined => {
  if (!metricColumns.length) {
    return undefined;
  }
  if (rows.length === 1) {
    const comparableMetrics = metricColumns.filter((column) => !isPercentageColumn(rows, column));
    const targetMetrics = comparableMetrics.length >= 2 ? comparableMetrics : metricColumns;
    const singleRowPoints = targetMetrics
      .slice(0, 6)
      .map((column) => ({
        label: column,
        value: parseNumericValue(rows[0]?.[column])
      }))
      .filter((point): point is ResultChartPoint => point.value !== null);
    if (singleRowPoints.length >= 2 && singleRowPoints.every((point) => point.value >= 0)) {
      const allPercent = targetMetrics.slice(0, 6).every((column) => isPercentageColumn(rows, column));
      return {
        type: 'bar',
        title: '单行指标对比',
        dimensionLabel: '指标',
        metricLabel: '指标值',
        points: singleRowPoints,
        truncated: targetMetrics.length > singleRowPoints.length,
        source: 'auto',
        unit: allPercent ? '%' : ''
      };
    }
    return undefined;
  }
  const summableMetrics = metricColumns.filter((column) => !isRateOrAvgColumn(rows, column));
  const primaryMetric = summableMetrics[0] || metricColumns[0];
  const primaryDimension = temporalColumns[0] || dimensionColumns[0];
  if (!primaryMetric || !primaryDimension) {
    return undefined;
  }
  const isTemporal = temporalColumns.includes(primaryDimension);
  const maxPoints = isTemporal ? 12 : 8;
  const rawPoints = rows
    .map((row) => ({
      label: normalizeDisplayValue(row?.[primaryDimension]),
      value: parseNumericValue(row?.[primaryMetric])
    }))
    .filter((point): point is ResultChartPoint => point.value !== null && !!point.label && point.label !== '--');
  if (rawPoints.length < 2) {
    return undefined;
  }
  const chartType: 'bar' | 'line' = isTemporal ? 'line' : 'bar';
  if (chartType === 'bar' && rawPoints.some((point) => point.value < 0)) {
    return undefined;
  }
  const unit = isPercentageColumn(rows, primaryMetric) ? '%' : '';
  return {
    type: chartType,
    title: `${primaryDimension}与${primaryMetric}`,
    dimensionLabel: primaryDimension,
    metricLabel: primaryMetric,
    points: rawPoints.slice(0, maxPoints),
    truncated: rawPoints.length > maxPoints,
    source: 'auto',
    unit
  };
};

const resolveRecommendation = (chart?: ResultChartModel): string => {
  if (!chart) {
    return '表格查看';
  }
  if (chart.type === 'line') {
    return '趋势折线图';
  }
  if (chart.type === 'pie') {
    return '占比饼图';
  }
  return '对比柱状图';
};

const isIdentifierOrCodeColumn = (column: string): boolean => {
  return IDENTIFIER_COLUMN_PATTERN.test(column.trim());
};

const isPercentageColumn = (rows: Array<Record<string, unknown>>, column: string): boolean => {
  const values = rows
    .map((row) => row?.[column])
    .filter((value) => value !== null && value !== undefined && String(value).trim() !== '');
  if (!values.length) {
    return false;
  }
  const percentCount = values.filter(
    (value) => typeof value === 'string' && value.trim().endsWith('%')
  ).length;
  return percentCount / values.length >= 0.5;
};

const isRateOrAvgColumn = (rows: Array<Record<string, unknown>>, column: string): boolean => {
  return RATE_OR_AVG_COLUMN_PATTERN.test(column.trim()) || isPercentageColumn(rows, column);
};

const isNumericColumn = (rows: Array<Record<string, unknown>>, column: string): boolean => {
  const values = rows
    .map((row) => row?.[column])
    .filter((value) => value !== null && value !== undefined && String(value).trim() !== '');
  if (!values.length) {
    return false;
  }
  const numericCount = values.filter((value) => parseNumericValue(value) !== null).length;
  return numericCount / values.length >= 0.8;
};

const isTemporalColumn = (rows: Array<Record<string, unknown>>, column: string): boolean => {
  const values = rows
    .map((row) => row?.[column])
    .filter((value) => value !== null && value !== undefined && String(value).trim() !== '');
  if (!values.length) {
    return false;
  }
  if (YEAR_COLUMN_PATTERN.test(column.trim())) {
    const allYears = values.every((value) => {
      const numeric = parseNumericValue(value);
      return numeric !== null && Number.isInteger(numeric) && numeric >= 1900 && numeric <= 2100;
    });
    if (allYears) {
      return true;
    }
  }
  return values.every((value) => looksLikeDateValue(value));
};

const looksLikeDateValue = (value: unknown): boolean => {
  if (value instanceof Date) {
    return true;
  }
  if (typeof value !== 'string') {
    return false;
  }
  const normalized = value.trim();
  if (!normalized) {
    return false;
  }
  if (!/^\d{4}[-/]\d{1,2}[-/]\d{1,2}/.test(normalized) && !/^\d{4}-\d{1,2}$/.test(normalized)) {
    return false;
  }
  const timestamp = Date.parse(normalized);
  return Number.isFinite(timestamp);
};

const parseNumericValue = (value: unknown): number | null => {
  if (typeof value === 'number') {
    return Number.isFinite(value) ? value : null;
  }
  if (typeof value === 'bigint') {
    return Number(value);
  }
  if (typeof value !== 'string') {
    return null;
  }
  const normalized = value.trim().replace(/,/g, '');
  if (!normalized) {
    return null;
  }
  const percentValue = normalized.endsWith('%') ? normalized.slice(0, -1) : normalized;
  const numericValue = Number(percentValue);
  return Number.isFinite(numericValue) ? numericValue : null;
};

const normalizeDisplayValue = (value: unknown): string => {
  if (value === null || value === undefined || value === '') {
    return '--';
  }
  if (value instanceof Date) {
    return value.toISOString().slice(0, 19).replace('T', ' ');
  }
  if (typeof value === 'object') {
    try {
      return JSON.stringify(value);
    } catch {
      return String(value);
    }
  }
  return String(value);
};

const escapeCsvValue = (value: unknown): string => {
  let text = normalizeDisplayValue(value);
  if (typeof value === 'string' && /^[\t\r\n ]*[=+\-@]/.test(value)) {
    text = `'${text}`;
  }
  text = text.replace(/"/g, '""');
  return `"${text}"`;
};
