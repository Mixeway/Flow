// Models of the /api/v2/stats endpoints. Durations are in days.

export type Severity = 'CRITICAL' | 'HIGH' | 'MEDIUM' | 'LOW' | 'INFO';
export type BranchScope = 'DEFAULT' | 'ALL';
export type TrendMetric = 'BACKLOG' | 'INTRODUCED' | 'FIXED' | 'SUPPRESSED';
export type TrendGroupBy = 'NONE' | 'SEVERITY' | 'SOURCE' | 'TEAM' | 'REPOSITORY';
export type BreakdownDimension = 'TEAM' | 'REPOSITORY' | 'SOURCE' | 'SEVERITY' | 'VULNERABILITY' | 'COMPONENT';
export type BreakdownSort = 'RISK' | 'OPEN' | 'CRITICAL' | 'EXPLOITABLE' | 'BREACHED' | 'INTRODUCED' | 'FIXED' | 'MTTR' | 'REPOSITORIES';
export type FindingsMetric = 'OPEN' | 'EXPLOITABLE' | 'BREACHED' | 'AT_RISK' | 'INTRODUCED' | 'FIXED' | 'SUPPRESSED';

export const SEVERITIES: Severity[] = ['CRITICAL', 'HIGH', 'MEDIUM', 'LOW', 'INFO'];

/** The filters every statistic takes; dates are ISO days, `to` included. */
export interface StatsFilter {
  from: string;
  to: string;
  teamIds: number[];
  repoIds: number[];
  branch: BranchScope;
  sources: string[];
  severities: string[];
  exploitableOnly: boolean;
}

export interface FilterOptions {
  teams: { id: number; name: string }[];
  repositories: { id: number; name: string; teamId: number }[];
  sources: string[];
  severities: Severity[];
}

export interface OpenState {
  total: number;
  bySeverity: Record<string, number>;
  exploitable: number;
  slaBreached: number;
  slaAtRisk: number;
}

export interface Flow {
  introduced: number;
  fixed: number;
  suppressed: number;
  reopened: number;
  netNew: number;
  mttrDays: number | null;
  slaCompliancePct: number | null;
}

export interface Overview {
  from: string;
  to: string;
  previousFrom: string;
  previousTo: string;
  repositories: number;
  open: OpenState;
  current: Flow;
  previous: Flow;
  openAtPeriodStart: number | null;
}

export interface TrendPoint {
  bucket: string;
  values: Record<string, number>;
}

export interface Trend {
  metric: TrendMetric;
  granularity: 'DAY' | 'WEEK' | 'MONTH';
  groupBy: TrendGroupBy;
  points: TrendPoint[];
  backfilledUntil: string | null;
}

export interface FindingRow {
  id: number;
  repositoryId: number;
  repositoryName: string;
  teamName: string;
  branchName: string;
  vulnerability: string;
  severity: Severity;
  source: string;
  status: string;
  location: string;
  firstSeen: string;
  resolvedAt: string | null;
  suppressedAt: string | null;
  suppressedReason: string | null;
  slaDue: string | null;
  ageDays: number;
}

export interface FindingsPage {
  total: number;
  page: number;
  size: number;
  items: FindingRow[];
}

export interface AgingRow {
  severity: Severity;
  days0to7: number;
  days8to30: number;
  days31to90: number;
  days91to180: number;
  over180: number;
}

export interface Aging {
  bySeverity: AgingRow[];
  medianAgeDays: number | null;
  oldest: FindingRow[];
}

/** `severity` is 'ALL' on the row that covers every severity. */
export interface RemediationRow {
  severity: Severity | 'ALL';
  fixed: number;
  mttrDays: number | null;
  medianDays: number | null;
  p90Days: number | null;
  within7: number;
  within30: number;
  within90: number;
  over90: number;
}

export interface TriageRow {
  severity: Severity | 'ALL';
  suppressed: number;
  meanDays: number | null;
  medianDays: number | null;
}

export interface Remediation {
  bySeverity: RemediationRow[];
  monthly: { month: string; fixed: number; mttrDays: number | null }[];
  triage: TriageRow[];
  reopened: number;
  reopenRatePct: number | null;
}

export interface SlaStatusRow {
  severity: Severity;
  withinSla: number;
  atRisk: number;
  breached: number;
  noSla: number;
}

export interface SlaComplianceRow {
  teamId: number;
  teamName: string;
  severity: Severity;
  fixed: number;
  fixedWithinSla: number;
  compliancePct: number | null;
}

export interface Sla {
  open: SlaStatusRow[];
  compliance: SlaComplianceRow[];
  dueSoon: FindingRow[];
}

export interface BreakdownRow {
  key: string;
  label: string;
  teamName: string | null;
  open: number;
  critical: number;
  high: number;
  medium: number;
  /** LOW and INFO together. */
  low: number;
  exploitable: number;
  breached: number;
  riskScore: number;
  affectedRepositories: number;
  introduced: number;
  fixed: number;
  mttrDays: number | null;
}

/** What a drill-down shows: the findings behind one number, with the filter that number was counted with. */
export interface DrillDown {
  title: string;
  metric: FindingsMetric;
  filter: StatsFilter;
  vulnerabilityId?: number;
  componentId?: number;
}
