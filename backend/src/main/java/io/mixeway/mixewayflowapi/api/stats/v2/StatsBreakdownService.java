package io.mixeway.mixewayflowapi.api.stats.v2;

import io.mixeway.mixewayflowapi.api.stats.v2.StatsV2Dtos.BreakdownRow;
import io.mixeway.mixewayflowapi.api.stats.v2.StatsV2Dtos.FindingRow;
import io.mixeway.mixewayflowapi.api.stats.v2.StatsV2Dtos.FindingsPage;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;

/** Rankings of teams, repositories, sources, severities, vulnerabilities and components, and the findings behind them. */
@Service
@RequiredArgsConstructor
class StatsBreakdownService {

    enum Dimension { TEAM, REPOSITORY, SOURCE, SEVERITY, VULNERABILITY, COMPONENT, CWE, OWASP }

    /** The OWASP Top 10 category of findings none of whose CWEs maps to one. */
    static final String NOT_MAPPED = "NONE";

    /**
     * OWASP Top 10 2021 categories of the finding {@code f}: those its CWEs map to, and A06 (vulnerable and outdated
     * components) for every SCA finding, whose whole point is a vulnerable component.
     */
    static final String OWASP_OF_FINDING = """
        SELECT o.category FROM vulnerability_cwe vc JOIN cwe_owasp o ON o.cwe_id = vc.cwe_id
         WHERE vc.vulnerability_id = f.vulnerability_id
        UNION SELECT 'A06' WHERE f.source = 'SCA'
        """;

    /** What else narrows a drill-down: one vulnerability, component, CWE or OWASP category. */
    record FindingsNarrowing(Long vulnerabilityId, Long componentId, Integer cweId, String owaspCategory) {
        static final FindingsNarrowing NONE = new FindingsNarrowing(null, null, null, null);
    }

    enum Sort { RISK, OPEN, CRITICAL, EXPLOITABLE, BREACHED, INTRODUCED, FIXED, MTTR, REPOSITORIES }

    /** The findings a number of the statistics is made of. */
    enum FindingsMetric {
        OPEN, EXPLOITABLE, BREACHED, AT_RISK, INTRODUCED, FIXED, SUPPRESSED
    }

    private final NamedParameterJdbcTemplate jdbcTemplate;

    List<BreakdownRow> breakdown(StatsQuery query, Dimension dimension, Sort sort, int limit) {
        if (query.isEmpty()) {
            return List.of();
        }
        // Key, label, team and OWASP category of a row.
        String[] columns = switch (dimension) {
            case TEAM -> new String[]{"t.id", "t.name", "t.name", "NULL"};
            case REPOSITORY -> new String[]{"cr.id", "cr.name", "t.name", "NULL"};
            case SOURCE -> new String[]{"f.source", "f.source", "NULL", "NULL"};
            case SEVERITY -> new String[]{"f.severity", "f.severity", "NULL", "NULL"};
            case VULNERABILITY -> new String[]{"v.id", "v.name", "NULL", "NULL"};
            // A component without a group is still named: a NULL group would make the whole label NULL.
            case COMPONENT -> new String[]{"c.id", "COALESCE(NULLIF(c.groupid, '') || ':', '') || c.name || '@' || c.version", "NULL", "NULL"};
            case CWE -> new String[]{"vc.cwe_id", "'CWE-' || vc.cwe_id", "NULL", "o.category"};
            case OWASP -> new String[]{"COALESCE(oc.category, '" + NOT_MAPPED + "')", "COALESCE(oc.category, '" + NOT_MAPPED + "')", "NULL", "COALESCE(oc.category, '" + NOT_MAPPED + "')"};
        };
        // A finding counts once per CWE it has and once per OWASP category, never twice in one row.
        String componentJoin = switch (dimension) {
            case COMPONENT -> " JOIN component c ON c.id = f.component_id ";
            case CWE -> " JOIN vulnerability_cwe vc ON vc.vulnerability_id = f.vulnerability_id LEFT JOIN cwe_owasp o ON o.cwe_id = vc.cwe_id ";
            case OWASP -> " LEFT JOIN LATERAL (" + OWASP_OF_FINDING + ") oc ON TRUE ";
            default -> " ";
        };
        String open = StatsSql.OPEN;
        String sql = "SELECT CAST(" + columns[0] + " AS VARCHAR) AS k, " + columns[1] + " AS label, " + columns[2] + " AS team, "
                + columns[3] + " AS category, "
                + (dimension == Dimension.REPOSITORY ? "cr.criticality" : "NULL") + " AS criticality, "
                + "count(*) FILTER (WHERE " + open + ") AS open, "
                + "count(*) FILTER (WHERE " + open + " AND f.severity = 'CRITICAL') AS critical, "
                + "count(*) FILTER (WHERE " + open + " AND f.severity = 'HIGH') AS high, "
                + "count(*) FILTER (WHERE " + open + " AND f.severity = 'MEDIUM') AS medium, "
                + "count(*) FILTER (WHERE " + open + " AND f.severity IN ('LOW', 'INFO')) AS low, "
                + "count(*) FILTER (WHERE " + open + " AND " + StatsSql.EXPLOITABLE + ") AS exploitable, "
                + "count(*) FILTER (WHERE " + open + " AND " + StatsSql.BREACHED + ") AS breached, "
                + "COALESCE(sum(" + StatsSql.RISK + ") FILTER (WHERE " + open + "), 0) AS risk, "
                + "count(DISTINCT f.coderepo_id) FILTER (WHERE " + open + ") AS repositories, "
                + "count(*) FILTER (WHERE " + StatsSql.INTRODUCED + ") AS introduced, "
                + "count(*) FILTER (WHERE " + StatsSql.FIXED + ") AS fixed, "
                + "avg(" + StatsSql.DAYS_TO_FIX + ") FILTER (WHERE " + StatsSql.FIXED + ") AS mttr "
                + query.findingFrom() + componentJoin + query.findingWhere()
                + " GROUP BY 1, 2, 3, 4, 5"
                + " HAVING count(*) FILTER (WHERE " + open + " OR " + StatsSql.INTRODUCED + " OR " + StatsSql.FIXED + ") > 0"
                + " ORDER BY " + sortColumn(sort) + " DESC NULLS LAST, label, k LIMIT :limit";
        return jdbcTemplate.query(sql, query.params().addValue("limit", limit), (rs, row) -> new BreakdownRow(
                rs.getString("k"), rs.getString("label"), rs.getString("team"), rs.getString("category"), rs.getString("criticality"),
                rs.getLong("open"), rs.getLong("critical"), rs.getLong("high"), rs.getLong("medium"), rs.getLong("low"),
                rs.getLong("exploitable"), rs.getLong("breached"), Math.round(rs.getDouble("risk") * 10) / 10.0,
                rs.getLong("repositories"), rs.getLong("introduced"), rs.getLong("fixed"), StatsSql.decimal(rs, "mttr")));
    }

