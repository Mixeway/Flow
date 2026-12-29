package io.mixeway.mixewayflowapi.api.stats.v2;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import io.mixeway.mixewayflowapi.domain.finding.FindingSql;
import io.mixeway.mixewayflowapi.integrations.scanner.sast.service.SastDeveloperFacingReasoning;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.sql.Array;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;

/**
 * The findings of one branch of a repository, with what decides which to fix first: the priority (the same risk
 * the dashboard sums per repository), whether the vulnerability is exploitable, when the SLA is due, the CWEs and
 * the AI verdict. Worked out in SQL from the same fragments as the statistics, so the numbers agree.
 */
@Service
@RequiredArgsConstructor
class RepositoryFindingsService {

    /**
     * One finding of the list.
     *
     * @param epssPercentile the EPSS percentile of the vulnerability as a fraction, or null when it has none
     * @param exploitable    a known exploit or an EPSS percentile high enough to count as exploitable
     * @param slaDue         when an open finding is due under its SLA; null when resolved or its severity has none
     * @param priority       severity weight × 2 when exploitable × 1.5 when past the SLA × the criticality of the
     *                       repository; 0 when not open. The open findings' priorities add up to the risk of the
     *                       repository on the dashboard.
     * @param assetId        the repository, or the cloud subscription, the finding belongs to
     * @param assetName      that repository's or subscription's name
     */
    record RepositoryFinding(long id, String name, String location, String source, String severity, String status,
                             LocalDateTime firstSeen, LocalDateTime lastSeen, String jiraTicketKey,
                             LocalDate suppressedUntil, String suppressedReason, String aiGrade, Double aiConfidence,
                             boolean exploitExists, Double epssPercentile, boolean exploitable, List<Integer> cwes,
                             LocalDateTime slaDue, double priority, long assetId, String assetName) {
    }

    /**
     * What the details panel shows beyond the row: why the finding matters, where it is, what to do about it and
     * what happened to it.
     *
     * @param owasp        OWASP Top 10 2021 codes (A01…A10) its CWEs map to, and A06 for a vulnerable component
     * @param slaDays      days its SLA gives to fix a finding of its severity; null when none
     * @param branches     every branch of the repository with the same finding (same vulnerability and location)
     * @param history      status changes, oldest first
     * @param scannerSeverity    the scanner's severity, only while the AI assessment holds the finding at a lower
     *                           one; null otherwise
     * @param aiClassification   what the AI found a secret to be; null without such an assessment
     * @param aiOverriddenByUser a person re-activated a finding the AI had suppressed
     */
    record FindingDetails(RepositoryFinding finding, String description, String recommendation, String references,
                          String explanation, String aiReasoning, String aiRecommendation, String scannerSeverity,
                          String aiClassification, boolean aiOverriddenByUser, ComponentInfo component,
                          String cvssVector, List<String> owasp, Integer slaDays, String criticality,
                          List<BranchPresence> branches, List<StatusEvent> history, List<CommentEntry> comments) {
    }

    record ComponentInfo(String group, String name, String version) {
    }

    record BranchPresence(long branchId, String name, boolean isDefault, String status, long findingId) {
    }

    record StatusEvent(LocalDateTime at, String fromStatus, String toStatus, String suppressedReason) {
    }

    record CommentEntry(LocalDateTime at, String author, String message) {
    }

    private final NamedParameterJdbcTemplate jdbcTemplate;

    /**
     * @param query    limited to the one repository, which the caller may see
     * @param branchId the branch, or null for the default branch; a branch of another repository has no findings here
     */
    List<RepositoryFinding> findings(StatsQuery query, long repoId, Long branchId) {
        MapSqlParameterSource params = query.params()
                .addValue("repoId", repoId)
                .addValue("branchId", branchId);
        String where = "WHERE f.coderepo_id = :repoId AND f.coderepo_branch_id = COALESCE(CAST(:branchId AS BIGINT), cr.default_branch_id)";
        return jdbcTemplate.query(rowSql(query, where) + " ORDER BY priority DESC, f.id", params, RepositoryFindingsService::row);
    }

    /**
     * The findings of every repository or subscription in the query, the highest priority first.
     * Code findings are the default branch of each repository, the same ones the statistics count.
     * An empty scope (a team with no repositories, a filter the user may not see) is an empty list.
     */
    List<RepositoryFinding> findings(StatsQuery query) {
        if (query.isEmpty()) {
            return List.of();
        }
        return jdbcTemplate.query(rowSql(query, query.findingWhere()) + " ORDER BY priority DESC, f.id",
                query.params(), RepositoryFindingsService::row);
    }

