package io.mixeway.mixewayflowapi.api.stats;

import io.mixeway.mixewayflowapi.api.stats.dto.TopRepoFindingsDto;
import io.mixeway.mixewayflowapi.api.stats.dto.TopVulnerabilityDto;
import io.mixeway.mixewayflowapi.config.TestConfig;
import io.mixeway.mixewayflowapi.db.entity.CodeRepo;
import io.mixeway.mixewayflowapi.db.entity.CodeRepoBranch;
import io.mixeway.mixewayflowapi.db.entity.CodeRepoFindingStats;
import io.mixeway.mixewayflowapi.db.entity.Finding;
import io.mixeway.mixewayflowapi.db.entity.Vulnerability;
import io.mixeway.mixewayflowapi.db.repository.CodeRepoBranchRepository;
import io.mixeway.mixewayflowapi.db.repository.CodeRepoFindingStatsRepository;
import io.mixeway.mixewayflowapi.db.repository.CodeRepoRepository;
import io.mixeway.mixewayflowapi.db.repository.FindingRepository;
import io.mixeway.mixewayflowapi.db.repository.VulnerabilityRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.security.Principal;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Every statistic is limited to what the caller may see. The fixture users: {@code admin} (ADMIN) belongs to
 * teams 1, 2 and 3, {@code user} (USER) to teams 1 and 3, {@code manager} (TEAM_MANAGER) to teams 2 and 3.
 */
@SpringBootTest
@ActiveProfiles("ut")
@Import(TestConfig.class)
@Transactional
class StatsControllerAccessTest {

    private static final long TEAM_A = 1L;
    private static final long TEAM_B = 2L;
    private static final long TEAM_C = 3L;
    private static final long MISSING_TEAM = 999_999L;
    private static final long TEAM_B_REPO = 3L;
    private static final List<String> SOURCES = List.of("SAST", "SCA", "IAC", "SECRETS", "DAST", "GITLAB_SCANNER");

    private final Principal admin = () -> "admin";
    private final Principal user = () -> "user";
    private final Principal manager = () -> "manager";

    @Autowired
    private StatsController statsController;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private CodeRepoRepository codeRepoRepository;
    @Autowired
    private CodeRepoBranchRepository codeRepoBranchRepository;
    @Autowired
    private CodeRepoFindingStatsRepository codeRepoFindingStatsRepository;
    @Autowired
    private FindingRepository findingRepository;
    @Autowired
    private VulnerabilityRepository vulnerabilityRepository;

    @Test
    void eachRoleSeesTheTeamsItMayAccess() {
        Set<Long> allTeams = new HashSet<>(jdbcTemplate.queryForList("SELECT id FROM team", Long.class));

        assertEquals(allTeams, teamIds(statsController.getTeamsSummary(admin, null)));
        assertEquals(Set.of(TEAM_A, TEAM_C), teamIds(statsController.getTeamsSummary(user, null)));
        assertEquals(Set.of(TEAM_B, TEAM_C), teamIds(statsController.getTeamsSummary(manager, null)));

        assertEquals(2, body(statsController.getDashboardMetrics(user), Map.class).get("teams"));
        assertEquals(allTeams.size(), body(statsController.getDashboardMetrics(admin), Map.class).get("teams"));
    }

    @Test
    void teamFilterNarrowsTheTeamsSummary() {
        assertEquals(Set.of(TEAM_C), teamIds(statsController.getTeamsSummary(user, TEAM_C)));
    }

    @Test
    void summaryCountsOnlyRepositoriesInScope() {
        assertEquals(reposOfTeams(TEAM_A, TEAM_C).size(), body(statsController.getVulnerabilitySummary(user, null), Map.class).get("totalRepos"));
        assertEquals(reposOfTeams(TEAM_B, TEAM_C).size(), body(statsController.getVulnerabilitySummary(manager, null), Map.class).get("totalRepos"));
        assertEquals(reposOfTeams(TEAM_B).size(), body(statsController.getVulnerabilitySummary(manager, TEAM_B), Map.class).get("totalRepos"));
    }

