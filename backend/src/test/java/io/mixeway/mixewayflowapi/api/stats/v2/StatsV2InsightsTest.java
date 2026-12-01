package io.mixeway.mixewayflowapi.api.stats.v2;

import io.mixeway.mixewayflowapi.api.stats.v2.StatsBreakdownService.Dimension;
import io.mixeway.mixewayflowapi.api.stats.v2.StatsBreakdownService.FindingsMetric;
import io.mixeway.mixewayflowapi.api.stats.v2.StatsBreakdownService.Sort;
import io.mixeway.mixewayflowapi.api.stats.v2.StatsV2Dtos.*;
import io.mixeway.mixewayflowapi.config.TestConfig;
import io.mixeway.mixewayflowapi.db.entity.CloudSubscription;
import io.mixeway.mixewayflowapi.db.entity.Finding;
import io.mixeway.mixewayflowapi.db.entity.Team;
import io.mixeway.mixewayflowapi.db.entity.Vulnerability;
import io.mixeway.mixewayflowapi.db.repository.CloudSubscriptionRepository;
import io.mixeway.mixewayflowapi.db.repository.FindingRepository;
import io.mixeway.mixewayflowapi.db.repository.TeamRepository;
import io.mixeway.mixewayflowapi.db.repository.VulnerabilityRepository;
import io.mixeway.mixewayflowapi.domain.vulnerability.GetOrCreateVulnerabilityService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.security.Principal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * CWE and OWASP rankings, scan coverage, AI triage, cloud findings and CSV export, each limited to what the caller
 * may see. The fixture users: {@code admin} (ADMIN), {@code user} (USER) in teams 1 and 3, {@code manager}
 * (TEAM_MANAGER) in teams 2 and 3. Repository 3 belongs to team 2, repository 2 to team 1.
 */
@SpringBootTest
@ActiveProfiles("ut")
@Import(TestConfig.class)
@Transactional
class StatsV2InsightsTest {

    private static final long TEAM_A = 1L;
    private static final long TEAM_B = 2L;
    private static final long TEAM_B_REPO = 3L;
    private static final long TEAM_A_REPO = 2L;
    private static final LocalDate SINCE_FIXTURE = LocalDate.now().minusYears(2).minusMonths(11);

    private final Principal admin = () -> "admin";
    private final Principal user = () -> "user";
    private final Principal manager = () -> "manager";

    @Autowired
    private StatsV2Controller controller;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private FindingRepository findingRepository;
    @Autowired
    private VulnerabilityRepository vulnerabilityRepository;
    @Autowired
    private GetOrCreateVulnerabilityService getOrCreateVulnerabilityService;
    @Autowired
    private CloudSubscriptionRepository cloudSubscriptionRepository;
    @Autowired
    private TeamRepository teamRepository;

    @Test
    void aComponentWithoutAGroupIsStillNamed() {
        jdbcTemplate.update("INSERT INTO component (groupid, name, version, inserted_date) VALUES (NULL, 'lodash', '4.17.20', now())");
        long component = jdbcTemplate.queryForObject("SELECT max(id) FROM component", Long.class);
        jdbcTemplate.update("INSERT INTO component (groupid, name, version, inserted_date) VALUES ('npm', 'left-pad', '1.0.0', now())");
        long grouped = jdbcTemplate.queryForObject("SELECT max(id) FROM component", Long.class);
        jdbcTemplate.update("UPDATE finding SET component_id = ?, source = 'SCA', status = 'NEW' WHERE id = (SELECT min(id) FROM finding WHERE coderepo_id = ?)",
                component, TEAM_B_REPO);
        jdbcTemplate.update("UPDATE finding SET component_id = ?, source = 'SCA', status = 'NEW' WHERE id = (SELECT max(id) FROM finding WHERE coderepo_id = ?)",
                grouped, TEAM_B_REPO);

        List<BreakdownRow> components = controller.breakdown(manager, period(), Dimension.COMPONENT, Sort.OPEN, 50);

        assertEquals("lodash@4.17.20", components.stream().filter(row -> row.key().equals(String.valueOf(component)))
                .findFirst().orElseThrow().label());
        assertEquals("npm:left-pad@1.0.0", components.stream().filter(row -> row.key().equals(String.valueOf(grouped)))
                .findFirst().orElseThrow().label());
    }

