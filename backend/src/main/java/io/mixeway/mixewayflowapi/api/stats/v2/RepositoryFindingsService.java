package io.mixeway.mixewayflowapi.api.stats.v2;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Array;
import java.sql.Date;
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
     */
    record RepositoryFinding(long id, String name, String location, String source, String severity, String status,
                             LocalDateTime firstSeen, LocalDateTime lastSeen, String jiraTicketKey,
                             LocalDate suppressedUntil, String suppressedReason, String aiGrade, Double aiConfidence,
                             boolean exploitExists, Double epssPercentile, boolean exploitable, List<Integer> cwes,
                             LocalDateTime slaDue, double priority) {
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
        String sql = """
            SELECT f.id, v.name, f.location, f.source, f.severity, f.status, f.inserted_date,
                   COALESCE(f.last_seen_at, f.updated_date) AS last_seen, f.jira_ticket_key, f.suppressed_until,
                   f.suppressed_reason, f.ai_verification_grade, f.ai_verification_confidence,
                   COALESCE(v.exploit_exists, FALSE) AS exploit_exists,
                   CASE WHEN v.epss_percentile > 1 THEN v.epss_percentile / 100 ELSE v.epss_percentile END AS epss_percentile,
                   %s AS exploitable,
                   CASE WHEN %s THEN %s END AS sla_due,
                   CASE WHEN %s THEN %s ELSE 0 END AS priority,
                   ARRAY(SELECT vc.cwe_id FROM vulnerability_cwe vc WHERE vc.vulnerability_id = v.id ORDER BY vc.cwe_id) AS cwes
              %s
             WHERE f.coderepo_id = :repoId
               AND f.coderepo_branch_id = COALESCE(CAST(:branchId AS BIGINT), cr.default_branch_id)
             ORDER BY priority DESC, f.id
            """.formatted(StatsSql.EXPLOITABLE, StatsSql.OPEN, StatsSql.SLA_DUE, StatsSql.OPEN, StatsSql.RISK,
                query.findingFrom());
        return jdbcTemplate.query(sql, params, (rs, row) -> {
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
                    StatsSql.dateTime(rs, "sla_due"), Math.round(rs.getDouble("priority") * 100) / 100.0);
        });
    }

    private static Double nullableDouble(double value, boolean wasNull) {
        return wasNull ? null : value;
    }

    private static List<Integer> integers(Array array) throws java.sql.SQLException {
        if (array == null) {
            return List.of();
        }
        Object[] values = (Object[]) array.getArray();
        return Arrays.stream(values).map(value -> ((Number) value).intValue()).toList();
    }
}
