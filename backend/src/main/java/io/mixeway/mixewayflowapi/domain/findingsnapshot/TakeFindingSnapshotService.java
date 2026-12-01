package io.mixeway.mixewayflowapi.domain.findingsnapshot;

import io.mixeway.mixewayflowapi.domain.finding.FindingSql;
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

    private static final String DELETE_DAY = "DELETE FROM finding_daily_snapshot WHERE snapshot_date = :day";

    private static final String INSERT_DAY = """
        INSERT INTO finding_daily_snapshot (snapshot_date, coderepo_id, cloud_subscription_id, source, severity,
                                            open_count, exploitable_open, breached_open,
                                            age_0_7, age_8_30, age_31_90, age_91_180, age_over_180)
        SELECT :day, f.coderepo_id, f.cloud_subscription_id, f.source, f.severity,
               COUNT(*),
               COUNT(*) FILTER (WHERE %s),
               COUNT(*) FILTER (WHERE %s < :asOf),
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
          %s
         WHERE %s
           AND ((f.coderepo_id IS NOT NULL AND f.coderepo_branch_id = cr.default_branch_id)
                OR (f.coderepo_id IS NULL AND f.cloud_subscription_id IS NOT NULL))
         GROUP BY f.coderepo_id, f.cloud_subscription_id, f.source, f.severity
        """.formatted(FindingSql.EXPLOITABLE, FindingSql.SLA_DUE,
            FindingSql.slaJoin("COALESCE(cr.team_id, cs.team_id)", "COALESCE(cr.criticality, cs.criticality)"), FindingSql.OPEN);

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
                .addValue("asOf", asOf);
        jdbcTemplate.update(DELETE_DAY, params);
        int rows = jdbcTemplate.update(INSERT_DAY, params);
        log.info("[FindingSnapshot] Saved {} snapshot row(s) for {}", rows, day);
        return rows;
    }
}