    @Test
    void cweRankingCountsTheFindingsOfEachWeakness() {
        long vulnerabilityId = openVulnerabilityOf(TEAM_B_REPO);
        getOrCreateVulnerabilityService.recordCwes(vulnerabilityRepository.findById(vulnerabilityId).orElseThrow(), List.of("CWE-79", "cwe-89: SQL Injection"));

        List<BreakdownRow> cwes = controller.breakdown(manager, period(), Dimension.CWE, Sort.OPEN, 50);
        BreakdownRow xss = cwes.stream().filter(row -> row.key().equals("79")).findFirst().orElseThrow();
        assertEquals("CWE-79", xss.label());
        assertEquals("A03", xss.owaspCategory());
        assertTrue(cwes.stream().anyMatch(row -> row.key().equals("89")));

        long expected = openOnDefaultBranch(TEAM_B_REPO, vulnerabilityId);
        assertEquals(expected, xss.open());
        assertEquals(expected, controller.findings(manager, period(), FindingsMetric.OPEN, null, null, 79, null, 0, 50).total());
    }

    @Test
    void owaspRankingCountsEveryFindingOncePerCategoryAndScaAsVulnerableComponents() {
        long vulnerabilityId = openVulnerabilityOf(TEAM_B_REPO);
        // Both weaknesses map to A03 (injection): the finding still counts once there.
        getOrCreateVulnerabilityService.recordCwes(vulnerabilityRepository.findById(vulnerabilityId).orElseThrow(), List.of("79", "89"));

        List<BreakdownRow> owasp = controller.breakdown(manager, period(), Dimension.OWASP, Sort.OPEN, 50);
        long open = controller.overview(manager, period()).open().total();
        assertEquals(open, owasp.stream().mapToLong(BreakdownRow::open).sum(), "Every open finding is in exactly one row here");
        BreakdownRow injection = owasp.stream().filter(row -> row.key().equals("A03")).findFirst().orElseThrow();
        assertEquals(injection.open(), controller.findings(manager, period(), FindingsMetric.OPEN, null, null, null, "A03", 0, 50).total());
        BreakdownRow none = owasp.stream().filter(row -> row.key().equals(StatsBreakdownService.NOT_MAPPED)).findFirst().orElseThrow();
        assertEquals(none.open(), controller.findings(manager, period(), FindingsMetric.OPEN, null, null, null, "NONE", 0, 50).total());

        assertThrows(ResponseStatusException.class,
                () -> controller.findings(manager, period(), FindingsMetric.OPEN, null, null, null, "A11", 0, 50));
    }

    @Test
    void coverageCountsTheScansOfRepositoriesInScope() {
        jdbcTemplate.update("""
            INSERT INTO scan_info (coderepo_id, coderepo_branch_id, commit_id, inserted_date, sca_scan_status, sast_scan_status,
                                   iac_scan_status, secrets_scan_status, sca_high, sca_critical, sast_high, sast_critical,
                                   iac_high, iac_critical, secrets_high, secrets_critical)
            SELECT id, default_branch_id, 'abc123', now() - INTERVAL '1 day', 'NOT_PERFORMED', 'SUCCESS', 'WARNING', 'SUCCESS',
                   0, 0, 0, 0, 0, 0, 0, 0 FROM coderepo WHERE id = ?
            """, TEAM_B_REPO);

        Coverage all = controller.coverage(manager, lastMonth(), 50);
        Set<Long> managerRepos = reposOfTeams(2, 3);
        assertEquals(managerRepos.size(), all.repositories());
        assertEquals(managerRepos, all.stalest().stream().map(RepositoryScan::repositoryId).collect(Collectors.toSet()));

        Coverage one = controller.coverage(manager, new StatsFilter(LocalDate.now().minusDays(29), LocalDate.now(), null, null,
                List.of(TEAM_B_REPO), null, null, null, null, null, null, null), 50);
        assertEquals(1, one.repositories());
        ScannerCoverage sast = one.scanners().stream().filter(row -> row.scanner().equals("SAST")).findFirst().orElseThrow();
        ScannerCoverage sca = one.scanners().stream().filter(row -> row.scanner().equals("SCA")).findFirst().orElseThrow();
        assertEquals(1, sast.repositoriesScanned());
        assertEquals(100.0, sast.coveragePct());
        assertEquals(0, sca.repositoriesScanned(), "A scanner that did not run does not cover the repository");
        long scans = jdbcTemplate.queryForObject("SELECT count(*) FROM scan_info si JOIN coderepo cr ON cr.id = si.coderepo_id "
                + "AND si.coderepo_branch_id = cr.default_branch_id WHERE si.coderepo_id = ? AND si.commit_id <> '' AND si.sast_high >= 0 "
                + "AND si.inserted_date >= CAST(? AS DATE)", Long.class, TEAM_B_REPO, LocalDate.now().minusDays(29));
        assertTrue(scans >= 1);
        assertEquals(scans, one.volume().stream().mapToLong(ScanVolumePoint::scans).sum());
        assertEquals(0, one.notScannedIn7Days());

        assertThrows(ResponseStatusException.class, () -> controller.coverage(user, new StatsFilter(null, null, null, null,
                List.of(TEAM_B_REPO), null, null, null, null, null, null, null), 50));
    }

