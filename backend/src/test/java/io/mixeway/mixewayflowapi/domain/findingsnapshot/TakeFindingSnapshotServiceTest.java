package io.mixeway.mixewayflowapi.domain.findingsnapshot;

import io.mixeway.mixewayflowapi.config.TestConfig;
import io.mixeway.mixewayflowapi.db.entity.CodeRepo;
import io.mixeway.mixewayflowapi.db.entity.CodeRepoBranch;
import io.mixeway.mixewayflowapi.db.entity.Finding;
import io.mixeway.mixewayflowapi.db.entity.Vulnerability;
import io.mixeway.mixewayflowapi.db.repository.CodeRepoBranchRepository;
import io.mixeway.mixewayflowapi.db.repository.CodeRepoRepository;
import io.mixeway.mixewayflowapi.db.repository.FindingRepository;
import io.mixeway.mixewayflowapi.db.repository.VulnerabilityRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Other tests add findings too, so every expectation is worked out from the findings in the database.
 */
@SpringBootTest
@ActiveProfiles("ut")
@Import(TestConfig.class)
@Transactional
class TakeFindingSnapshotServiceTest {

    private static final long TEAM_B = 2L;
    private static final long TEAM_B_REPO = 3L;
    private static final long TEAM_C_REPO = 4L;

    private static final String LIVE_OPEN_FINDINGS = """
        SELECT f.coderepo_id || '|' || f.source || '|' || f.severity AS group_key, count(*) AS cnt
          FROM finding f JOIN coderepo cr ON cr.id = f.coderepo_id AND f.coderepo_branch_id = cr.default_branch_id
         WHERE f.status IN ('NEW', 'EXISTING')
         GROUP BY 1
        """;

    private static final String OPEN_ON_DEFAULT_BRANCH = """
        JOIN coderepo cr ON cr.id = f.coderepo_id AND f.coderepo_branch_id = cr.default_branch_id
        WHERE f.status IN ('NEW', 'EXISTING')
        """;

    private static final String SNAPSHOT_OF_TODAY = """
        SELECT coderepo_id || '|' || source || '|' || severity AS group_key, open_count AS cnt
          FROM finding_daily_snapshot
         WHERE snapshot_date = ? AND coderepo_id IS NOT NULL
        """;

    @Autowired
    private TakeFindingSnapshotService takeFindingSnapshotService;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private CodeRepoRepository codeRepoRepository;
    @Autowired
    private CodeRepoBranchRepository codeRepoBranchRepository;
    @Autowired
    private FindingRepository findingRepository;
    @Autowired
    private VulnerabilityRepository vulnerabilityRepository;

    @Test
    void snapshotHoldsTheOpenFindingsOfEveryDefaultBranch() {
        takeFindingSnapshotService.takeSnapshot();

        Map<String, Long> live = counts(LIVE_OPEN_FINDINGS);
        assertFalse(live.isEmpty());
        assertEquals(live, counts(SNAPSHOT_OF_TODAY));
    }

    @Test
    void takingTheSnapshotAgainReplacesTheDay() {
        takeFindingSnapshotService.takeSnapshot();
        Map<String, Long> first = counts(SNAPSHOT_OF_TODAY);

        takeFindingSnapshotService.takeSnapshot();

        assertEquals(first, counts(SNAPSHOT_OF_TODAY));
    }

    @Test
    void findingsOfOtherBranchesAreLeftOut() {
        takeFindingSnapshotService.takeSnapshot();
        Map<String, Long> before = counts(SNAPSHOT_OF_TODAY);

        CodeRepo repo = codeRepoRepository.findById(TEAM_B_REPO).orElseThrow();
        CodeRepoBranch feature = codeRepoBranchRepository.save(new CodeRepoBranch("feature-snapshot", repo));
        Vulnerability vulnerability = vulnerabilityRepository.findAll().iterator().next();
        findingRepository.saveAndFlush(new Finding(vulnerability, null, feature, repo, null,
                "found on a feature branch", "src/Feature.java:1", Finding.Severity.HIGH, Finding.Source.SAST));
        takeFindingSnapshotService.takeSnapshot();

        assertEquals(before, counts(SNAPSHOT_OF_TODAY));
    }

    @Test
    void everyOpenFindingFallsIntoOneAgeBracket() {
        takeFindingSnapshotService.takeSnapshot();

        assertEquals(0, jdbcTemplate.queryForObject("""
            SELECT count(*) FROM finding_daily_snapshot
             WHERE snapshot_date = ?
               AND age_0_7 + age_8_30 + age_31_90 + age_91_180 + age_over_180 <> open_count
            """, Long.class, today()));
    }

