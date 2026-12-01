package io.mixeway.mixewayflowapi.api.stats.v2;

import io.mixeway.mixewayflowapi.api.criticality.AssetCriticalityService;
import io.mixeway.mixewayflowapi.api.slapolicy.SlaPolicyService;
import io.mixeway.mixewayflowapi.api.stats.v2.StatsBreakdownService.Dimension;
import io.mixeway.mixewayflowapi.api.stats.v2.StatsBreakdownService.FindingsMetric;
import io.mixeway.mixewayflowapi.api.stats.v2.StatsBreakdownService.Sort;
import io.mixeway.mixewayflowapi.api.stats.v2.StatsV2Dtos.BreakdownRow;
import io.mixeway.mixewayflowapi.api.stats.v2.StatsV2Dtos.ShiftLeft;
import io.mixeway.mixewayflowapi.config.TestConfig;
import io.mixeway.mixewayflowapi.db.entity.*;
import io.mixeway.mixewayflowapi.db.repository.CodeRepoBranchRepository;
import io.mixeway.mixewayflowapi.db.repository.CodeRepoRepository;
import io.mixeway.mixewayflowapi.db.repository.FindingRepository;
import io.mixeway.mixewayflowapi.db.repository.VulnerabilityRepository;
import io.mixeway.mixewayflowapi.exceptions.UnauthorizedException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.security.Principal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The criticality of a repository weighs its risk and may give it its own SLA, and findings fixed on a feature
 * branch before they reached the default branch count as caught early. The fixture users: {@code admin} (ADMIN),
 * {@code user} (USER) in teams 1 and 3, {@code manager} (TEAM_MANAGER) in teams 2 and 3. Repository 3 belongs to
 * team 2, repository 2 to team 1.
 */
@SpringBootTest
@ActiveProfiles("ut")
@Import(TestConfig.class)
@Transactional
class StatsV2CriticalityTest {

    private static final long TEAM_B = 2L;
    private static final long TEAM_A_REPO = 2L;
    private static final long TEAM_B_REPO = 3L;
    private static final LocalDate SINCE_FIXTURE = LocalDate.now().minusYears(2).minusMonths(11);
    private static final List<SlaPolicyService.Rule> HIGH_IN_100000_DAYS = List.of(new SlaPolicyService.Rule(Finding.Severity.HIGH, 100000, 10));

    private final Principal admin = () -> "admin";
    private final Principal user = () -> "user";
    private final Principal manager = () -> "manager";

    @Autowired
    private StatsV2Controller controller;
    @Autowired
    private AssetCriticalityService assetCriticalityService;
    @Autowired
    private SlaPolicyService slaPolicyService;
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
    void highCriticalityDoublesTheRiskOfARepository() {
        double before = repositoryRow(TEAM_B_REPO).riskScore();
        assertTrue(before > 0);

        assetCriticalityService.changeRepository(TEAM_B_REPO, Criticality.HIGH, manager);

        BreakdownRow after = repositoryRow(TEAM_B_REPO);
        assertEquals("HIGH", after.criticality());
        assertEquals(before * 2, after.riskScore(), 0.11);
    }

    @Test
    void criticalityFilterKeepsOnlyRepositoriesOfThatCriticality() {
        assetCriticalityService.changeRepository(TEAM_B_REPO, Criticality.HIGH, manager);

        StatsFilter high = filter(List.of(Criticality.HIGH));
        List<BreakdownRow> rows = controller.breakdown(manager, high, Dimension.REPOSITORY, Sort.OPEN, 50);

        assertEquals(List.of(String.valueOf(TEAM_B_REPO)), rows.stream().map(BreakdownRow::key).toList());
        assertEquals(controller.overview(manager, high).open().total(), rows.get(0).open());
    }

    @Test
    void criticalitySlaHoldsUnlessTheTeamHasItsOwn() {
        Finding finding = addOldOpenHighFinding(TEAM_B_REPO);
        assetCriticalityService.changeRepository(TEAM_B_REPO, Criticality.HIGH, manager);
        assertTrue(breached(finding), "Past the global SLA of 30 days");

        slaPolicyService.replaceForCriticality(Criticality.HIGH, HIGH_IN_100000_DAYS, admin);
        assertFalse(breached(finding), "Within the SLA of high criticality");

        slaPolicyService.replaceForTeam(TEAM_B, List.of(new SlaPolicyService.Rule(Finding.Severity.HIGH, 1, 0)), manager);
        assertTrue(breached(finding), "The team's own SLA comes first");
    }

    @Test
    void onlyAnAdministratorSetsTheSlaOfACriticality() {
        assertThrows(UnauthorizedException.class, () -> slaPolicyService.replaceForCriticality(Criticality.HIGH, HIGH_IN_100000_DAYS, manager));
        ResponseStatusException normal = assertThrows(ResponseStatusException.class,
                () -> slaPolicyService.replaceForCriticality(Criticality.NORMAL, HIGH_IN_100000_DAYS, admin));
        assertEquals(HttpStatus.BAD_REQUEST, normal.getStatusCode());

        slaPolicyService.replaceForCriticality(Criticality.LOW, HIGH_IN_100000_DAYS, admin);

        SlaPolicyService.Policies policies = slaPolicyService.policies(user);
        assertEquals(List.of(new SlaPolicyService.CriticalityRules(Criticality.LOW, HIGH_IN_100000_DAYS)), policies.byCriticality());
        assertEquals(4, policies.global().size(), "The global SLA stays as it was");
    }

