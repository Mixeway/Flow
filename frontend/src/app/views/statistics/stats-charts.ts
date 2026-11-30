import type { ChartData } from 'chart.js';
import { SEVERITIES, Trend, TrendGroupBy } from '../../model/stats-v2.models';
import { barMarks, lineMarks, SOURCE_SLOTS, StatsTheme } from './stats-theme';
import { formatBucket, humanize } from './stats-format';

/** At most this many lines; the rest are summed into "Other". */
const MAX_SERIES = 7;

/** A trend as lines, one per group, colored by what the group is (a severity, a source) and never by its rank. */
export function trendLines(trend: Trend, theme: StatsTheme): ChartData<'line'> {
  const keys = orderedKeys(trend);
  const shown = keys.slice(0, MAX_SERIES);
  const folded = keys.slice(MAX_SERIES);
  const datasets = shown.map(key => ({
    label: key === 'TOTAL' ? 'Open findings' : humanize(key),
    data: trend.points.map(point => point.values[key] ?? 0),
    ...lineMarks(colorOf(trend.groupBy, key, theme))
  }));
  if (folded.length) {
    datasets.push({
      label: 'Other',
      data: trend.points.map(point => folded.reduce((sum, key) => sum + (point.values[key] ?? 0), 0)),
      ...lineMarks(theme.textMuted)
    });
  }
  return { labels: trend.points.map(point => formatBucket(point.bucket, trend.granularity)), datasets };
}

/** New, fixed and suppressed findings per bucket, as grouped columns. */
export function flowColumns(introduced: Trend, fixed: Trend, suppressed: Trend, theme: StatsTheme): ChartData<'bar'> {
  const total = (trend: Trend) => trend.points.map(point => point.values['TOTAL'] ?? 0);
  return {
    labels: introduced.points.map(point => formatBucket(point.bucket, introduced.granularity)),
    datasets: [
      { label: 'New', data: total(introduced), ...barMarks(theme.flow.introduced) },
      { label: 'Suppressed', data: total(suppressed), ...barMarks(theme.flow.suppressed) },
      { label: 'Fixed', data: total(fixed), ...barMarks(theme.flow.fixed) }
    ]
  };
}

/** Severities in their order, sources in their slot order, anything else by its latest value. */
function orderedKeys(trend: Trend): string[] {
  const keys = new Set<string>();
  trend.points.forEach(point => Object.keys(point.values).forEach(key => keys.add(key)));
  const all = [...keys];
  if (trend.groupBy === 'SEVERITY') {
    return SEVERITIES.filter(severity => keys.has(severity));
  }
  if (trend.groupBy === 'SOURCE') {
    return all.sort((a, b) => (SOURCE_SLOTS[a] ?? 99) - (SOURCE_SLOTS[b] ?? 99));
  }
  const last = trend.points[trend.points.length - 1]?.values ?? {};
  return all.sort((a, b) => (last[b] ?? 0) - (last[a] ?? 0) || a.localeCompare(b));
}

function colorOf(groupBy: TrendGroupBy, key: string, theme: StatsTheme): string {
  if (groupBy === 'SEVERITY') {
    return theme.severity[key as keyof StatsTheme['severity']] ?? theme.textMuted;
  }
  if (groupBy === 'SOURCE') {
    return theme.categorical[SOURCE_SLOTS[key] ?? 0];
  }
  return theme.single;
}
