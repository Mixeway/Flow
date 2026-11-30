import type { ChartOptions } from 'chart.js';
import { Severity } from '../../model/stats-v2.models';

/**
 * Colors and chart options of the statistics page, for the light or dark theme the page is shown in.
 *
 * The palettes were checked with the data-viz palette validator:
 * - severity: a semantic heat ramp, lightness monotone with visible steps and the least severe step clearing 2:1
 *   against the surface (it spans more than one hue by design, so the legend always names the severities);
 * - age: one blue ramp, ordinal;
 * - flows (new, fixed, suppressed): the first three categorical slots, which pass every pair in both modes; the
 *   light aqua sits under 3:1, so every chart also has its table view;
 * - SLA status: the reserved status colors, always shown next to their label.
 */
export interface StatsTheme {
  dark: boolean;
  text: string;
  textMuted: string;
  grid: string;
  severity: Record<Severity, string>;
  flow: { introduced: string; fixed: string; suppressed: string };
  /** From the youngest bucket to the oldest. */
  age: string[];
  status: { withinSla: string; atRisk: string; breached: string; noSla: string };
  /** The one color of a single-series chart. */
  single: string;
  /** Categorical slots in their fixed order; an entity keeps its slot whatever else is shown. */
  categorical: string[];
}

/** The categorical slot of each finding source, so a source keeps its color in every chart. */
export const SOURCE_SLOTS: Record<string, number> = {
  SAST: 0, SCA: 1, IAC: 2, SECRETS: 3, DAST: 4, GITLAB_SCANNER: 5, CLOUD_SCANNER: 6, CLOUD_ISSUE: 7
};

const LIGHT = {
  severity: { CRITICAL: '#6e1414', HIGH: '#a52f0c', MEDIUM: '#c45a08', LOW: '#c99a1a', INFO: '#8a8983' },
  flow: { introduced: '#2a78d6', suppressed: '#eb6834', fixed: '#1baf7a' },
  age: ['#86b6ef', '#5598e7', '#2a78d6', '#1c5cab', '#104281'],
  single: '#2a78d6',
  categorical: ['#2a78d6', '#eb6834', '#1baf7a', '#eda100', '#e87ba4', '#008300', '#6250d6', '#e34948']
};

const DARK = {
  severity: { CRITICAL: '#ffb3a6', HIGH: '#f5854f', MEDIUM: '#c97d1c', LOW: '#8f6214', INFO: '#6b6a65' },
  flow: { introduced: '#3987e5', suppressed: '#d95926', fixed: '#199e70' },
  age: ['#1c5cab', '#2a78d6', '#5598e7', '#86b6ef', '#cde2fb'],
  single: '#3987e5',
  categorical: ['#3987e5', '#d95926', '#199e70', '#c98500', '#d55181', '#0ca30c', '#9085e9', '#e66767']
};

const STATUS = { withinSla: '#0ca30c', atRisk: '#fab219', breached: '#d03b3b' };

export function currentTheme(): StatsTheme {
  const style = getComputedStyle(document.documentElement);
  const variable = (name: string, fallback: string) => style.getPropertyValue(name).trim() || fallback;
  const dark = isDark(variable('--cui-body-bg', '#ffffff'));
  const palette = dark ? DARK : LIGHT;
  return {
    dark,
    text: variable('--cui-body-color', dark ? '#f0efec' : '#1f2937'),
    textMuted: variable('--cui-secondary-color', dark ? '#c3c2b7' : '#6b7280'),
    grid: variable('--cui-border-color-translucent', dark ? 'rgba(255,255,255,0.1)' : 'rgba(0,0,0,0.08)'),
    severity: palette.severity,
    flow: palette.flow,
    age: palette.age,
    status: { ...STATUS, noSla: dark ? '#6b6a65' : '#c3c2b7' },
    single: palette.single,
    categorical: palette.categorical
  };
}

/** Calls back whenever the user switches between the light and the dark theme; returns the unsubscribe. */
export function onThemeChange(callback: () => void): () => void {
  const observer = new MutationObserver(() => callback());
  observer.observe(document.documentElement, { attributes: true, attributeFilter: ['data-coreui-theme'] });
  const media = window.matchMedia('(prefers-color-scheme: dark)');
  media.addEventListener('change', callback);
  return () => {
    observer.disconnect();
    media.removeEventListener('change', callback);
  };
}

