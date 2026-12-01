package io.mixeway.mixewayflowapi.api.stats.v2;

import io.mixeway.mixewayflowapi.api.stats.v2.StatsV2Dtos.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Whether the scanners run on the repositories in scope, and what the AI verification made of the findings. */
@Service
@RequiredArgsConstructor
class StatsCoverageService {

    /** Scanners whose every run {@code scan_info} records, with the column of their status. */
    private static final Map<String, String> SCANNERS = new LinkedHashMap<>();

    static {
        SCANNERS.put("SAST", "sast_scan_status");
        SCANNERS.put("SCA", "sca_scan_status");
        SCANNERS.put("IAC", "iac_scan_status");
        SCANNERS.put("SECRETS", "secrets_scan_status");
        SCANNERS.put("GITLAB_SCANNER", "gitlab_scan_status");
    }

    /**
     * A scan that ran. Throttled scan requests and SBOMs uploaded without a commit leave rows behind too; their
     * counters are -1 and their commit is empty.
     */
    private static final String REAL_SCAN = "si.commit_id <> '' AND si.sast_high >= 0";

    private final NamedParameterJdbcTemplate jdbcTemplate;

    Coverage coverage(StatsQuery query, int limit) {
        int repositories = query.repos().size();
        // Cloud subscriptions are scanned as a whole by the cloud scanner, not per scanner and commit.
        if (query.isEmpty() || query.cloud()) {
            return new Coverage(0, List.of(), 0, 0, 0, List.of(), List.of());
        }
        String branch = query.defaultBranchOnly() ? " AND si.coderepo_branch_id = cr.default_branch_id" : "";
        MapSqlParameterSource params = query.params();

        StringBuilder sql = new StringBuilder("SELECT ");
        SCANNERS.forEach((scanner, column) -> sql.append("count(DISTINCT si.coderepo_id) FILTER (WHERE si.").append(column)
                .append(" NOT IN ('NOT_PERFORMED', 'RUNNING')) AS ").append(scanner.toLowerCase()).append(", "));
        sql.append("count(*) AS scans FROM scan_info si JOIN coderepo cr ON cr.id = si.coderepo_id WHERE ")
                .append(query.repoRestriction("si.coderepo_id")).append(" AND ").append(REAL_SCAN).append(branch)
                .append(" AND si.inserted_date >= :periodStart AND si.inserted_date < :periodEnd");
        List<ScannerCoverage> scanners = jdbcTemplate.queryForObject(sql.toString(), params, (rs, row) -> {
            List<ScannerCoverage> rows = new ArrayList<>();
            for (String scanner : SCANNERS.keySet()) {
                long scanned = rs.getLong(scanner.toLowerCase());
                rows.add(new ScannerCoverage(scanner, scanned, StatsSql.percent(scanned, repositories)));
            }
            return rows;
        });

        // DAST runs are not recorded per scan; the repository keeps the status of the last one.
        Long dast = jdbcTemplate.queryForObject("SELECT count(*) FROM coderepo cr WHERE " + query.repoRestriction("cr.id")
                + " AND cr.dast_scan NOT IN ('NOT_PERFORMED', 'RUNNING')", params, Long.class);
        scanners.add(new ScannerCoverage("DAST", dast != null ? dast : 0, StatsSql.percent(dast != null ? dast : 0, repositories)));

        String lastScanSql = "SELECT cr.id, cr.name, t.name AS team, max(si.inserted_date) AS last_scan "
                + "FROM coderepo cr JOIN team t ON t.id = cr.team_id "
                + "LEFT JOIN scan_info si ON si.coderepo_id = cr.id AND " + REAL_SCAN + branch
                + " WHERE " + query.repoRestriction("cr.id") + " GROUP BY cr.id, cr.name, t.name ORDER BY last_scan NULLS FIRST, cr.name";
        LocalDateTime now = query.now();
        List<RepositoryScan> lastScans = jdbcTemplate.query(lastScanSql, params, (rs, row) -> {
            LocalDateTime last = StatsSql.dateTime(rs, "last_scan");
            return new RepositoryScan(rs.getLong("id"), rs.getString("name"), rs.getString("team"), last,
                    last != null ? ChronoUnit.DAYS.between(last, now) : null);
        });
        long never = lastScans.stream().filter(scan -> scan.lastScan() == null).count();
        long over7 = lastScans.stream().filter(scan -> scan.lastScan() == null || scan.daysSinceLastScan() > 7).count();
        long over30 = lastScans.stream().filter(scan -> scan.lastScan() == null || scan.daysSinceLastScan() > 30).count();

        return new Coverage(repositories, scanners, over7, over30, never, volume(query, branch),
                lastScans.stream().limit(limit).toList());
    }