    @Test
    void aiTriageCountsTheVerdictsOnNewFindings() {
        List<Long> ids = jdbcTemplate.queryForList(
                "SELECT f.id FROM finding f JOIN coderepo cr ON cr.id = f.coderepo_id AND f.coderepo_branch_id = cr.default_branch_id "
                        + "WHERE cr.team_id IN (2, 3) ORDER BY f.id LIMIT 3", Long.class);
        assertEquals(3, ids.size());
        jdbcTemplate.update("UPDATE finding SET ai_verification_grade = 'TRUE_POSITIVE', ai_verification_confidence = 0.9 WHERE id = ?", ids.get(0));
        jdbcTemplate.update("UPDATE finding SET ai_verification_grade = 'FALSE_POSITIVE', ai_verification_confidence = 0.6, "
                + "status = 'SUPRESSED', suppressed_reason = 'FALSE_POSITIVE' WHERE id = ?", ids.get(1));
        jdbcTemplate.update("UPDATE finding SET ai_verification_grade = 'UNCERTAIN', ai_verification_confidence = 0.3 WHERE id = ?", ids.get(2));

        AiTriage triage = controller.aiTriage(manager, period());

        assertEquals(controller.overview(manager, period()).current().introduced(), triage.introduced());
        assertTrue(triage.verified() >= 3);
        assertTrue(triage.truePositive() >= 1 && triage.falsePositive() >= 1 && triage.uncertain() >= 1);
        assertTrue(triage.autoSuppressed() >= 1);
        assertEquals(triage.verified(), triage.confidence().stream().mapToLong(AiConfidenceBand::verdicts).sum());
        assertEquals(triage.introduced(), triage.bySource().stream().mapToLong(AiSourceRow::introduced).sum());
    }

    @Test
    void cloudFindingsAreCountedOnlyForTeamsInScope() {
        Team teamB = teamRepository.findById(TEAM_B).orElseThrow();
        CloudSubscription subscription = cloudSubscriptionRepository.save(new CloudSubscription("stats-cloud", teamB, "stats-cloud-ext"));
        Vulnerability vulnerability = vulnerabilityRepository.findAll().get(0);
        findingRepository.saveAndFlush(new Finding(vulnerability, null, null, null, subscription,
                "public bucket", "bucket/stats", Finding.Severity.HIGH, Finding.Source.CLOUD_SCANNER));

        assertEquals(1, controller.overview(manager, cloud(List.of())).open().total());
        assertEquals(1, controller.overview(manager, cloud(List.of())).repositories());
        assertEquals(0, controller.overview(user, cloud(List.of())).open().total(), "The user is not in team B");
        assertTrue(controller.filters(manager).cloudSubscriptions().stream().anyMatch(option -> option.id() == subscription.getId()));
        assertTrue(controller.filters(user).cloudSubscriptions().stream().noneMatch(option -> option.id() == subscription.getId()));

        FindingsPage page = controller.findings(manager, cloud(List.of(subscription.getId())), FindingsMetric.OPEN, null, null, null, null, 0, 50);
        assertEquals(1, page.total());
        assertEquals("stats-cloud", page.items().get(0).repositoryName());
        assertEquals(1, controller.breakdown(manager, cloud(List.of()), Dimension.REPOSITORY, Sort.OPEN, 50).size());

        ResponseStatusException outside = assertThrows(ResponseStatusException.class,
                () -> controller.overview(user, cloud(List.of(subscription.getId()))));
        assertEquals(HttpStatus.NOT_FOUND, outside.getStatusCode());
        ResponseStatusException mixed = assertThrows(ResponseStatusException.class,
                () -> controller.overview(manager, new StatsFilter(null, null, null, null, List.of(TEAM_B_REPO), null, null, null, null,
                        StatsFilter.AssetType.CLOUD, null, null)));
        assertEquals(HttpStatus.BAD_REQUEST, mixed.getStatusCode());
    }

