// Models of GET /api/v2/repositories/{id}/findings and the rows the findings list builds from them.

export type FindingStatus = 'NEW' | 'EXISTING' | 'SUPRESSED' | 'REMOVED';
export type AiGrade = 'TRUE_POSITIVE' | 'FALSE_POSITIVE' | 'UNCERTAIN' | 'NOT_VERIFIED';

export interface RepositoryFinding {
  id: number;
  name: string;
  location: string;
  source: string;
  severity: string;
  status: FindingStatus;
  firstSeen: string;
  lastSeen: string;
  jiraTicketKey: string | null;
  suppressedUntil: string | null;
  suppressedReason: string | null;
  aiGrade: AiGrade | null;
  aiConfidence: number | null;
  exploitExists: boolean;
  /** EPSS percentile as a fraction, or null when the vulnerability has none. */
  epssPercentile: number | null;
  /** A known exploit or a high EPSS percentile. */
  exploitable: boolean;
  cwes: number[];
  /** When an open finding is due under its SLA; null when resolved or its severity has none. */
  slaDue: string | null;
  /** Severity weight × 2 exploitable × 1.5 past SLA × criticality; 0 when not open. */
  priority: number;
  /** The repository, or the cloud subscription, this finding belongs to. */
  assetId: number;
  assetName: string;
}

/**
 * One row of the list. Grouped by rule, a row stands for every place one rule fires (for SCA, every vulnerability
 * of one package, since one upgrade fixes them all); grouped by file, for every finding in one file; grouped by
 * component, for every finding on one cloud asset; ungrouped, for one finding. The details panel walks the
 * instances of the row it was opened from.
 */
export interface FindingGroup {
  key: string;
  label: string;
  /** The one location, or how many the row covers. */
  detail: string;
  detailTooltip: string;
  groupedBy: 'package' | 'rule' | 'file' | 'component' | 'none';
  source: string;
  severity: string;
  status: FindingStatus;
  firstSeen: string | null;
  lastSeen: string | null;
  count: number;
  instances: RepositoryFinding[];
  representative: RepositoryFinding;
  ids: number[];
  /** Sum of the instances' priorities. */
  priority: number;
  exploitable: number;
  exploitExists: boolean;
  epssPercentile: number | null;
  /** The earliest SLA due date among the open instances. */
  slaDue: string | null;
  aiGrade: AiGrade | null;
  aiConfidence: number | null;
  cwes: number[];
  jiraKeys: string[];
}

/** GET /api/v2/repositories/{id}/findings/{findingId}: what the details panel shows. */
export interface FindingDetails {
  finding: RepositoryFinding;
  description: string | null;
  recommendation: string | null;
  references: string | null;
  explanation: string | null;
  aiReasoning: string | null;
  aiRecommendation: string | null;
  /** The scanner's severity, only while the AI holds the finding at a lower one. */
  scannerSeverity: string | null;
  /** What the AI found a secret to be; see {@link aiClassificationLabel}. */
  aiClassification: string | null;
  /** A person re-activated a finding the AI had suppressed. */
  aiOverriddenByUser: boolean;
  component: { group: string | null; name: string; version: string } | null;
  cvssVector: string | null;
  /** OWASP Top 10 2021 codes, A01…A10. */
  owasp: string[];
  /** Days the SLA gives to fix a finding of this severity; null when none. */
  slaDays: number | null;
  criticality: 'HIGH' | 'NORMAL' | 'LOW';
  /** Every branch with the same finding, the default one first. */
  branches: { branchId: number; name: string; isDefault: boolean; status: FindingStatus; findingId: number }[];
  /** Status changes, oldest first. */
  history: { at: string; fromStatus: string; toStatus: string; suppressedReason: string | null }[];
  comments: { at: string; author: string; message: string }[];
}

const AI_CLASSIFICATION_LABELS: Record<string, string> = {
  REAL_SECRET: 'Real secret',
  TEST_CREDENTIAL: 'Test credential',
  PUBLIC_KEY_MATERIAL: 'Public key material',
  PUBLIC_IDENTIFIER: 'Public identifier',
  MOCK_OR_PLACEHOLDER: 'Mock or placeholder',
  NOT_A_SECRET: 'Not a secret',
  UNCERTAIN: 'Uncertain'
};

/** The label of a secret's AI class; an unknown class is shown as it is. */
export function aiClassificationLabel(classification: string | null | undefined): string {
  return classification ? AI_CLASSIFICATION_LABELS[classification] ?? classification : '';
}