    @Test
    void teamOutsideScopeIsAnsweredAsNotFoundEverywhere() {
        assertAllNotFound(user, TEAM_B);
        assertAllNotFound(manager, TEAM_A);
        assertAllNotFound(admin, MISSING_TEAM);
    }

    @Test
    void rankingsListOnlyRepositoriesInScope() {
        saveSnapshotForEveryRepository();

        Set<Long> userRepos = reposOfTeams(TEAM_A, TEAM_C);
        Set<Long> managerRepos = reposOfTeams(TEAM_B, TEAM_C);

        assertScoped(userRepos, topRepoIds(user));
        assertScoped(managerRepos, topRepoIds(manager));
        Set<Long> allRepos = StreamSupport.stream(codeRepoRepository.findAll().spliterator(), false)
                .map(CodeRepo::getId).collect(Collectors.toSet());
        assertEquals(allRepos, topRepoIds(admin));

        Set<Long> userDetailed = topReposDetailed(user, null).stream().map(TopRepoFindingsDto::getRepoId).collect(Collectors.toSet());
        Set<Long> managerDetailed = topReposDetailed(manager, null).stream().map(TopRepoFindingsDto::getRepoId).collect(Collectors.toSet());
        assertFalse(userDetailed.isEmpty(), "The fixture has open findings in the user's teams");
        assertScoped(userRepos, userDetailed);
        assertScoped(managerRepos, managerDetailed);
        assertTrue(topReposDetailed(manager, null).stream().noneMatch(dto -> "Team A".equals(dto.getTeamName())));
    }

    @Test
    void vulnerabilityRankingCountsOnlyFindingsInScope() {
        long managerTotal = topReposDetailed(manager, null).stream().mapToLong(TopRepoFindingsDto::getTotal).sum();

        assertEquals(managerTotal, topVulnerabilitiesTotal(manager, null));
        assertEquals(openDefaultBranchFindings(reposOfTeams(TEAM_B, TEAM_C)), managerTotal);
    }

    @Test
    void rankingsCountOnlyTheDefaultBranch() {
        long repoTotalBefore = topReposDetailed(manager, TEAM_B).stream().mapToLong(TopRepoFindingsDto::getTotal).sum();
        long vulnTotalBefore = topVulnerabilitiesTotal(manager, TEAM_B);

        CodeRepo repo = codeRepoRepository.findById(TEAM_B_REPO).orElseThrow();
        CodeRepoBranch feature = codeRepoBranchRepository.save(new CodeRepoBranch("feature-stats", repo));
        Vulnerability vulnerability = vulnerabilityRepository.findAll().iterator().next();
        findingRepository.saveAndFlush(new Finding(vulnerability, null, feature, repo, null,
                "found on a feature branch", "src/Feature.java:1", Finding.Severity.HIGH, Finding.Source.SAST));

        assertEquals(repoTotalBefore, topReposDetailed(manager, TEAM_B).stream().mapToLong(TopRepoFindingsDto::getTotal).sum());
        assertEquals(vulnTotalBefore, topVulnerabilitiesTotal(manager, TEAM_B));
    }

    @Test
    void snapshotTotalsIncludeDast() {
        CodeRepo repo = codeRepoRepository.findById(TEAM_B_REPO).orElseThrow();
        CodeRepoFindingStats stats = new CodeRepoFindingStats(repo,
                0, 0, 0, 0,
                0, 0, 0, 0,
                0, 0, 0, 0,
                0, 0, 0, 0,
                0, 0, 0, 0,
                2, 1, 0, 0,
                3, 0, 0, 0);
        stats.setDateInserted(LocalDateTime.now().plusDays(10));
        codeRepoFindingStatsRepository.save(stats);

        Map<?, ?> summary = body(statsController.getVulnerabilitySummary(manager, TEAM_B), Map.class);
        assertEquals(2, summary.get("criticalTotal"));
        assertEquals(1, summary.get("highTotal"));
        assertEquals(3, summary.get("dastTotal"));
        assertEquals(3, summary.get("openTotal"));

        Map<?, ?> team = ((List<?>) body(statsController.getTeamsSummary(manager, TEAM_B), List.class)).stream()
                .map(Map.class::cast).findFirst().orElseThrow();
        assertEquals(2, team.get("criticalCount"));
        assertEquals(1, team.get("highCount"));

        List<?> trend = body(statsController.getVulnerabilityTrend(manager, TEAM_B, 30), List.class);
        assertTrue(trend.stream().map(Map.class::cast).anyMatch(day -> Integer.valueOf(2).equals(day.get("dastCritical"))));
    }

