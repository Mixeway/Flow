package io.mixeway.mixewayflowapi.api.stats.v2;

import io.mixeway.mixewayflowapi.db.entity.Finding;
import io.mixeway.mixewayflowapi.domain.finding.FindingSql;
import org.springframework.jdbc.core.RowMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;

/**
 * Conditions on the finding {@code f} that the metrics are made of, with the parameters of
 * {@link StatsQuery#params()}. Written once here so that a number and its drill-down always count the same findings.
 */
final class StatsSql {

    static final String OPEN = FindingSql.OPEN;

    /** First found in the period. */
    static final String INTRODUCED = "(f.inserted_date >= :periodStart AND f.inserted_date < :periodEnd)";

    /** Stopped being reported in the period and has not come back. */
    static final String FIXED = "(f.status = 'REMOVED' AND f.resolved_at >= :periodStart AND f.resolved_at < :periodEnd)";

    /** Suppressed in the period and still suppressed. */
    static final String SUPPRESSED = "(f.status = 'SUPRESSED' AND f.suppressed_at >= :periodStart AND f.suppressed_at < :periodEnd)";

    static final String EXPLOITABLE = FindingSql.EXPLOITABLE;

    /** When the finding is due under its SLA; NULL when its severity has none. */
    static final String SLA_DUE = FindingSql.SLA_DUE;

    static final String BREACHED = "(" + FindingSql.SLA_DUE + " < :now)";

    static final String AT_RISK = "(" + FindingSql.SLA_DUE + " >= :now AND " + FindingSql.SLA_AT_RISK_FROM + " <= :now)";

    static final String WITHIN_SLA = "(" + FindingSql.SLA_AT_RISK_FROM + " > :now)";

    /** Days from first found to fixed. */
    static final String DAYS_TO_FIX = "(EXTRACT(EPOCH FROM (f.resolved_at - f.inserted_date)) / 86400)";

    /** Days from first found to suppressed. */
    static final String DAYS_TO_SUPPRESS = "(EXTRACT(EPOCH FROM (f.suppressed_at - f.inserted_date)) / 86400)";

    /** Whole days since first found. */
    static final String AGE_DAYS = "(CAST(:now AS DATE) - CAST(f.inserted_date AS DATE))";

    /**
     * Severity weight × 2 when exploitable × 1.5 when past the SLA × the criticality of the repository or
     * subscription {@code cr} (2 for HIGH, 0.5 for LOW).
     */
    static final String RISK = "(CASE f.severity WHEN 'CRITICAL' THEN 10 WHEN 'HIGH' THEN 5 WHEN 'MEDIUM' THEN 2 "
            + "WHEN 'LOW' THEN 0.5 ELSE 0 END * CASE WHEN " + EXPLOITABLE + " THEN 2 ELSE 1 END "
            + "* CASE WHEN " + BREACHED + " THEN 1.5 ELSE 1 END "
            + "* CASE cr.criticality WHEN 'HIGH' THEN 2 WHEN 'LOW' THEN 0.5 ELSE 1 END)";

    /** Columns of a {@link StatsV2Dtos.FindingRow}; the query adds {@link #FINDING_ROW_JOIN}. */
    static final String FINDING_ROW_COLUMNS = """
        SELECT f.id, cr.id AS repo_id, cr.name AS repo_name, t.name AS team_name, b.name AS branch_name,
               v.name AS vulnerability, f.severity, f.source, f.status, f.location, f.inserted_date,
               f.resolved_at, f.suppressed_at, f.suppressed_reason,
        """ + FindingSql.SLA_DUE + " AS sla_due, " + AGE_DAYS + " AS age_days ";

    static final String FINDING_ROW_JOIN = "LEFT JOIN coderepo_branch b ON b.id = f.coderepo_branch_id ";

    static final RowMapper<StatsV2Dtos.FindingRow> FINDING_ROW = (rs, row) -> new StatsV2Dtos.FindingRow(
            rs.getLong("id"),
            rs.getLong("repo_id"),
            rs.getString("repo_name"),
            rs.getString("team_name"),
            rs.getString("branch_name"),
            rs.getString("vulnerability"),
            rs.getString("severity"),
            rs.getString("source"),
            rs.getString("status"),
            rs.getString("location"),
            dateTime(rs, "inserted_date"),
            dateTime(rs, "resolved_at"),
            dateTime(rs, "suppressed_at"),
            rs.getString("suppressed_reason"),
            dateTime(rs, "sla_due"),
            rs.getLong("age_days"));

    /** Severities from the most to the least severe. */
    static final List<String> SEVERITIES = Arrays.stream(Finding.Severity.values()).map(Enum::name).toList();

    private StatsSql() {
    }

    static LocalDateTime dateTime(ResultSet rs, String column) throws SQLException {
        Timestamp timestamp = rs.getTimestamp(column);
        return timestamp != null ? timestamp.toLocalDateTime() : null;
    }

    /** A nullable numeric column, rounded to one decimal. */
    static Double decimal(ResultSet rs, String column) throws SQLException {
        double value = rs.getDouble(column);
        return rs.wasNull() ? null : Math.round(value * 10) / 10.0;
    }

    static Double percent(long part, long whole) {
        return whole == 0 ? null : Math.round(part * 1000.0 / whole) / 10.0;
    }

    /** Orders rows by severity, the row of every severity first. */
    static int severityRank(String severity) {
        return StatsV2Dtos.ALL_SEVERITIES.equals(severity) ? -1 : SEVERITIES.indexOf(severity);
    }
}
