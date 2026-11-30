package io.mixeway.mixewayflowapi.domain.findingsnapshot;

import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * Writes the day's row of {@code finding_daily_snapshot}: the open findings of every repository's default branch
 * and of every cloud subscription, per source and severity, with how old they are, how many are known to be
 * exploitable and how many are past the SLA. Taking the snapshot again on the same day replaces it.
 */
@Service
@RequiredArgsConstructor
@Log4j2
public class TakeFindingSnapshotService {

    /** Findings of a vulnerability with an EPSS percentile at least this high count as exploitable. */
    static final double EXPLOITABLE_EPSS_PERCENTILE = 0.9;

    private static final String DELETE_DAY = "DELETE FROM finding_daily_snapshot WHERE snapshot_date = :day";

    // Scanners report the EPSS percentile either as a fraction or in percent; both are read as a fraction.
    // The SLA of a severity is the team's own when it has one, the global one otherwise.
    private static final String INSERT_DAY = """
        INSERT INTO finding_daily_snapshot (snapshot_date, coderepo_id, cloud_subscription_id, source, severity,
                                            open_count, exploitable_open, breached_open,
                                            age_0_7, age_8_30, age_31_90, age_91_180, age_over_180)
        SELECT :day, f.coderepo_id, f.cloud_subscription_id, f.source, f.severity,
               COUNT(*),
               COUNT(*) FILTER (WHERE COALESCE(v.exploit_exists, FALSE)
                                   OR CASE WHEN v.epss_percentile > 1 THEN v.epss_percentile / 100
                                           ELSE v.epss_percentile END >= :exploitablePercentile),
               COUNT(*) FILTER (WHERE f.inserted_date + sla.days * INTERVAL '1 day' < :asOf),
               COUNT(*) FILTER (WHERE age.days <= 7),
               COUNT(*) FILTER (WHERE age.days BETWEEN 8 AND 30),
               COUNT(*) FILTER (WHERE age.days BETWEEN 31 AND 90),
               COUNT(*) FILTER (WHERE age.days BETWEEN 91 AND 180),
               COUNT(*) FILTER (WHERE age.days > 180)
          FROM finding f
          JOIN vulnerability v ON v.id = f.vulnerability_id
          LEFT JOIN coderepo cr ON cr.id = f.coderepo_id
          LEFT JOIN cloud_subscription cs ON cs.id = f.cloud_subscription_id
          CROSS JOIN LATERAL (SELECT CAST(:asOf AS DATE) - CAST(f.inserted_date AS DATE) AS days) age
          LEFT JOIN LATERAL (SELECT p.days
                               FROM sla_policy p
                              WHERE p.severity = f.severity
                                AND (p.team_id IS NULL OR p.team_id = COALESCE(cr.team_id, cs.team_id))
                              ORDER BY p.team_id NULLS LAST
                              LIMIT 1) sla ON TRUE
         WHERE f.status IN ('NEW', 'EXISTING')
           AND ((f.coderepo_id IS NOT NULL AND f.coderepo_branch_id = cr.default_branch_id)
                OR (f.coderepo_id IS NULL AND f.cloud_subscription_id IS NOT NULL))
         GROUP BY f.coderepo_id, f.cloud_subscription_id, f.source, f.severity
        """;

    private final NamedParameterJdbcTemplate jdbcTemplate;

    /** Takes the snapshot of today as things stand now. */
    @Transactional
    public int takeSnapshot() {
        return takeSnapshot(LocalDate.now(), LocalDateTime.now());
    }

    @Transactional
    public int takeSnapshot(LocalDate day, LocalDateTime asOf) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("day", day)
                .addValue("asOf", asOf)
                .addValue("exploitablePercentile", EXPLOITABLE_EPSS_PERCENTILE);
        jdbcTemplate.update(DELETE_DAY, params);
        int rows = jdbcTemplate.update(INSERT_DAY, params);
        log.info("[FindingSnapshot] Saved {} snapshot row(s) for {}", rows, day);
        return rows;
    }
}
