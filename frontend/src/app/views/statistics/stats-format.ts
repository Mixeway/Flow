/** Number formats of the statistics page. */

const compactFormat = new Intl.NumberFormat('en', { notation: 'compact', maximumFractionDigits: 1 });
const fullFormat = new Intl.NumberFormat('en');

/** 1,284 below ten thousand, 12.9K above. */
export function formatCount(value: number | null | undefined): string {
  if (value === null || value === undefined) {
    return '–';
  }
  return Math.abs(value) < 10000 ? fullFormat.format(value) : compactFormat.format(value);
}

export function formatDays(value: number | null | undefined): string {
  if (value === null || value === undefined) {
    return '–';
  }
  return value < 10 ? value.toFixed(1) : Math.round(value).toString();
}

export function formatPercent(value: number | null | undefined): string {
  return value === null || value === undefined ? '–' : `${Math.round(value)}%`;
}

/** "2026-11-30T10:00:00" → "30 Nov 2026". */
export function formatDate(value: string | null | undefined): string {
  if (!value) {
    return '–';
  }
  const date = new Date(value.length === 10 ? `${value}T00:00:00` : value);
  return date.toLocaleDateString('en-GB', { day: 'numeric', month: 'short', year: 'numeric' });
}

/** Label of a trend bucket, by the bucket length. */
export function formatBucket(value: string, granularity: 'DAY' | 'WEEK' | 'MONTH'): string {
  const date = new Date(`${value}T00:00:00`);
  if (granularity === 'MONTH') {
    return date.toLocaleDateString('en-GB', { month: 'short', year: 'numeric' });
  }
  return date.toLocaleDateString('en-GB', { day: 'numeric', month: 'short' });
}

/** "CRITICAL" → "Critical", "GITLAB_SCANNER" → "Gitlab scanner". */
export function humanize(value: string): string {
  const words = value.toLowerCase().replace(/_/g, ' ');
  return words.charAt(0).toUpperCase() + words.slice(1);
}
