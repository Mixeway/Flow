package io.mixeway.mixewayflowapi.api.stats.v2;

import io.mixeway.mixewayflowapi.api.stats.v2.StatsV2Dtos.*;
import io.mixeway.mixewayflowapi.db.entity.Finding;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The overview, aging, remediation and SLA statistics. */
@Service
@RequiredArgsConstructor
class StatsMetricsService {

    private static final int DUE_SOON_DAYS = 7;

    private final NamedParameterJdbcTemplate jdbcTemplate;

    FilterOptions filterOptions(StatsQuery query) {
        return new FilterOptions(
                query.teams().stream().map(team -> new Option(team.getId(), team.getName())).toList(),
                query.repos().stream().map(repo -> new RepositoryOption(repo.getId(), repo.getName(), repo.getTeam().getId())).toList(),
                query.subscriptions().stream().map(subscription -> new RepositoryOption(subscription.getId(), subscription.getName(), subscription.getTeam().getId())).toList(),
                Arrays.stream(Finding.Source.values()).map(Enum::name).toList(),
                StatsSql.SEVERITIES);
    }

    Overview overview(StatsQuery query) {
        StatsFilter filter = query.filter();
        LocalDate previousFrom = query.previousFrom();
        LocalDate previousTo = query.previousTo();
        if (query.isEmpty()) {
            Flow none = new Flow(0, 0, 0, 0, 0, null, null);
            return new Overview(filter.from(), filter.to(), previousFrom, previousTo, 0,
                    new OpenState(0, emptySeverityMap(), 0, 0, 0), none, none, null);
        }
        MapSqlParameterSource previous = query.params()
                .addValue("periodStart", previousFrom.atStartOfDay())
                .addValue("periodEnd", previousTo.plusDays(1).atStartOfDay());
        return new Overview(filter.from(), filter.to(), previousFrom, previousTo, query.assetCount(),
                openState(query), flow(query, query.params()), flow(query, previous), openAtPeriodStart(query));
    }

    private OpenState openState(StatsQuery query) {
        String sql = "SELECT f.severity, count(*) AS total, "
                + "count(*) FILTER (WHERE " + StatsSql.EXPLOITABLE + ") AS exploitable, "
                + "count(*) FILTER (WHERE " + StatsSql.BREACHED + ") AS breached, "
                + "count(*) FILTER (WHERE " + StatsSql.AT_RISK + ") AS at_risk "
                + query.findingFrom() + query.findingWhere() + " AND " + StatsSql.OPEN
                + " GROUP BY f.severity";
        Map<String, Long> bySeverity = emptySeverityMap();
        long[] totals = new long[4];
        jdbcTemplate.query(sql, query.params(), rs -> {
            bySeverity.put(rs.getString("severity"), rs.getLong("total"));
            totals[0] += rs.getLong("total");
            totals[1] += rs.getLong("exploitable");
            totals[2] += rs.getLong("breached");
            totals[3] += rs.getLong("at_risk");
        });
        return new OpenState(totals[0], bySeverity, totals[1], totals[2], totals[3]);
    }

    private Flow flow(StatsQuery query, MapSqlParameterSource params) {
        String sql = "SELECT count(*) FILTER (WHERE " + StatsSql.INTRODUCED + ") AS introduced, "
                + "count(*) FILTER (WHERE " + StatsSql.FIXED + ") AS fixed, "
                + "count(*) FILTER (WHERE " + StatsSql.SUPPRESSED + ") AS suppressed, "
                + "avg(" + StatsSql.DAYS_TO_FIX + ") FILTER (WHERE " + StatsSql.FIXED + ") AS mttr, "
                + "count(*) FILTER (WHERE " + StatsSql.FIXED + " AND sla.days IS NOT NULL) AS fixed_with_sla, "
                + "count(*) FILTER (WHERE " + StatsSql.FIXED + " AND f.resolved_at <= " + StatsSql.SLA_DUE + ") AS fixed_within_sla "
                + query.findingFrom() + query.findingWhere();
        long reopened = reopened(query, params);
        return jdbcTemplate.queryForObject(sql, params, (rs, row) -> {
            long introduced = rs.getLong("introduced");
            long fixed = rs.getLong("fixed");
            long suppressed = rs.getLong("suppressed");
            return new Flow(introduced, fixed, suppressed, reopened, introduced - fixed - suppressed,
                    StatsSql.decimal(rs, "mttr"),
                    StatsSql.percent(rs.getLong("fixed_within_sla"), rs.getLong("fixed_with_sla")));
        });
    }

    /** Fixed findings that came back in the period; known since the history of statuses is kept. */
    long reopened(StatsQuery query, MapSqlParameterSource params) {
        String sql = "SELECT count(*) FROM finding_event e JOIN finding f ON f.id = e.finding_id "
                + query.findingJoins() + query.findingWhere()
                + " AND e.from_status = 'REMOVED' AND e.to_status IN ('NEW', 'EXISTING')"
                + " AND e.occurred_at >= :periodStart AND e.occurred_at < :periodEnd";
        Long count = jdbcTemplate.queryForObject(sql, params, Long.class);
        return count != null ? count : 0;
    }