    @Test
    void onlyATeamManagerOfTheTeamSetsTheCriticality() {
        assertThrows(UnauthorizedException.class, () -> assetCriticalityService.changeRepository(TEAM_A_REPO, Criticality.HIGH, user));
        ResponseStatusException outside = assertThrows(ResponseStatusException.class,
                () -> assetCriticalityService.changeRepository(TEAM_A_REPO, Criticality.HIGH, manager));
        assertEquals(HttpStatus.NOT_FOUND, outside.getStatusCode());
        ResponseStatusException missing = assertThrows(ResponseStatusException.class,
                () -> assetCriticalityService.changeRepository(999_999L, Criticality.HIGH, admin));
        assertEquals(HttpStatus.NOT_FOUND, missing.getStatusCode());

        assetCriticalityService.changeRepository(TEAM_A_REPO, Criticality.LOW, admin);
        assertEquals(Criticality.LOW, codeRepoRepository.findById(TEAM_A_REPO).orElseThrow().getCriticality());
    }

    @Test
    void findingsFixedOnAFeatureBranchBeforeTheMergeCountAsCaughtEarly() {
        CodeRepo repo = codeRepoRepository.findById(TEAM_B_REPO).orElseThrow();
        CodeRepoBranch feature = codeRepoBranchRepository.save(new CodeRepoBranch("feature-shift-left", repo));
        Map<String, Object> onDefault = jdbcTemplate.queryForMap("SELECT f.vulnerability_id, f.location FROM finding f "
                + "JOIN coderepo cr ON cr.id = f.coderepo_id AND f.coderepo_branch_id = cr.default_branch_id WHERE f.coderepo_id = ? LIMIT 1", TEAM_B_REPO);
        Vulnerability merged = vulnerabilityRepository.findById(((Number) onDefault.get("vulnerability_id")).longValue()).orElseThrow();
        Vulnerability other = vulnerabilityRepository.findAll().stream().filter(v -> v.getId() != merged.getId()).findFirst().orElseThrow();

        saveOnFeature(merged, feature, repo, (String) onDefault.get("location"), Finding.Status.NEW);
        saveOnFeature(other, feature, repo, "src/Caught.java:1", Finding.Status.REMOVED);
        saveOnFeature(other, feature, repo, "src/StillOpen.java:1", Finding.Status.NEW);

        ShiftLeft shiftLeft = controller.shiftLeft(manager, new StatsFilter(LocalDate.now().minusDays(1), LocalDate.now(), null, null,
                List.of(TEAM_B_REPO), null, null, null, null, null, null, null));

        assertEquals(3, shiftLeft.found());
        assertEquals(1, shiftLeft.reachedDefault());
        assertEquals(1, shiftLeft.fixedBeforeMerge());
        assertEquals(1, shiftLeft.openOnBranch());
        assertEquals(33.3, shiftLeft.fixedBeforeMergePct());
        assertEquals(3, shiftLeft.bySource().stream().mapToLong(StatsV2Dtos.ShiftLeftRow::found).sum());

        assertEquals(countUserFeatureFindings(), controller.shiftLeft(user, new StatsFilter(LocalDate.now().minusDays(1), LocalDate.now(),
                null, null, null, null, null, null, null, null, null, null)).found(), "The user does not see team B");
    }

    private long countUserFeatureFindings() {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM finding f JOIN coderepo cr ON cr.id = f.coderepo_id "
                + "WHERE cr.team_id IN (1, 3) AND f.coderepo_branch_id <> cr.default_branch_id AND f.inserted_date >= CAST(? AS DATE)",
                Long.class, LocalDate.now().minusDays(1));
    }

    private void saveOnFeature(Vulnerability vulnerability, CodeRepoBranch branch, CodeRepo repo, String location, Finding.Status status) {
        Finding finding = new Finding(vulnerability, null, branch, repo, null, "on a feature branch", location,
                Finding.Severity.HIGH, Finding.Source.SAST);
        finding.updateStatus(status, null);
        findingRepository.saveAndFlush(finding);
    }

    private Finding addOldOpenHighFinding(long repoId) {
        CodeRepo repo = codeRepoRepository.findById(repoId).orElseThrow();
        Finding finding = findingRepository.saveAndFlush(new Finding(vulnerabilityRepository.findAll().get(0), null,
                repo.getDefaultBranch(), repo, null, "old", "src/Old.java:1", Finding.Severity.HIGH, Finding.Source.SAST));
        jdbcTemplate.update("UPDATE finding SET inserted_date = now() - INTERVAL '60 days' WHERE id = ?", finding.getId());
        return finding;
    }

    private boolean breached(Finding finding) {
        StatsFilter repository = new StatsFilter(SINCE_FIXTURE, LocalDate.now(), null, null, List.of(TEAM_B_REPO), null, null, null,
                null, null, null, null);
        return controller.findings(admin, repository, FindingsMetric.BREACHED, null, null, null, null, 0, 200)
                .items().stream().anyMatch(row -> row.id() == finding.getId());
    }

    private BreakdownRow repositoryRow(long repoId) {
        return controller.breakdown(manager, filter(List.of()), Dimension.REPOSITORY, Sort.OPEN, 50).stream()
                .filter(row -> row.key().equals(String.valueOf(repoId))).findFirst().orElseThrow();
    }

    private static StatsFilter filter(List<Criticality> criticalities) {
        return new StatsFilter(SINCE_FIXTURE, LocalDate.now(), null, null, null, null, null, null, null, null, null, criticalities);
    }
}