    private static String sortColumn(Sort sort) {
        return switch (sort) {
            case RISK -> "risk";
            case OPEN -> "open";
            case CRITICAL -> "critical";
            case EXPLOITABLE -> "exploitable";
            case BREACHED -> "breached";
            case INTRODUCED -> "introduced";
            case FIXED -> "fixed";
            case MTTR -> "mttr";
            case REPOSITORIES -> "repositories";
        };
    }

    /**
     * The findings counted by a number of the statistics, the most pressing first.
     *
     * @param narrowing only findings of one vulnerability, component, CWE or OWASP category, when given
     */
    FindingsPage findings(StatsQuery query, FindingsMetric metric, FindingsNarrowing narrowing, int page, int size) {
        if (query.isEmpty()) {
            return new FindingsPage(0, page, size, List.of());
        }
        MapSqlParameterSource params = query.params()
                .addValue("limit", size)
                .addValue("offset", (long) page * size);
        String where = findingsWhere(query, metric, narrowing, params);
        Long total = jdbcTemplate.queryForObject("SELECT count(*) " + query.findingFrom() + where, params, Long.class);
        List<FindingRow> items = jdbcTemplate.query(StatsSql.FINDING_ROW_COLUMNS + query.findingFrom()
                + StatsSql.FINDING_ROW_JOIN + where + " ORDER BY " + order(metric) + " LIMIT :limit OFFSET :offset", params, StatsSql.FINDING_ROW);
        return new FindingsPage(total != null ? total : 0, page, size, items);
    }

    /** Every finding counted by the metric, the most pressing first, up to the limit; for export. */
    List<FindingRow> allFindings(StatsQuery query, FindingsMetric metric, FindingsNarrowing narrowing, int limit) {
        if (query.isEmpty()) {
            return List.of();
        }
        MapSqlParameterSource params = query.params().addValue("limit", limit);
        String where = findingsWhere(query, metric, narrowing, params);
        return jdbcTemplate.query(StatsSql.FINDING_ROW_COLUMNS + query.findingFrom() + StatsSql.FINDING_ROW_JOIN
                + where + " ORDER BY " + order(metric) + " LIMIT :limit", params, StatsSql.FINDING_ROW);
    }

    private static String findingsWhere(StatsQuery query, FindingsMetric metric, FindingsNarrowing narrowing,
                                        MapSqlParameterSource params) {
        String condition = switch (metric) {
            case OPEN -> StatsSql.OPEN;
            case EXPLOITABLE -> StatsSql.OPEN + " AND " + StatsSql.EXPLOITABLE;
            case BREACHED -> StatsSql.OPEN + " AND " + StatsSql.BREACHED;
            case AT_RISK -> StatsSql.OPEN + " AND " + StatsSql.AT_RISK;
            case INTRODUCED -> StatsSql.INTRODUCED;
            case FIXED -> StatsSql.FIXED;
            case SUPPRESSED -> StatsSql.SUPPRESSED;
        };
        StringBuilder where = new StringBuilder(query.findingWhere()).append(" AND ").append(condition);
        if (narrowing.vulnerabilityId() != null) {
            where.append(" AND f.vulnerability_id = :vulnerabilityId");
            params.addValue("vulnerabilityId", narrowing.vulnerabilityId());
        }
        if (narrowing.componentId() != null) {
            where.append(" AND f.component_id = :componentId");
            params.addValue("componentId", narrowing.componentId());
        }
        if (narrowing.cweId() != null) {
            where.append(" AND EXISTS (SELECT 1 FROM vulnerability_cwe vc WHERE vc.vulnerability_id = f.vulnerability_id AND vc.cwe_id = :cweId)");
            params.addValue("cweId", narrowing.cweId());
        }
        if (narrowing.owaspCategory() != null) {
            where.append(NOT_MAPPED.equals(narrowing.owaspCategory())
                    ? " AND NOT EXISTS (" + OWASP_OF_FINDING + ")"
                    : " AND :owaspCategory IN (" + OWASP_OF_FINDING + ")");
            params.addValue("owaspCategory", narrowing.owaspCategory());
        }
        return where.toString();
    }

    private static String order(FindingsMetric metric) {
        return switch (metric) {
            case OPEN, EXPLOITABLE, BREACHED -> "f.inserted_date, f.id";
            case AT_RISK -> "sla_due, f.id";
            case INTRODUCED -> "f.inserted_date DESC, f.id DESC";
            case FIXED -> "f.resolved_at DESC, f.id DESC";
            case SUPPRESSED -> "f.suppressed_at DESC, f.id DESC";
        };
    }
}