    private List<ScanVolumePoint> volume(StatsQuery query, String branch) {
        StatsFilter filter = query.filter();
        String sql = "SELECT CAST(date_trunc(:unit, si.inserted_date) AS DATE) AS bucket, count(*) AS scans, "
                + "count(DISTINCT si.coderepo_id) AS repositories FROM scan_info si JOIN coderepo cr ON cr.id = si.coderepo_id "
                + "WHERE " + query.repoRestriction("si.coderepo_id") + " AND " + REAL_SCAN + branch
                + " AND si.inserted_date >= :periodStart AND si.inserted_date < :periodEnd GROUP BY 1 ORDER BY 1";
        Map<LocalDate, ScanVolumePoint> byBucket = new TreeMap<>();
        for (LocalDate bucket = StatsTrendService.bucketOf(filter.from(), filter.granularity()); !bucket.isAfter(filter.to());
             bucket = StatsTrendService.next(bucket, filter.granularity())) {
            byBucket.put(bucket, new ScanVolumePoint(bucket, 0, 0));
        }
        jdbcTemplate.query(sql, query.params().addValue("unit", filter.granularity().name().toLowerCase()), rs -> {
            LocalDate bucket = rs.getObject("bucket", LocalDate.class);
            byBucket.put(bucket, new ScanVolumePoint(bucket, rs.getLong("scans"), rs.getLong("repositories")));
        });
        return new ArrayList<>(byBucket.values());
    }

    AiTriage aiTriage(StatsQuery query) {
        if (query.isEmpty()) {
            return new AiTriage(0, 0, null, 0, 0, 0, 0, List.of(), List.of());
        }
        String verified = "f.ai_verification_grade IS NOT NULL AND f.ai_verification_grade <> 'NOT_VERIFIED'";
        String confidence = "(CASE WHEN f.ai_verification_confidence > 1 THEN f.ai_verification_confidence / 100 "
                + "ELSE f.ai_verification_confidence END)";
        String sql = "SELECT COALESCE(f.source, '" + StatsV2Dtos.ALL_SEVERITIES + "') AS source, count(*) AS introduced, "
                + "count(*) FILTER (WHERE " + verified + ") AS verified, "
                + "count(*) FILTER (WHERE f.ai_verification_grade = 'TRUE_POSITIVE') AS tp, "
                + "count(*) FILTER (WHERE f.ai_verification_grade = 'FALSE_POSITIVE') AS fp, "
                + "count(*) FILTER (WHERE f.ai_verification_grade = 'UNCERTAIN') AS uncertain, "
                + "count(*) FILTER (WHERE f.ai_verification_grade = 'FALSE_POSITIVE' AND f.status = 'SUPRESSED' "
                + "AND f.suppressed_reason = 'FALSE_POSITIVE') AS auto_suppressed, "
                + "count(*) FILTER (WHERE " + verified + " AND " + confidence + " < 0.5) AS low, "
                + "count(*) FILTER (WHERE " + verified + " AND " + confidence + " >= 0.5 AND " + confidence + " < 0.8) AS medium, "
                + "count(*) FILTER (WHERE " + verified + " AND " + confidence + " >= 0.8) AS high "
                + query.findingFrom() + query.findingWhere() + " AND " + StatsSql.INTRODUCED
                + " GROUP BY GROUPING SETS ((f.source), ()) ORDER BY 2 DESC";
        List<AiSourceRow> bySource = new ArrayList<>();
        long[] all = new long[9];
        jdbcTemplate.query(sql, query.params(), rs -> {
            String source = rs.getString("source");
            if (StatsV2Dtos.ALL_SEVERITIES.equals(source)) {
                String[] columns = {"introduced", "verified", "tp", "fp", "uncertain", "auto_suppressed", "low", "medium", "high"};
                for (int i = 0; i < columns.length; i++) {
                    all[i] = rs.getLong(columns[i]);
                }
            } else {
                bySource.add(new AiSourceRow(source, rs.getLong("introduced"), rs.getLong("verified"),
                        rs.getLong("tp"), rs.getLong("fp"), rs.getLong("uncertain")));
            }
        });
        List<AiConfidenceBand> bands = List.of(new AiConfidenceBand("LOW", all[6]), new AiConfidenceBand("MEDIUM", all[7]),
                new AiConfidenceBand("HIGH", all[8]));
        return new AiTriage(all[0], all[1], StatsSql.percent(all[1], all[0]), all[2], all[3], all[4], all[5], bands, bySource);
    }