    @Test
    void ageIsCountedFromTheDayTheFindingWasFirstFound() {
        LocalDateTime firstFound = jdbcTemplate.queryForObject(
                "SELECT min(f.inserted_date) FROM finding f " + OPEN_ON_DEFAULT_BRANCH, LocalDateTime.class);

        takeFindingSnapshotService.takeSnapshot(LocalDate.now(), firstFound.plusDays(3));
        assertTrue(jdbcTemplate.queryForObject(
                "SELECT sum(age_0_7) FROM finding_daily_snapshot WHERE snapshot_date = ?", Long.class, today()) > 0);

        takeFindingSnapshotService.takeSnapshot(LocalDate.now(), LocalDateTime.now().plusYears(10));
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM finding_daily_snapshot WHERE snapshot_date = ? AND age_over_180 <> open_count",
                Long.class, today()));
    }

    @Test
    void breachedFindingsFollowTheTeamsOwnSla() {
        addOpenFinding(TEAM_B_REPO, Finding.Severity.HIGH);
        addOpenFinding(TEAM_C_REPO, Finding.Severity.HIGH);
        // Ten years on, every open finding is past the global SLA.
        LocalDateTime asOf = LocalDateTime.now().plusYears(10);
        takeFindingSnapshotService.takeSnapshot(LocalDate.now(), asOf);
        assertTrue(breached(TEAM_B_REPO, "HIGH") > 0);
        assertEquals(open(TEAM_B_REPO, "HIGH"), breached(TEAM_B_REPO, "HIGH"), "Past the global SLA of 30 days");

        jdbcTemplate.update("INSERT INTO sla_policy (team_id, severity, days, at_risk_days) VALUES (?, 'HIGH', 100000, 10)", TEAM_B);
        takeFindingSnapshotService.takeSnapshot(LocalDate.now(), asOf);

        assertEquals(0, breached(TEAM_B_REPO, "HIGH"), "Within the team's own SLA");
        assertTrue(breached(TEAM_C_REPO, "HIGH") > 0);
        assertEquals(open(TEAM_C_REPO, "HIGH"), breached(TEAM_C_REPO, "HIGH"), "Another team keeps the global SLA");
    }

    @Test
    void severityWithoutSlaIsNeverBreached() {
        addOpenFinding(TEAM_B_REPO, Finding.Severity.INFO);

        takeFindingSnapshotService.takeSnapshot(LocalDate.now(), LocalDateTime.now().plusYears(10));

        assertTrue(open(TEAM_B_REPO, "INFO") > 0);
        assertEquals(0, breached(TEAM_B_REPO, "INFO"), "No SLA is set for INFO");
    }

    @Test
    void knownExploitsAndHighEpssCountAsExploitable() {
        jdbcTemplate.update("UPDATE vulnerability SET exploit_exists = FALSE, epss_percentile = NULL");
        Long withExploit = openVulnerability(-1L);
        Long withHighEpss = openVulnerability(withExploit);
        Long withLowEpss = openVulnerability(withExploit, withHighEpss);
        jdbcTemplate.update("UPDATE vulnerability SET exploit_exists = TRUE WHERE id = ?", withExploit);
        // One scanner reports the percentile in percent, the other as a fraction.
        jdbcTemplate.update("UPDATE vulnerability SET epss_percentile = 95 WHERE id = ?", withHighEpss);
        jdbcTemplate.update("UPDATE vulnerability SET epss_percentile = 0.5 WHERE id = ?", withLowEpss);

        takeFindingSnapshotService.takeSnapshot();

        long expected = jdbcTemplate.queryForObject("SELECT count(*) FROM finding f " + OPEN_ON_DEFAULT_BRANCH
                + " AND f.vulnerability_id IN (?, ?)", Long.class, withExploit, withHighEpss);
        assertTrue(expected > 0);
        assertEquals(expected, jdbcTemplate.queryForObject(
                "SELECT sum(exploitable_open) FROM finding_daily_snapshot WHERE snapshot_date = ?", Long.class, today()));
    }

    private Long openVulnerability(Long... other) {
        String excluded = String.join(",", Arrays.stream(other).map(String::valueOf).toList());
        return jdbcTemplate.queryForObject("SELECT min(f.vulnerability_id) FROM finding f " + OPEN_ON_DEFAULT_BRANCH
                + " AND f.vulnerability_id NOT IN (" + excluded + ")", Long.class);
    }

    private void addOpenFinding(long repoId, Finding.Severity severity) {
        CodeRepo repo = codeRepoRepository.findById(repoId).orElseThrow();
        Vulnerability vulnerability = vulnerabilityRepository.findAll().iterator().next();
        findingRepository.saveAndFlush(new Finding(vulnerability, null, repo.getDefaultBranch(), repo, null,
                "added by the test", "src/Added" + severity + ".java:1", severity, Finding.Source.SAST));
    }

    private long open(long repoId, String severity) {
        return snapshotSum("open_count", repoId, severity);
    }

    private long breached(long repoId, String severity) {
        return snapshotSum("breached_open", repoId, severity);
    }

    private long snapshotSum(String column, long repoId, String severity) {
        Long sum = jdbcTemplate.queryForObject("SELECT sum(" + column + ") FROM finding_daily_snapshot "
                + "WHERE snapshot_date = ? AND coderepo_id = ? AND severity = ?", Long.class, today(), repoId, severity);
        return sum == null ? 0 : sum;
    }

    private Map<String, Long> counts(String sql) {
        Map<String, Long> counts = new HashMap<>();
        Object[] args = sql.contains("?") ? new Object[]{today()} : new Object[0];
        jdbcTemplate.query(sql, rs -> {
            counts.put(rs.getString("group_key"), rs.getLong("cnt"));
        }, args);
        return counts;
    }

    private static LocalDate today() {
        return LocalDate.now();
    }
}