    private void assertAllNotFound(Principal principal, long teamId) {
        assertNotFound(statsController.getVulnerabilityTrend(principal, teamId, 30));
        assertNotFound(statsController.getVulnerabilitySummary(principal, teamId));
        assertNotFound(statsController.getTopVulnerableRepos(principal, teamId, 10));
        assertNotFound(statsController.getTeamsSummary(principal, teamId));
        assertNotFound(statsController.getTopReposDetailed(principal, teamId, 10));
        assertNotFound(statsController.getTopVulnerabilities(principal, "SAST", teamId, 10));
    }

    private static void assertNotFound(ResponseEntity<?> response) {
        assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
        assertNull(response.getBody());
    }

    private static void assertScoped(Set<Long> scope, Set<Long> listed) {
        assertTrue(scope.containsAll(listed), "Listed " + listed + " beyond the scope " + scope);
    }

    private void saveSnapshotForEveryRepository() {
        for (CodeRepo repo : codeRepoRepository.findAll()) {
            CodeRepoFindingStats stats = new CodeRepoFindingStats(repo,
                    1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
                    1, 0, 0, 0);
            stats.setDateInserted(LocalDateTime.now().plusDays(5));
            codeRepoFindingStatsRepository.save(stats);
        }
    }

    private Set<Long> topRepoIds(Principal principal) {
        return ((List<?>) body(statsController.getTopVulnerableRepos(principal, null, 1000), List.class)).stream()
                .map(Map.class::cast)
                .map(row -> ((Number) row.get("repoId")).longValue())
                .collect(Collectors.toSet());
    }

    @SuppressWarnings("unchecked")
    private List<TopRepoFindingsDto> topReposDetailed(Principal principal, Long teamId) {
        return body(statsController.getTopReposDetailed(principal, teamId, 1000), List.class);
    }

    @SuppressWarnings("unchecked")
    private long topVulnerabilitiesTotal(Principal principal, Long teamId) {
        return SOURCES.stream()
                .flatMap(source -> ((List<TopVulnerabilityDto>) body(statsController.getTopVulnerabilities(principal, source, teamId, 1000), List.class)).stream())
                .mapToLong(TopVulnerabilityDto::getCount)
                .sum();
    }

    private Set<Long> teamIds(ResponseEntity<?> response) {
        return ((List<?>) body(response, List.class)).stream()
                .map(Map.class::cast)
                .map(row -> ((Number) row.get("teamId")).longValue())
                .collect(Collectors.toSet());
    }

    private Set<Long> reposOfTeams(Long... teamIds) {
        Set<Long> teams = Set.of(teamIds);
        return StreamSupport.stream(codeRepoRepository.findAll().spliterator(), false)
                .filter(repo -> teams.contains(repo.getTeam().getId()))
                .map(CodeRepo::getId)
                .collect(Collectors.toSet());
    }

    private long openDefaultBranchFindings(Set<Long> repoIds) {
        String ids = repoIds.stream().map(String::valueOf).collect(Collectors.joining(","));
        return jdbcTemplate.queryForObject("SELECT count(*) FROM finding f JOIN coderepo cr ON f.coderepo_id = cr.id "
                + "AND f.coderepo_branch_id = cr.default_branch_id WHERE f.status IN ('NEW','EXISTING') "
                + "AND f.coderepo_id IN (" + ids + ")", Long.class);
    }

    private static <T> T body(ResponseEntity<?> response, Class<T> type) {
        assertEquals(HttpStatus.OK, response.getStatusCode());
        return type.cast(response.getBody());
    }
}