    /**
     * @param query limited to the one repository, which the caller may see
     * @throws ResponseStatusException 404 when the finding is not one of the repository's
     */
    FindingDetails details(StatsQuery query, long repoId, long findingId) {
        MapSqlParameterSource params = query.params()
                .addValue("repoId", repoId)
                .addValue("findingId", findingId);
        String where = "WHERE f.coderepo_id = :repoId AND f.id = :findingId";
        return details(query, params, where);
    }

    /**
     * One finding of an asset in the query. The list shows the default branch only; a link to the same finding on
     * another branch of those assets still opens. A finding of an asset outside the query is not found.
     */
    FindingDetails details(StatsQuery query, long findingId) {
        if (query.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        MapSqlParameterSource params = query.params().addValue("findingId", findingId);
        return details(query, params, query.findingWhereOnEveryBranch() + " AND f.id = :findingId");
    }

    private FindingDetails details(StatsQuery query, MapSqlParameterSource params, String where) {
        RepositoryFinding finding = jdbcTemplate.query(rowSql(query, where), params, RepositoryFindingsService::row)
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        return detailsOf(query, finding, params, where);
    }

    private FindingDetails detailsOf(StatsQuery query, RepositoryFinding finding, MapSqlParameterSource params, String where) {
        return jdbcTemplate.queryForObject("""
            SELECT v.description, v.recommendation, v.ref, v.vector, f.explanation, f.ai_verification_grade,
                   f.ai_verification_reasoning, f.ai_verification_recommendation, c.groupid, c.name AS component_name,
                   c.version, cr.criticality, sla.days AS sla_days, f.original_severity, f.ai_classification,
                   f.ai_overridden_by_user
            """ + query.findingFrom() + """
              LEFT JOIN component c ON c.id = f.component_id
             """ + where, params, (rs, row) -> {
            String grade = rs.getString("ai_verification_grade");
            boolean verified = grade != null && !"NOT_VERIFIED".equals(grade);
            Integer slaDays = rs.getInt("sla_days");
            if (rs.wasNull()) {
                slaDays = null;
            }
            String componentName = rs.getString("component_name");
            return new FindingDetails(finding, blankToNull(rs.getString("description")),
                    blankToNull(rs.getString("recommendation")), blankToNull(rs.getString("ref")),
                    blankToNull(rs.getString("explanation")),
                    verified ? blankToNull(SastDeveloperFacingReasoning.forDisplay(rs.getString("ai_verification_reasoning"))) : null,
                    verified ? blankToNull(SastDeveloperFacingReasoning.recommendationForDisplay(grade,
                            rs.getString("ai_verification_recommendation"))) : null,
                    rs.getString("original_severity"), rs.getString("ai_classification"),
                    rs.getBoolean("ai_overridden_by_user"),
                    componentName != null ? new ComponentInfo(blankToNull(rs.getString("groupid")), componentName, rs.getString("version")) : null,
                    blankToNull(rs.getString("vector")), owasp(params), slaDays, rs.getString("criticality"),
                    branches(params), history(params), comments(params));
        });
    }

    private List<String> owasp(MapSqlParameterSource params) {
        return jdbcTemplate.queryForList("SELECT DISTINCT o.category FROM finding f, LATERAL ("
                + StatsBreakdownService.OWASP_OF_FINDING + ") o WHERE f.id = :findingId ORDER BY 1", params, String.class);
    }

    private List<BranchPresence> branches(MapSqlParameterSource params) {
        return jdbcTemplate.query("""
            SELECT b.id, b.name, b.id = cr.default_branch_id AS is_default, same.status, same.id AS finding_id
              FROM finding f
              JOIN coderepo cr ON cr.id = f.coderepo_id
              JOIN finding same ON same.coderepo_id = f.coderepo_id AND same.vulnerability_id = f.vulnerability_id
                               AND same.location = f.location
              JOIN coderepo_branch b ON b.id = same.coderepo_branch_id
             WHERE f.id = :findingId
             ORDER BY is_default DESC, b.name
            """, params, (rs, row) -> new BranchPresence(rs.getLong("id"), rs.getString("name"),
                rs.getBoolean("is_default"), rs.getString("status"), rs.getLong("finding_id")));
    }

    private List<StatusEvent> history(MapSqlParameterSource params) {
        return jdbcTemplate.query("""
            SELECT occurred_at, from_status, to_status, suppressed_reason
              FROM finding_event WHERE finding_id = :findingId ORDER BY occurred_at, id
            """, params, (rs, row) -> new StatusEvent(StatsSql.dateTime(rs, "occurred_at"), rs.getString("from_status"),
                rs.getString("to_status"), rs.getString("suppressed_reason")));
    }

    private List<CommentEntry> comments(MapSqlParameterSource params) {
        return jdbcTemplate.query("""
            SELECT cm.created_date, COALESCE(u.username, 'AI') AS author, cm.message
              FROM comment cm LEFT JOIN users u ON u.id = cm.user_id
             WHERE cm.finding_id = :findingId ORDER BY cm.created_date, cm.id
            """, params, (rs, row) -> new CommentEntry(StatsSql.dateTime(rs, "created_date"), rs.getString("author"),
                rs.getString("message")));
    }

    /**
     * The name of the finding's vulnerability. Gitleaks gives no description for custom rules, and the description
     * named a secret's vulnerability, so such secrets shared one blank name. Scans now name them after their rule
     * and the existing ones were renamed, but a blank name is still shown as the rule (or as an unnamed finding).
     */
    static final String DISPLAY_NAME = "COALESCE(NULLIF(btrim(v.name), ''), CASE WHEN f.source = 'SECRETS' AND "
            + FindingSql.SECRET_RULE + " IS NOT NULL THEN '" + FindingSql.SECRET_RULE_PREFIX + "' || " + FindingSql.SECRET_RULE
            + " ELSE 'Unnamed ' || replace(lower(f.source), '_', ' ') || ' finding' END)";

    /** One finding row. {@code whereClause} starts with {@code WHERE} and may use the aliases of {@link StatsQuery#findingFrom()}. */
    private static String rowSql(StatsQuery query, String whereClause) {
        return """
            SELECT f.id, %s AS name, f.location, f.source, f.severity, f.status, f.inserted_date,
                   COALESCE(f.last_seen_at, f.updated_date) AS last_seen, f.jira_ticket_key, f.suppressed_until,
                   f.suppressed_reason, f.ai_verification_grade, f.ai_verification_confidence,
                   COALESCE(v.exploit_exists, FALSE) AS exploit_exists,
                   CASE WHEN v.epss_percentile > 1 THEN v.epss_percentile / 100 ELSE v.epss_percentile END AS epss_percentile,
                   %s AS exploitable,
                   CASE WHEN %s THEN %s END AS sla_due,
                   CASE WHEN %s THEN %s ELSE 0 END AS priority,
                   ARRAY(SELECT vc.cwe_id FROM vulnerability_cwe vc WHERE vc.vulnerability_id = v.id ORDER BY vc.cwe_id) AS cwes,
                   cr.id AS asset_id, cr.name AS asset_name
              %s
             %s
            """.formatted(DISPLAY_NAME, StatsSql.EXPLOITABLE, StatsSql.OPEN, StatsSql.SLA_DUE, StatsSql.OPEN, StatsSql.RISK,
                query.findingFrom(), whereClause);
    }

    private static RepositoryFinding row(ResultSet rs, int row) throws SQLException {
        Date suppressedUntil = rs.getDate("suppressed_until");
        return new RepositoryFinding(rs.getLong("id"), rs.getString("name"), rs.getString("location"),
                rs.getString("source"), rs.getString("severity"), rs.getString("status"),
                StatsSql.dateTime(rs, "inserted_date"), StatsSql.dateTime(rs, "last_seen"),
                rs.getString("jira_ticket_key"), suppressedUntil != null ? suppressedUntil.toLocalDate() : null,
                rs.getString("suppressed_reason"), rs.getString("ai_verification_grade"),
                nullableDouble(rs.getDouble("ai_verification_confidence"), rs.wasNull()),
                rs.getBoolean("exploit_exists"),
                nullableDouble(rs.getDouble("epss_percentile"), rs.wasNull()),
                rs.getBoolean("exploitable"), integers(rs.getArray("cwes")),
                StatsSql.dateTime(rs, "sla_due"), Math.round(rs.getDouble("priority") * 100) / 100.0,
                rs.getLong("asset_id"), rs.getString("asset_name"));
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static Double nullableDouble(double value, boolean wasNull) {
        return wasNull ? null : value;
    }

    private static List<Integer> integers(Array array) throws SQLException {
        if (array == null) {
            return List.of();
        }
        Object[] values = (Object[]) array.getArray();
        return Arrays.stream(values).map(value -> ((Number) value).intValue()).toList();
    }
}
