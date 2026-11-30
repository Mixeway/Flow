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

    enum Dimension { TEAM, REPOSITORY, SOURCE, SEVERITY, VULNERABILITY, COMPONENT }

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
        String[] columns = switch (dimension) {
            case TEAM -> new String[]{"t.id", "t.name", "t.name"};
            case REPOSITORY -> new String[]{"cr.id", "cr.name", "t.name"};
            case SOURCE -> new String[]{"f.source", "f.source", "NULL"};
            case SEVERITY -> new String[]{"f.severity", "f.severity", "NULL"};
            case VULNERABILITY -> new String[]{"v.id", "v.name", "NULL"};
            case COMPONENT -> new String[]{"c.id", "c.groupid || ':' || c.name || '@' || c.version", "NULL"};
        };
        String componentJoin = dimension == Dimension.COMPONENT ? " JOIN component c ON c.id = f.component_id " : " ";
        String open = StatsSql.OPEN;
        String sql = "SELECT CAST(" + columns[0] + " AS VARCHAR) AS k, " + columns[1] + " AS label, " + columns[2] + " AS team, "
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
                + " GROUP BY 1, 2, 3"
                + " HAVING count(*) FILTER (WHERE " + open + " OR " + StatsSql.INTRODUCED + " OR " + StatsSql.FIXED + ") > 0"
                + " ORDER BY " + sortColumn(sort) + " DESC NULLS LAST, label, k LIMIT :limit";
        return jdbcTemplate.query(sql, query.params().addValue("limit", limit), (rs, row) -> new BreakdownRow(
                rs.getString("k"), rs.getString("label"), rs.getString("team"),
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
     * @param vulnerabilityId only findings of this vulnerability, when given
     * @param componentId     only findings in this component, when given
     */
    FindingsPage findings(StatsQuery query, FindingsMetric metric, Long vulnerabilityId, Long componentId, int page, int size) {
        if (query.isEmpty()) {
            return new FindingsPage(0, page, size, List.of());
        }
        String condition = switch (metric) {
            case OPEN -> StatsSql.OPEN;
            case EXPLOITABLE -> StatsSql.OPEN + " AND " + StatsSql.EXPLOITABLE;
            case BREACHED -> StatsSql.OPEN + " AND " + StatsSql.BREACHED;
            case AT_RISK -> StatsSql.OPEN + " AND " + StatsSql.AT_RISK;
            case INTRODUCED -> StatsSql.INTRODUCED;
            case FIXED -> StatsSql.FIXED;
            case SUPPRESSED -> StatsSql.SUPPRESSED;
        };
        String order = switch (metric) {
            case OPEN, EXPLOITABLE, BREACHED -> "f.inserted_date, f.id";
            case AT_RISK -> "sla_due, f.id";
            case INTRODUCED -> "f.inserted_date DESC, f.id DESC";
            case FIXED -> "f.resolved_at DESC, f.id DESC";
            case SUPPRESSED -> "f.suppressed_at DESC, f.id DESC";
        };
        MapSqlParameterSource params = query.params()
                .addValue("limit", size)
                .addValue("offset", (long) page * size);
        StringBuilder where = new StringBuilder(query.findingWhere()).append(" AND ").append(condition);
        if (vulnerabilityId != null) {
            where.append(" AND f.vulnerability_id = :vulnerabilityId");
            params.addValue("vulnerabilityId", vulnerabilityId);
        }
        if (componentId != null) {
            where.append(" AND f.component_id = :componentId");
            params.addValue("componentId", componentId);
        }
        Long total = jdbcTemplate.queryForObject("SELECT count(*) " + query.findingFrom() + where, params, Long.class);
        List<FindingRow> items = jdbcTemplate.query(StatsSql.FINDING_ROW_COLUMNS + query.findingFrom()
                + StatsSql.FINDING_ROW_JOIN + where + " ORDER BY " + order + " LIMIT :limit OFFSET :offset", params, StatsSql.FINDING_ROW);
        return new FindingsPage(total != null ? total : 0, page, size, items);
    }
}