    private Long openAtPeriodStart(StatsQuery query) {
        if (!query.snapshotAvailable()) {
            return null;
        }
        String sql = "SELECT sum(" + query.snapshotOpenColumn() + ") " + query.snapshotFrom() + query.snapshotWhere()
                + " AND s.snapshot_date = (SELECT max(snapshot_date) FROM finding_daily_snapshot"
                + " WHERE " + query.snapshotAssetColumn() + " IS NOT NULL AND snapshot_date <= :fromDate)";
        Long open = jdbcTemplate.queryForObject(sql, query.params(), Long.class);
        if (open != null) {
            return open;
        }
        // No row of the repositories on that day: a snapshot taken then counts them as having none open.
        Integer snapshots = jdbcTemplate.queryForObject("SELECT count(*) FROM finding_daily_snapshot "
                + "WHERE " + query.snapshotAssetColumn() + " IS NOT NULL AND snapshot_date <= :fromDate", query.params(), Integer.class);
        return snapshots != null && snapshots > 0 ? 0L : null;
    }

    Aging aging(StatsQuery query, int limit) {
        if (query.isEmpty()) {
            return new Aging(List.of(), null, List.of());
        }
        String age = StatsSql.AGE_DAYS;
        String sql = "SELECT f.severity, "
                + "count(*) FILTER (WHERE " + age + " <= 7) AS d7, "
                + "count(*) FILTER (WHERE " + age + " BETWEEN 8 AND 30) AS d30, "
                + "count(*) FILTER (WHERE " + age + " BETWEEN 31 AND 90) AS d90, "
                + "count(*) FILTER (WHERE " + age + " BETWEEN 91 AND 180) AS d180, "
                + "count(*) FILTER (WHERE " + age + " > 180) AS older "
                + query.findingFrom() + query.findingWhere() + " AND " + StatsSql.OPEN + " GROUP BY f.severity";
        List<AgingRow> rows = new ArrayList<>(jdbcTemplate.query(sql, query.params(), (rs, row) -> new AgingRow(
                rs.getString("severity"), rs.getLong("d7"), rs.getLong("d30"), rs.getLong("d90"),
                rs.getLong("d180"), rs.getLong("older"))));
        rows.sort(Comparator.comparingInt(row -> StatsSql.severityRank(row.severity())));

        String medianSql = "SELECT percentile_cont(0.5) WITHIN GROUP (ORDER BY " + age + ") AS median "
                + query.findingFrom() + query.findingWhere() + " AND " + StatsSql.OPEN;
        Double median = jdbcTemplate.queryForObject(medianSql, query.params(), (rs, row) -> StatsSql.decimal(rs, "median"));

        String oldestSql = StatsSql.FINDING_ROW_COLUMNS + query.findingFrom() + StatsSql.FINDING_ROW_JOIN
                + query.findingWhere() + " AND " + StatsSql.OPEN + " ORDER BY f.inserted_date, f.id LIMIT :limit";
        List<FindingRow> oldest = jdbcTemplate.query(oldestSql, query.params().addValue("limit", limit), StatsSql.FINDING_ROW);
        return new Aging(rows, median, oldest);
    }