    /**
     * Findings first found on a feature branch in the period, and whether they were fixed there before reaching the
     * default branch. A finding reached the default branch when that branch has the same vulnerability at the same
     * location, or with the same fingerprint (the code moved). Cloud findings have no branches.
     */
    ShiftLeft shiftLeft(StatsQuery query) {
        if (query.isEmpty() || query.cloud()) {
            return new ShiftLeft(0, 0, 0, 0, 0, null, List.of());
        }
        String sql = "SELECT COALESCE(f.source, '" + StatsV2Dtos.ALL_SEVERITIES + "') AS source, count(*) AS found, "
                + "count(*) FILTER (WHERE r.reached) AS reached, "
                + "count(*) FILTER (WHERE NOT r.reached AND f.status = 'REMOVED') AS fixed, "
                + "count(*) FILTER (WHERE NOT r.reached AND " + StatsSql.OPEN + ") AS open, "
                + "count(*) FILTER (WHERE NOT r.reached AND f.status = 'SUPRESSED') AS suppressed "
                + query.findingFrom()
                + " CROSS JOIN LATERAL (SELECT EXISTS (SELECT 1 FROM finding d WHERE d.coderepo_id = f.coderepo_id "
                + "AND d.coderepo_branch_id = cr.default_branch_id AND d.vulnerability_id = f.vulnerability_id "
                + "AND (d.location = f.location OR (d.fingerprint IS NOT NULL AND d.fingerprint = f.fingerprint))) AS reached) r "
                + query.findingWhereOnEveryBranch() + " AND f.coderepo_branch_id <> cr.default_branch_id AND " + StatsSql.INTRODUCED
                + " GROUP BY GROUPING SETS ((f.source), ()) ORDER BY 2 DESC";
        List<ShiftLeftRow> bySource = new ArrayList<>();
        long[] all = new long[5];
        jdbcTemplate.query(sql, query.params(), rs -> {
            String source = rs.getString("source");
            long found = rs.getLong("found");
            long fixed = rs.getLong("fixed");
            if (StatsV2Dtos.ALL_SEVERITIES.equals(source)) {
                all[0] = found;
                all[1] = rs.getLong("reached");
                all[2] = fixed;
                all[3] = rs.getLong("open");
                all[4] = rs.getLong("suppressed");
            } else {
                bySource.add(new ShiftLeftRow(source, found, rs.getLong("reached"), fixed, StatsSql.percent(fixed, found)));
            }
        });
        return new ShiftLeft(all[0], all[1], all[2], all[3], all[4], StatsSql.percent(all[2], all[0]), bySource);
    }
}
