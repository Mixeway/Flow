package io.mixeway.mixewayflowapi.api.stats.v2;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The repositories the user may see, each with what it takes to judge it at a glance: its open findings by severity
 * (default branch), those past the SLA or exploitable, its risk, the status of its scanners, when it was last
 * scanned and how its backlog moved over the last two weeks.
 */
@Service
@RequiredArgsConstructor
class RepositoryListService {

    /** Days of backlog history each row carries. */
    static final int TREND_DAYS = 14;
    /** A repository whose last scan is older than this needs a new one. */
    static final int STALE_DAYS = 7;

    /** Ways to narrow the list to the repositories that need attention. */
    enum Attention {
        /** Has an open critical finding. */
        CRITICAL,
        /** Has an open finding past its SLA. */
        BREACHED,
        /** Has an open finding of a vulnerability with a known exploit or a high EPSS. */
        EXPLOITABLE,
        /** Was never scanned, or not in the last 7 days. */
        STALE
    }

    enum Sort { RISK, NAME, OPEN, CRITICAL, BREACHED, LAST_SCAN }

    record Scanners(String sast, String sca, String iac, String secrets, String gitlab, String dast) {
    }

    /**
     * @param trend open findings at the end of each of the last 14 days, oldest first; null for a day without a
     *              snapshot
     */
    record RepositoryRow(long id, String name, String url, long teamId, String teamName, String criticality,
                         String language, long open, long critical, long high, long medium, long low, long breached,
                         long exploitable, double riskScore, Scanners scanners, LocalDateTime lastScan,
                         Long daysSinceLastScan, List<Long> trend) {
    }

    /** {@code attention} counts the repositories of each kind among all that match the other filters. */
    record RepositoryPage(long total, int page, int size, Map<String, Long> attention, List<RepositoryRow> items) {
    }

    private static final String REAL_SCAN = "si.commit_id <> '' AND si.sast_high >= 0";

    private final NamedParameterJdbcTemplate jdbcTemplate;