    Remediation remediation(StatsQuery query) {
        if (query.isEmpty()) {
            return new Remediation(List.of(), List.of(), List.of(), 0, null);
        }
        String days = StatsSql.DAYS_TO_FIX;
        String sql = "SELECT COALESCE(f.severity, '" + StatsV2Dtos.ALL_SEVERITIES + "') AS severity, count(*) AS fixed, "
                + "avg(" + days + ") AS mean, "
                + "percentile_cont(0.5) WITHIN GROUP (ORDER BY " + days + ") AS median, "
                + "percentile_cont(0.9) WITHIN GROUP (ORDER BY " + days + ") AS p90, "
                + "count(*) FILTER (WHERE " + days + " <= 7) AS d7, "
                + "count(*) FILTER (WHERE " + days + " > 7 AND " + days + " <= 30) AS d30, "
                + "count(*) FILTER (WHERE " + days + " > 30 AND " + days + " <= 90) AS d90, "
                + "count(*) FILTER (WHERE " + days + " > 90) AS older "
                + query.findingFrom() + query.findingWhere() + " AND " + StatsSql.FIXED
                + " GROUP BY GROUPING SETS ((f.severity), ())";
        List<RemediationRow> rows = new ArrayList<>(jdbcTemplate.query(sql, query.params(), (rs, row) -> new RemediationRow(
                rs.getString("severity"), rs.getLong("fixed"), StatsSql.decimal(rs, "mean"),
                StatsSql.decimal(rs, "median"), StatsSql.decimal(rs, "p90"),
                rs.getLong("d7"), rs.getLong("d30"), rs.getLong("d90"), rs.getLong("older"))));
        rows.sort(Comparator.comparingInt(row -> StatsSql.severityRank(row.severity())));

        String monthlySql = "SELECT CAST(date_trunc('month', f.resolved_at) AS DATE) AS month, count(*) AS fixed, "
                + "avg(" + days + ") AS mean "
                + query.findingFrom() + query.findingWhere() + " AND " + StatsSql.FIXED + " GROUP BY 1 ORDER BY 1";
        List<MttrPoint> monthly = jdbcTemplate.query(monthlySql, query.params(), (rs, row) -> new MttrPoint(
                rs.getObject("month", LocalDate.class), rs.getLong("fixed"), StatsSql.decimal(rs, "mean")));

        String triageDays = StatsSql.DAYS_TO_SUPPRESS;
        String triageSql = "SELECT COALESCE(f.severity, '" + StatsV2Dtos.ALL_SEVERITIES + "') AS severity, count(*) AS suppressed, "
                + "avg(" + triageDays + ") AS mean, percentile_cont(0.5) WITHIN GROUP (ORDER BY " + triageDays + ") AS median "
                + query.findingFrom() + query.findingWhere() + " AND " + StatsSql.SUPPRESSED
                + " AND f.suppressed_reason IN ('ACCEPTED', 'WONT_FIX') GROUP BY GROUPING SETS ((f.severity), ())";
        List<TriageRow> triage = new ArrayList<>(jdbcTemplate.query(triageSql, query.params(), (rs, row) -> new TriageRow(
                rs.getString("severity"), rs.getLong("suppressed"), StatsSql.decimal(rs, "mean"), StatsSql.decimal(rs, "median"))));
        triage.sort(Comparator.comparingInt(row -> StatsSql.severityRank(row.severity())));

        long reopened = reopened(query, query.params());
        long fixed = rows.stream().filter(row -> StatsV2Dtos.ALL_SEVERITIES.equals(row.severity()))
                .mapToLong(RemediationRow::fixed).findFirst().orElse(0);
        return new Remediation(rows, monthly, triage, reopened, StatsSql.percent(reopened, fixed));
    }

    Sla sla(StatsQuery query, int limit) {
        if (query.isEmpty()) {
            return new Sla(List.of(), List.of(), List.of());
        }
        String statusSql = "SELECT f.severity, "
                + "count(*) FILTER (WHERE " + StatsSql.WITHIN_SLA + ") AS within_sla, "
                + "count(*) FILTER (WHERE " + StatsSql.AT_RISK + ") AS at_risk, "
                + "count(*) FILTER (WHERE " + StatsSql.BREACHED + ") AS breached, "
                + "count(*) FILTER (WHERE sla.days IS NULL) AS no_sla "
                + query.findingFrom() + query.findingWhere() + " AND " + StatsSql.OPEN + " GROUP BY f.severity";
        List<SlaStatusRow> status = new ArrayList<>(jdbcTemplate.query(statusSql, query.params(), (rs, row) -> new SlaStatusRow(
                rs.getString("severity"), rs.getLong("within_sla"), rs.getLong("at_risk"), rs.getLong("breached"), rs.getLong("no_sla"))));
        status.sort(Comparator.comparingInt(row -> StatsSql.severityRank(row.severity())));

        String complianceSql = "SELECT t.id AS team_id, t.name AS team_name, f.severity, count(*) AS fixed, "
                + "count(*) FILTER (WHERE f.resolved_at <= " + StatsSql.SLA_DUE + ") AS within_sla "
                + query.findingFrom() + query.findingWhere() + " AND " + StatsSql.FIXED + " AND sla.days IS NOT NULL"
                + " GROUP BY t.id, t.name, f.severity";
        List<SlaComplianceRow> compliance = new ArrayList<>(jdbcTemplate.query(complianceSql, query.params(), (rs, row) -> new SlaComplianceRow(
                rs.getLong("team_id"), rs.getString("team_name"), rs.getString("severity"), rs.getLong("fixed"),
                rs.getLong("within_sla"), StatsSql.percent(rs.getLong("within_sla"), rs.getLong("fixed")))));
        compliance.sort(Comparator.comparing(SlaComplianceRow::teamName)
                .thenComparingInt(row -> StatsSql.severityRank(row.severity())));

        String dueSoonSql = StatsSql.FINDING_ROW_COLUMNS + query.findingFrom() + StatsSql.FINDING_ROW_JOIN
                + query.findingWhere() + " AND " + StatsSql.OPEN
                + " AND " + StatsSql.SLA_DUE + " >= :now"
                + " AND " + StatsSql.SLA_DUE + " < :dueSoonUntil"
                + " ORDER BY sla_due, f.id LIMIT :limit";
        List<FindingRow> dueSoon = jdbcTemplate.query(dueSoonSql, query.params()
                .addValue("dueSoonUntil", query.now().plusDays(DUE_SOON_DAYS))
                .addValue("limit", limit), StatsSql.FINDING_ROW);
        return new Sla(status, compliance, dueSoon);
    }

    private static Map<String, Long> emptySeverityMap() {
        Map<String, Long> bySeverity = new LinkedHashMap<>();
        StatsSql.SEVERITIES.forEach(severity -> bySeverity.put(severity, 0L));
        return bySeverity;
    }
}
