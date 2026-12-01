// Models of the /api/v2/stats endpoints. Durations are in days.

export type Severity = 'CRITICAL' | 'HIGH' | 'MEDIUM' | 'LOW' | 'INFO';
export type BranchScope = 'DEFAULT' | 'ALL';
export type AssetType = 'CODE' | 'CLOUD';
export type Criticality = 'HIGH' | 'NORMAL' | 'LOW';
export const CRITICALITIES: Criticality[] = ['HIGH', 'NORMAL', 'LOW'];
export type TrendMetric = 'BACKLOG' | 'INTRODUCED' | 'FIXED' | 'SUPPRESSED';
export type TrendGroupBy = 'NONE' | 'SEVERITY' | 'SOURCE' | 'TEAM' | 'REPOSITORY';
export type BreakdownDimension = 'TEAM' | 'REPOSITORY' | 'SOURCE' | 'SEVERITY' | 'VULNERABILITY' | 'COMPONENT' | 'CWE' | 'OWASP';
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
  /** CODE counts the findings of repositories, CLOUD those of cloud subscriptions. */
  assetType: AssetType;
  subscriptionIds: number[];
  /** Only repositories or subscriptions of these criticalities. */
  criticalities: Criticality[];
}

export interface FilterOptions {
  teams: { id: number; name: string }[];
  repositories: { id: number; name: string; teamId: number }[];
  cloudSubscriptions: { id: number; name: string; teamId: number }[];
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
  /** OWASP Top 10 2021 category (A01–A10, or NONE) of a CWE or OWASP row. */
  owaspCategory: string | null;
  /** Criticality of a repository or subscription row. */
  criticality: Criticality | null;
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
  cweId?: number;
  owaspCategory?: string;
}

export interface ScannerCoverage {
  scanner: string;
  repositoriesScanned: number;
  coveragePct: number | null;
}

export interface Coverage {
  repositories: number;
  scanners: ScannerCoverage[];
  notScannedIn7Days: number;
  notScannedIn30Days: number;
  neverScanned: number;
  volume: { bucket: string; scans: number; repositories: number }[];
  stalest: { repositoryId: number; repositoryName: string; teamName: string; lastScan: string | null; daysSinceLastScan: number | null }[];
}

export interface AiTriage {
  introduced: number;
  verified: number;
  verifiedPct: number | null;
  truePositive: number;
  falsePositive: number;
  uncertain: number;
  autoSuppressed: number;
  confidence: { band: 'LOW' | 'MEDIUM' | 'HIGH'; verdicts: number }[];
  bySource: { source: string; introduced: number; verified: number; truePositive: number; falsePositive: number; uncertain: number }[];
}

export interface SlaRule {
  severity: Severity;
  days: number;
  atRiskDays: number;
}

export interface SlaPolicies {
  global: SlaRule[];
  /** The global SLA of assets of one criticality, where it differs. */
  byCriticality: { criticality: Criticality; rules: SlaRule[] }[];
  teams: { teamId: number; teamName: string; rules: SlaRule[] }[];
}

/** OWASP Top 10 2021. */
export const OWASP_CATEGORIES: Record<string, string> = {
  A01: 'Broken access control',
  A02: 'Cryptographic failures',
  A03: 'Injection',
  A04: 'Insecure design',
  A05: 'Security misconfiguration',
  A06: 'Vulnerable and outdated components',
  A07: 'Identification and authentication failures',
  A08: 'Software and data integrity failures',
  A09: 'Security logging and monitoring failures',
  A10: 'Server-side request forgery',
  NONE: 'Not mapped to a category'
};

/** Findings first found on feature branches in the period, and whether they were fixed before the merge. */
export interface ShiftLeft {
  found: number;
  reachedDefault: number;
  fixedBeforeMerge: number;
  openOnBranch: number;
  suppressedOnBranch: number;
  fixedBeforeMergePct: number | null;
  bySource: { source: string; found: number; reachedDefault: number; fixedBeforeMerge: number; fixedBeforeMergePct: number | null }[];
}