    RepositoryPage list(StatsQuery query, String search, List<Attention> attention, Sort sort, boolean ascending,
                        int page, int size) {
        if (query.isEmpty() || query.cloud()) {
            return new RepositoryPage(0, page, size, emptyAttention(), List.of());
        }
        MapSqlParameterSource params = query.params()
                .addValue("staleBefore", query.now().minusDays(STALE_DAYS))
                .addValue("search", search == null || search.isBlank() ? null : "%" + search.trim().toLowerCase() + "%")
                .addValue("limit", size)
                .addValue("offset", (long) page * size);

        String base = """
            WITH agg AS (
                SELECT f.coderepo_id AS repo_id, count(*) AS open,
                       count(*) FILTER (WHERE f.severity = 'CRITICAL') AS critical,
                       count(*) FILTER (WHERE f.severity = 'HIGH') AS high,
                       count(*) FILTER (WHERE f.severity = 'MEDIUM') AS medium,
                       count(*) FILTER (WHERE f.severity IN ('LOW', 'INFO')) AS low,
                       count(*) FILTER (WHERE %s) AS breached,
                       count(*) FILTER (WHERE %s) AS exploitable,
                       sum(%s) AS risk
                  %s %s AND %s
                 GROUP BY f.coderepo_id),
            scans AS (
                SELECT si.coderepo_id AS repo_id, max(si.inserted_date) AS last_scan
                  FROM scan_info si
                 WHERE %s AND %s
                 GROUP BY si.coderepo_id),
            repo AS (
                SELECT cr.id, cr.name, cr.repourl, t.id AS team_id, t.name AS team_name, cr.criticality,
                       cr.sast_scan, cr.sca_scan, cr.iac_scan, cr.secrets_scan, cr.gitlab_scan, cr.dast_scan,
                       (SELECT l.language FROM coderepo_languages l WHERE l.coderepo_id = cr.id
                         ORDER BY l.percent_of_code DESC NULLS LAST, l.language LIMIT 1) AS language,
                       COALESCE(a.open, 0) AS open, COALESCE(a.critical, 0) AS critical, COALESCE(a.high, 0) AS high,
                       COALESCE(a.medium, 0) AS medium, COALESCE(a.low, 0) AS low, COALESCE(a.breached, 0) AS breached,
                       COALESCE(a.exploitable, 0) AS exploitable, COALESCE(a.risk, 0) AS risk, s.last_scan
                  FROM coderepo cr
                  JOIN team t ON t.id = cr.team_id
                  LEFT JOIN agg a ON a.repo_id = cr.id
                  LEFT JOIN scans s ON s.repo_id = cr.id
                 WHERE %s
                   %s
                   AND (CAST(:search AS VARCHAR) IS NULL OR lower(cr.name) LIKE :search OR lower(cr.repourl) LIKE :search
                        OR lower(t.name) LIKE :search))
            """.formatted(StatsSql.BREACHED, StatsSql.EXPLOITABLE, StatsSql.RISK,
                query.findingFrom(), query.findingWhere(), StatsSql.OPEN,
                query.repoRestriction("si.coderepo_id"), REAL_SCAN,
                query.repoRestriction("cr.id"),
                query.filter().criticalities().isEmpty() ? "" : "AND cr.criticality IN (:criticalities)");

        Map<String, Long> counts = jdbcTemplate.queryForObject(base + """
            SELECT count(*) FILTER (WHERE critical > 0) AS critical, count(*) FILTER (WHERE breached > 0) AS breached,
                   count(*) FILTER (WHERE exploitable > 0) AS exploitable,
                   count(*) FILTER (WHERE last_scan IS NULL OR last_scan < :staleBefore) AS stale
              FROM repo
            """, params, (rs, row) -> {
            Map<String, Long> byKind = new LinkedHashMap<>();
            for (Attention kind : Attention.values()) {
                byKind.put(kind.name(), rs.getLong(kind.name().toLowerCase()));
            }
            return byKind;
        });

        List<String> wanted = new ArrayList<>();
        for (Attention kind : attention) {
            wanted.add(switch (kind) {
                case CRITICAL -> "critical > 0";
                case BREACHED -> "breached > 0";
                case EXPLOITABLE -> "exploitable > 0";
                case STALE -> "(last_scan IS NULL OR last_scan < :staleBefore)";
            });
        }
        String where = wanted.isEmpty() ? "" : " WHERE " + String.join(" AND ", wanted);
        Long total = jdbcTemplate.queryForObject(base + "SELECT count(*) FROM repo" + where, params, Long.class);

        String direction = ascending ? "ASC" : "DESC";
        String order = switch (sort) {
            case RISK -> "risk " + direction + ", critical DESC";
            case NAME -> "lower(name) " + direction;
            case OPEN -> "open " + direction;
            case CRITICAL -> "critical " + direction + ", high DESC";
            case BREACHED -> "breached " + direction;
            // Never scanned counts as the oldest.
            case LAST_SCAN -> "last_scan " + direction + (ascending ? " NULLS FIRST" : " NULLS LAST");
        };
        LocalDateTime now = query.now();
        List<RepositoryRow> rows = jdbcTemplate.query(base + "SELECT * FROM repo" + where
                + " ORDER BY " + order + ", lower(name), id LIMIT :limit OFFSET :offset", params, (rs, row) -> {
            LocalDateTime lastScan = StatsSql.dateTime(rs, "last_scan");
            return new RepositoryRow(rs.getLong("id"), rs.getString("name"), rs.getString("repourl"),
                    rs.getLong("team_id"), rs.getString("team_name"), rs.getString("criticality"), rs.getString("language"),
                    rs.getLong("open"), rs.getLong("critical"), rs.getLong("high"), rs.getLong("medium"), rs.getLong("low"),
                    rs.getLong("breached"), rs.getLong("exploitable"), Math.round(rs.getDouble("risk") * 10) / 10.0,
                    new Scanners(rs.getString("sast_scan"), rs.getString("sca_scan"), rs.getString("iac_scan"),
                            rs.getString("secrets_scan"), rs.getString("gitlab_scan"), rs.getString("dast_scan")),
                    lastScan, lastScan != null ? ChronoUnit.DAYS.between(lastScan, now) : null, null);
        });
        return new RepositoryPage(total != null ? total : 0, page, size, counts, withTrends(rows, now.toLocalDate()));
    }

    /** Adds to each row its backlog of the last 14 days, from the daily snapshot. */
    private List<RepositoryRow> withTrends(List<RepositoryRow> rows, LocalDate today) {
        if (rows.isEmpty()) {
            return rows;
        }
        LocalDate first = today.minusDays(TREND_DAYS - 1);
        Map<Long, Long[]> trends = new HashMap<>();
        rows.forEach(row -> trends.put(row.id(), new Long[TREND_DAYS]));
        jdbcTemplate.query("""
            SELECT coderepo_id, snapshot_date, sum(open_count) AS open
              FROM finding_daily_snapshot
             WHERE coderepo_id IN (:ids) AND snapshot_date BETWEEN :first AND :today
             GROUP BY 1, 2
            """, new MapSqlParameterSource()
                .addValue("ids", trends.keySet())
                .addValue("first", first)
                .addValue("today", today), rs -> {
            int day = (int) ChronoUnit.DAYS.between(first, rs.getObject("snapshot_date", LocalDate.class));
            trends.get(rs.getLong("coderepo_id"))[day] = rs.getLong("open");
        });
        return rows.stream().map(row -> new RepositoryRow(row.id(), row.name(), row.url(), row.teamId(), row.teamName(),
                row.criticality(), row.language(), row.open(), row.critical(), row.high(), row.medium(), row.low(),
                row.breached(), row.exploitable(), row.riskScore(), row.scanners(), row.lastScan(), row.daysSinceLastScan(),
                Arrays.asList(trends.get(row.id())))).toList();
    }

    private static Map<String, Long> emptyAttention() {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (Attention kind : Attention.values()) {
            counts.put(kind.name(), 0L);
        }
        return counts;
    }
}