    @Test
    void csvExportHoldsTheSameFindingsAsTheDrillDown() {
        StatsFilter filter = period();
        long total = controller.findings(manager, filter, FindingsMetric.OPEN, null, null, null, null, 0, 1).total();

        ResponseEntity<String> csv = controller.findingsCsv(manager, filter, FindingsMetric.OPEN, null, null, null, null);

        assertTrue(csv.getHeaders().getContentDisposition().getFilename().endsWith(".csv"));
        String[] lines = csv.getBody().split("\r\n");
        assertTrue(lines[0].startsWith("id,severity,vulnerability"));
        assertEquals(total, lines.length - 1);
        assertFalse(csv.getBody().contains("," + repositoryName(TEAM_A_REPO) + ","), "No finding of a repository outside the scope");

        ResponseEntity<String> ranking = controller.breakdownCsv(user, filter, Dimension.TEAM, Sort.RISK);
        assertTrue(ranking.getBody().startsWith("key,name,team"));
        assertFalse(ranking.getBody().contains("Team B"), "The user is not in team B");
    }

    private long openVulnerabilityOf(long repoId) {
        return jdbcTemplate.queryForObject("SELECT min(f.vulnerability_id) FROM finding f JOIN coderepo cr ON cr.id = f.coderepo_id "
                + "AND f.coderepo_branch_id = cr.default_branch_id WHERE f.status IN ('NEW', 'EXISTING') AND f.coderepo_id = ?", Long.class, repoId);
    }

    private long openOnDefaultBranch(long repoId, long vulnerabilityId) {
        // Counted over the manager's repositories: the vulnerability may be found in another of them too.
        return jdbcTemplate.queryForObject("SELECT count(*) FROM finding f JOIN coderepo cr ON cr.id = f.coderepo_id "
                + "AND f.coderepo_branch_id = cr.default_branch_id WHERE f.status IN ('NEW', 'EXISTING') "
                + "AND f.vulnerability_id = ? AND cr.team_id IN (2, 3)", Long.class, vulnerabilityId);
    }

    private Set<Long> reposOfTeams(long... teamIds) {
        String ids = java.util.Arrays.stream(teamIds).mapToObj(String::valueOf).collect(Collectors.joining(","));
        return Set.copyOf(jdbcTemplate.queryForList("SELECT id FROM coderepo WHERE team_id IN (" + ids + ")", Long.class));
    }

    private String repositoryName(long repoId) {
        return Optional.ofNullable(jdbcTemplate.queryForObject("SELECT name FROM coderepo WHERE id = ?", String.class, repoId)).orElseThrow();
    }

    private static StatsFilter period() {
        return new StatsFilter(SINCE_FIXTURE, LocalDate.now(), null, null, null, null, null, null, null, null, null, null);
    }

    private static StatsFilter lastMonth() {
        return new StatsFilter(LocalDate.now().minusDays(29), LocalDate.now(), null, null, null, null, null, null, null, null, null, null);
    }

    private static StatsFilter cloud(List<Long> subscriptionIds) {
        return new StatsFilter(SINCE_FIXTURE, LocalDate.now(), null, null, null, null, null, null, null,
                StatsFilter.AssetType.CLOUD, subscriptionIds, null);
    }
}
