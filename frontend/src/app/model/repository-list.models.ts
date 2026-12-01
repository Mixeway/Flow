// Models of GET /api/v2/repositories.
import { Criticality } from './stats-v2.models';

export type RepositoryAttention = 'CRITICAL' | 'BREACHED' | 'EXPLOITABLE' | 'STALE';
export type RepositorySort = 'RISK' | 'NAME' | 'OPEN' | 'CRITICAL' | 'BREACHED' | 'LAST_SCAN';

/** Status of a scanner's last run: the worst severity it found, or that it did not run. */
export type ScanStatus = 'SUCCESS' | 'WARNING' | 'DANGER' | 'NOT_PERFORMED' | 'RUNNING';

export interface RepositoryRow {
  id: number;
  name: string;
  url: string;
  teamId: number;
  teamName: string;
  criticality: Criticality;
  language: string | null;
  open: number;
  critical: number;
  high: number;
  medium: number;
  /** LOW and INFO together. */
  low: number;
  breached: number;
  exploitable: number;
  riskScore: number;
  scanners: { sast: ScanStatus; sca: ScanStatus; iac: ScanStatus; secrets: ScanStatus; gitlab: ScanStatus; dast: ScanStatus };
  lastScan: string | null;
  daysSinceLastScan: number | null;
  /** Open findings at the end of each of the last 14 days, oldest first; null for a day without a snapshot. */
  trend: (number | null)[];
}

export interface RepositoryPage {
  total: number;
  page: number;
  size: number;
  /** How many repositories in scope need each kind of attention, whatever the attention filter. */
  attention: Record<RepositoryAttention, number>;
  items: RepositoryRow[];
}

export interface RepositoryQuery {
  teamIds: number[];
  /** Only these repositories, e.g. the ones just added. */
  ids?: number[];
  criticalities: Criticality[];
  search: string;
  attention: RepositoryAttention[];
  sort: RepositorySort;
  ascending: boolean;
  page: number;
  size: number;
}