function isDark(color: string): boolean {
  const rgb = parseColor(color);
  if (!rgb) {
    return false;
  }
  const [r, g, b] = rgb.map(channel => channel / 255);
  return 0.2126 * r + 0.7152 * g + 0.0722 * b < 0.4;
}

function parseColor(color: string): number[] | null {
  const hex = color.match(/^#([0-9a-f]{6})$/i);
  if (hex) {
    return [0, 2, 4].map(offset => parseInt(hex[1].substring(offset, offset + 2), 16));
  }
  const rgb = color.match(/rgba?\(([^)]+)\)/i);
  return rgb ? rgb[1].split(',').slice(0, 3).map(part => parseFloat(part)) : null;
}

/** A trend line: 2px, no points until hovered, a crosshair tooltip over every series. */
export function lineOptions(theme: StatsTheme): ChartOptions<'line'> {
  return {
    responsive: true,
    maintainAspectRatio: false,
    interaction: { mode: 'index', intersect: false },
    elements: {
      line: { borderWidth: 2, tension: 0, borderCapStyle: 'round', borderJoinStyle: 'round' },
      point: { radius: 0, hoverRadius: 4, hitRadius: 12, hoverBorderWidth: 2 }
    },
    plugins: {
      legend: legend(theme),
      tooltip: { mode: 'index', intersect: false }
    },
    scales: axes(theme, false, false)
  };
}

/** Columns or bars: at most 24px, rounded at the data end only, a 2px gap between neighbours. */
export function barOptions(theme: StatsTheme, horizontal = false, stacked = false): ChartOptions<'bar'> {
  return {
    responsive: true,
    maintainAspectRatio: false,
    indexAxis: horizontal ? 'y' : 'x',
    interaction: { mode: 'index', intersect: false },
    plugins: {
      legend: legend(theme),
      tooltip: { mode: 'index', intersect: false }
    },
    scales: axes(theme, horizontal, stacked)
  };
}

/**
 * Bar marks of one series, to spread into a dataset. A segment of a stack leaves a 2px gap towards the next one
 * (`stack` says which way the stack grows) instead of being rounded.
 */
export function barMarks(color: string, stack: 'none' | 'horizontal' | 'vertical' = 'none') {
  const gap = stack === 'horizontal' ? { top: 0, right: 2, bottom: 0, left: 0 }
    : stack === 'vertical' ? { top: 2, right: 0, bottom: 0, left: 0 } : 0;
  return {
    backgroundColor: color,
    hoverBackgroundColor: color,
    borderColor: 'transparent',
    borderWidth: gap,
    borderRadius: stack === 'none' ? 4 : 0,
    borderSkipped: 'start' as const,
    maxBarThickness: 24,
    categoryPercentage: 0.7,
    barPercentage: 0.9
  };
}

/** Line marks of one series, to spread into a dataset. */
export function lineMarks(color: string) {
  return {
    borderColor: color,
    backgroundColor: color,
    pointBackgroundColor: color,
    pointHoverBorderColor: 'transparent',
    fill: false
  };
}

function legend(theme: StatsTheme) {
  return {
    position: 'bottom' as const,
    align: 'start' as const,
    labels: { color: theme.text, boxWidth: 10, boxHeight: 10, usePointStyle: true, pointStyle: 'rectRounded' as const, padding: 16 }
  };
}

function axes(theme: StatsTheme, horizontal: boolean, stacked: boolean) {
  const valueAxis = {
    stacked,
    beginAtZero: true,
    grid: { color: theme.grid, drawTicks: false },
    border: { display: false },
    ticks: { color: theme.textMuted, padding: 8, precision: 0 }
  };
  const categoryAxis = {
    stacked,
    grid: { display: false },
    border: { color: theme.grid },
    // A horizontal chart lists categories (severities), each of which needs its label; a time axis may skip some.
    ticks: { color: theme.textMuted, padding: 6, maxRotation: 0, autoSkip: !horizontal, autoSkipPadding: 12 }
  };
  return horizontal ? { x: valueAxis, y: categoryAxis } : { x: categoryAxis, y: valueAxis };
}
