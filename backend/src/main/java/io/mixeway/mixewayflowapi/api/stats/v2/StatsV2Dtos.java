package io.mixeway.mixewayflowapi.api.stats.v2;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/** What the {@code /api/v2/stats} endpoints answer. Durations are in days. */
public final class StatsV2Dtos {

    private StatsV2Dtos() {
    }

    /** Severity of the rows that cover every severity. */
    public static final String ALL_SEVERITIES = "ALL";

    /** {@code cloudSubscriptions} use the same shape as repositories: id, name and team. */
    public record FilterOptions(List<Option> teams, List<RepositoryOption> repositories, List<RepositoryOption> cloudSubscriptions,
                                List<String> sources, List<String> severities) {
    }

    public record Option(long id, String name) {
    }

    public record RepositoryOption(long id, String name, long teamId) {
    }

    /**
     * @param open              open findings now
     * @param current           what happened in the period
     * @param previous          what happened in the period of the same length before it
     * @param repositories      repositories counted, or cloud subscriptions when the filter counts cloud findings
     * @param openAtPeriodStart open findings when the period started, from the daily snapshot; null when there is
     *                          no snapshot that early or the filter counts branches the snapshot does not hold
     */
    public record Overview(LocalDate from, LocalDate to, LocalDate previousFrom, LocalDate previousTo,
                           int repositories, OpenState open, Flow current, Flow previous, Long openAtPeriodStart) {
    }

    /** Open findings: in total, per severity, known to be exploitable, past the SLA and close to it. */
    public record OpenState(long total, Map<String, Long> bySeverity, long exploitable, long slaBreached, long slaAtRisk) {
    }

    /**
     * @param introduced        findings first found in the period
     * @param fixed             findings that stopped being reported in the period and are still gone
     * @param suppressed        findings suppressed in the period and still suppressed
     * @param reopened          fixed findings that came back in the period
     * @param netNew            introduced − fixed − suppressed; below zero the backlog shrinks
     * @param mttrDays          mean time from first found to fixed, of the findings fixed in the period
     * @param slaCompliancePct  share of the findings fixed in the period (with an SLA) that were fixed in time
     */
    public record Flow(long introduced, long fixed, long suppressed, long reopened, long netNew,
                       Double mttrDays, Double slaCompliancePct) {
    }

    /**
     * @param points          one point per bucket, the value of each group
     * @param backfilledUntil last day of the backlog history rebuilt from older statistics, which only knows
     *                        counts; null when the trend has none
     */
    public record Trend(String metric, String granularity, String groupBy, List<TrendPoint> points,
                        LocalDate backfilledUntil) {
    }

    public record TrendPoint(LocalDate bucket, Map<String, Long> values) {
    }

    public record Aging(List<AgingRow> bySeverity, Double medianAgeDays, List<FindingRow> oldest) {
    }

    public record AgingRow(String severity, long days0to7, long days8to30, long days31to90, long days91to180,
                           long over180) {
    }

    public record Remediation(List<RemediationRow> bySeverity, List<MttrPoint> monthly, List<TriageRow> triage,
                              long reopened, Double reopenRatePct) {
    }

    /** Findings fixed in the period: how long they took, and how many took up to 7, 30, 90 days or longer. */
    public record RemediationRow(String severity, long fixed, Double mttrDays, Double medianDays, Double p90Days,
                                 long within7, long within30, long within90, long over90) {
    }

    public record MttrPoint(LocalDate month, long fixed, Double mttrDays) {
    }

    /** Findings accepted or marked won't fix in the period, and how long that decision took. */
    public record TriageRow(String severity, long suppressed, Double meanDays, Double medianDays) {
    }

    public record Sla(List<SlaStatusRow> open, List<SlaComplianceRow> compliance, List<FindingRow> dueSoon) {
    }

    public record SlaStatusRow(String severity, long withinSla, long atRisk, long breached, long noSla) {
    }

    public record SlaComplianceRow(long teamId, String teamName, String severity, long fixed, long fixedWithinSla,
                                   Double compliancePct) {
    }

    /**
     * One team, repository, source, severity, vulnerability, component, CWE or OWASP category. The open counts are of
     * now, the introduced and fixed counts and the MTTR of the period. A finding with several CWEs counts in each of
     * their rows. {@code owaspCategory} is the OWASP Top 10 2021 category (A01–A10) of a CWE or OWASP row,
     * {@code criticality} the criticality of a repository or subscription row.
     */
    public record BreakdownRow(String key, String label, String teamName, String owaspCategory, String criticality, long open, long critical, long high,
                               long medium, long low, long exploitable, long breached, double riskScore,
                               long affectedRepositories, long introduced, long fixed, Double mttrDays) {
    }

    public record FindingRow(long id, long repositoryId, String repositoryName, String teamName, String branchName,
                             String vulnerability, String severity, String source, String status, String location,
                             LocalDateTime firstSeen, LocalDateTime resolvedAt, LocalDateTime suppressedAt,
                             String suppressedReason, LocalDateTime slaDue, long ageDays) {
    }

    public record FindingsPage(long total, int page, int size, List<FindingRow> items) {
    }

    /**
     * Whether the scanners run on the repositories in scope.
     *
     * @param scanners          per scanner, the repositories it scanned in the period
     * @param notScannedIn7Days repositories whose last scan is more than 7 days old, or that were never scanned
     * @param neverScanned      repositories without any scan
     * @param stalest           the repositories scanned longest ago (never scanned first)
     */
    public record Coverage(int repositories, List<ScannerCoverage> scanners, long notScannedIn7Days,
                           long notScannedIn30Days, long neverScanned, List<ScanVolumePoint> volume,
                           List<RepositoryScan> stalest) {
    }

    /** {@code coveragePct} is the share of the repositories in scope the scanner scanned in the period. */
    public record ScannerCoverage(String scanner, long repositoriesScanned, Double coveragePct) {
    }

    public record ScanVolumePoint(LocalDate bucket, long scans, long repositories) {
    }

    public record RepositoryScan(long repositoryId, String repositoryName, String teamName, LocalDateTime lastScan,
                                 Long daysSinceLastScan) {
    }

    /**
     * What the AI verification said about the findings first found in the period.
     *
     * @param autoSuppressed findings the AI judged false positive that are suppressed as such
     */
    public record AiTriage(long introduced, long verified, Double verifiedPct, long truePositive, long falsePositive,
                           long uncertain, long autoSuppressed, List<AiConfidenceBand> confidence,
                           List<AiSourceRow> bySource) {
    }

    /** Verdicts by how sure the AI was: below 0.5, 0.5 to 0.8, 0.8 and above. */
    public record AiConfidenceBand(String band, long verdicts) {
    }

    public record AiSourceRow(String source, long introduced, long verified, long truePositive, long falsePositive,
                              long uncertain) {
    }

    /**
     * What happened to the findings first found on other branches than the default one in the period.
     *
     * @param found              findings first found on a feature branch
     * @param reachedDefault     those also found on the default branch: they were merged
     * @param fixedBeforeMerge   those fixed on the feature branch that never reached the default branch
     * @param openOnBranch       those still open on the feature branch that have not reached the default branch
     * @param fixedBeforeMergePct fixedBeforeMerge out of found
     */
    public record ShiftLeft(long found, long reachedDefault, long fixedBeforeMerge, long openOnBranch,
                            long suppressedOnBranch, Double fixedBeforeMergePct, List<ShiftLeftRow> bySource) {
    }

    public record ShiftLeftRow(String source, long found, long reachedDefault, long fixedBeforeMerge, Double fixedBeforeMergePct) {
    }
}
