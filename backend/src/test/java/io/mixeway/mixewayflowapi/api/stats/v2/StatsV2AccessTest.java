package io.mixeway.mixewayflowapi.api.stats.v2;

import io.mixeway.mixewayflowapi.api.stats.v2.StatsBreakdownService.Dimension;
import io.mixeway.mixewayflowapi.api.stats.v2.StatsBreakdownService.FindingsMetric;
import io.mixeway.mixewayflowapi.api.stats.v2.StatsBreakdownService.Sort;
import io.mixeway.mixewayflowapi.api.stats.v2.StatsTrendService.GroupBy;
import io.mixeway.mixewayflowapi.api.stats.v2.StatsTrendService.Metric;
import io.mixeway.mixewayflowapi.api.stats.v2.StatsV2Dtos.*;
import io.mixeway.mixewayflowapi.config.TestConfig;
import io.mixeway.mixewayflowapi.db.entity.CodeRepo;
import io.mixeway.mixewayflowapi.db.entity.Finding;
import io.mixeway.mixewayflowapi.db.entity.UserInfo;
import io.mixeway.mixewayflowapi.db.repository.CodeRepoRepository;
import io.mixeway.mixewayflowapi.db.repository.FindingRepository;
import io.mixeway.mixewayflowapi.db.repository.UserRepository;
import io.mixeway.mixewayflowapi.domain.findingsnapshot.TakeFindingSnapshotService;
import io.mixeway.mixewayflowapi.domain.roles.FindRoleService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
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
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Every v2 statistic is limited to what the caller may see, and a number agrees with the findings behind it.
 * The fixture users: {@code admin} (ADMIN), {@code user} (USER) in teams 1 and 3, {@code manager}
 * (TEAM_MANAGER) in teams 2 and 3. Team 1 is "Team A", team 2 "Team B", team 3 "Team C".
 */
@SpringBootTest
@ActiveProfiles("ut")
@Import(TestConfig.class)
@Transactional
class StatsV2AccessTest {

    private static final long TEAM_A = 1L;
    private static final long TEAM_B = 2L;
    private static final long TEAM_C = 3L;
    private static final long TEAM_B_REPO = 3L;
    /** Long enough to hold the fixture findings, found in 2024. */
    private static final LocalDate SINCE_FIXTURE = LocalDate.now().minusYears(2).minusMonths(11);

    private final Principal admin = () -> "admin";
    private final Principal user = () -> "user";
    private final Principal manager = () -> "manager";

    @Autowired
    private StatsV2Controller controller;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private CodeRepoRepository codeRepoRepository;
    @Autowired
    private FindingRepository findingRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private FindRoleService findRoleService;
    @Autowired
    private TakeFindingSnapshotService takeFindingSnapshotService;

    @Test
    void filtersOfferExactlyWhatTheUserMaySee() {
        FilterOptions options = controller.filters(user);

        assertEquals(Set.of(TEAM_A, TEAM_C), options.teams().stream().map(Option::id).collect(Collectors.toSet()));
        assertEquals(reposOfTeams(TEAM_A, TEAM_C), options.repositories().stream().map(RepositoryOption::id).collect(Collectors.toSet()));
        assertEquals(Set.of(TEAM_B, TEAM_C), controller.filters(manager).teams().stream().map(Option::id).collect(Collectors.toSet()));
        assertEquals(allRepos(), controller.filters(admin).repositories().stream().map(RepositoryOption::id).collect(Collectors.toSet()));
    }

    @Test
    void teamOrRepositoryOutsideTheScopeIsNotFoundEverywhere() {
        assertNotFoundEverywhere(user, filter(List.of(TEAM_B), List.of()));
        assertNotFoundEverywhere(user, filter(List.of(TEAM_A, TEAM_B), List.of()));
        assertNotFoundEverywhere(user, filter(List.of(), List.of(TEAM_B_REPO)));
        assertNotFoundEverywhere(manager, filter(List.of(TEAM_A), List.of()));
        assertNotFoundEverywhere(admin, filter(List.of(999_999L), List.of()));
    }

    @Test
    void openFindingsAreCountedOnlyInTheScope() {
        assertEquals(openOnDefaultBranches(reposOfTeams(TEAM_A, TEAM_C)), controller.overview(user, period()).open().total());
        assertEquals(openOnDefaultBranches(reposOfTeams(TEAM_B, TEAM_C)), controller.overview(manager, period()).open().total());
        assertEquals(openOnDefaultBranches(allRepos()), controller.overview(admin, period()).open().total());
        assertEquals(openOnDefaultBranches(reposOfTeams(TEAM_B)),
                controller.overview(manager, filter(List.of(TEAM_B), List.of())).open().total());
    }

    @Test
    void everyNumberOfTheOverviewMatchesItsDrillDown() {
        fixTwoFindingsAndSuppressOne();
        StatsFilter filter = period();
        Overview overview = controller.overview(manager, filter);

        assertTrue(overview.current().fixed() >= 2);
        assertTrue(overview.current().suppressed() >= 1);
        assertEquals(overview.open().total(), findings(manager, filter, FindingsMetric.OPEN).total());
        assertEquals(overview.open().exploitable(), findings(manager, filter, FindingsMetric.EXPLOITABLE).total());
        assertEquals(overview.open().slaBreached(), findings(manager, filter, FindingsMetric.BREACHED).total());
        assertEquals(overview.open().slaAtRisk(), findings(manager, filter, FindingsMetric.AT_RISK).total());
        assertEquals(overview.current().introduced(), findings(manager, filter, FindingsMetric.INTRODUCED).total());
        assertEquals(overview.current().fixed(), findings(manager, filter, FindingsMetric.FIXED).total());
        assertEquals(overview.current().suppressed(), findings(manager, filter, FindingsMetric.SUPPRESSED).total());
        assertEquals(overview.current().introduced() - overview.current().fixed() - overview.current().suppressed(),
                overview.current().netNew());
    }

    @Test
    void drillDownNeverShowsFindingsOutsideTheScope() {
        Set<Long> managerRepos = reposOfTeams(TEAM_B, TEAM_C);
        FindingsPage open = controller.findings(manager, period(), FindingsMetric.OPEN, null, null, null, null, 0, 200);

        assertFalse(open.items().isEmpty());
        assertTrue(open.items().stream().allMatch(row -> managerRepos.contains(row.repositoryId())));

        Long onlyInTeamA = jdbcTemplate.queryForObject("""
            SELECT min(f.vulnerability_id) FROM finding f JOIN coderepo cr ON cr.id = f.coderepo_id
             WHERE cr.team_id = 1 AND f.vulnerability_id NOT IN
                   (SELECT f2.vulnerability_id FROM finding f2 JOIN coderepo cr2 ON cr2.id = f2.coderepo_id WHERE cr2.team_id <> 1)
            """, Long.class);
        assertNotNull(onlyInTeamA);
        assertEquals(0, controller.findings(manager, period(), FindingsMetric.OPEN, onlyInTeamA, null, null, null, 0, 50).total());
        assertTrue(controller.findings(user, period(), FindingsMetric.OPEN, onlyInTeamA, null, null, null, 0, 50).total() > 0);
    }

    @Test
    void rankingsHoldOnlyWhatIsInTheScopeAndAddUpToTheTotal() {
        long open = controller.overview(manager, period()).open().total();

        Set<String> teams = breakdown(manager, Dimension.TEAM).stream().map(BreakdownRow::key).collect(Collectors.toSet());
        assertTrue(Set.of(String.valueOf(TEAM_B), String.valueOf(TEAM_C)).containsAll(teams));
        Set<Long> repos = breakdown(manager, Dimension.REPOSITORY).stream().map(row -> Long.valueOf(row.key())).collect(Collectors.toSet());
        assertTrue(reposOfTeams(TEAM_B, TEAM_C).containsAll(repos));

        for (Dimension dimension : List.of(Dimension.TEAM, Dimension.REPOSITORY, Dimension.SOURCE, Dimension.SEVERITY, Dimension.VULNERABILITY)) {
            assertEquals(open, breakdown(manager, dimension).stream().mapToLong(BreakdownRow::open).sum(),
                    "Open findings of the " + dimension + " ranking");
        }
    }

    @Test
    void trendGroupsHoldOnlyTeamsInTheScopeAndAddUpToTheOverview() {
        StatsFilter filter = period();
        Trend trend = controller.trend(user, filter, Metric.INTRODUCED, GroupBy.TEAM);

        Set<String> groups = trend.points().stream().flatMap(point -> point.values().keySet().stream()).collect(Collectors.toSet());
        assertFalse(groups.isEmpty());
        assertTrue(Set.of("Team A", "Team C").containsAll(groups));
        assertEquals(controller.overview(user, filter).current().introduced(),
                trend.points().stream().flatMap(point -> point.values().values().stream()).mapToLong(Long::longValue).sum());
    }

    @Test
    void backlogTrendEndsWithTheOpenFindingsOfToday() {
        takeFindingSnapshotService.takeSnapshot();
        StatsFilter lastMonth = new StatsFilter(LocalDate.now().minusDays(29), LocalDate.now(), null, null, null, null, null, null, null, null, null, null);

        Trend trend = controller.trend(manager, lastMonth, Metric.BACKLOG, GroupBy.NONE);

        TrendPoint today = trend.points().get(trend.points().size() - 1);
        assertEquals(LocalDate.now(), today.bucket());
        assertEquals(controller.overview(manager, lastMonth).open().total(), today.values().get(StatsTrendService.TOTAL));
    }

    @Test
    void backlogOfEveryBranchIsNotKept() {
        StatsFilter allBranches = new StatsFilter(null, null, null, null, null, StatsFilter.BranchScope.ALL, null, null, null, null, null, null);

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> controller.trend(manager, allBranches, Metric.BACKLOG, GroupBy.NONE));
        assertEquals(HttpStatus.BAD_REQUEST, error.getStatusCode());
    }

    @Test
    void agingAndSlaSortEveryOpenFindingOnce() {
        long open = controller.overview(user, period()).open().total();

        Aging aging = controller.aging(user, period(), 5);
        assertEquals(open, aging.bySeverity().stream()
                .mapToLong(row -> row.days0to7() + row.days8to30() + row.days31to90() + row.days91to180() + row.over180()).sum());
        assertTrue(aging.oldest().size() <= 5);

        Sla sla = controller.sla(user, period(), 5);
        assertEquals(open, sla.open().stream()
                .mapToLong(row -> row.withinSla() + row.atRisk() + row.breached() + row.noSla()).sum());
    }

    @Test
    void remediationCountsTheFixesOfThePeriod() {
        fixTwoFindingsAndSuppressOne();

        Remediation remediation = controller.remediation(manager, period());

        RemediationRow all = remediation.bySeverity().get(0);
        assertEquals(StatsV2Dtos.ALL_SEVERITIES, all.severity());
        assertEquals(controller.overview(manager, period()).current().fixed(), all.fixed());
        assertEquals(all.fixed(), all.within7() + all.within30() + all.within90() + all.over90());
    }

    @Test
    void previousPeriodHasTheSameLengthAndEndsTheDayBefore() {
        StatsFilter november = new StatsFilter(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30), null, null, null, null, null, null, null, null, null, null);

        Overview overview = controller.overview(admin, november);

        assertEquals(LocalDate.of(2026, 10, 2), overview.previousFrom());
        assertEquals(LocalDate.of(2026, 10, 31), overview.previousTo());
    }

    @Test
    void userWithoutTeamsSeesNothing() {
        UserInfo loner = new UserInfo("stats-loner", "password123", Set.of(findRoleService.findUserRole("USER")));
        userRepository.save(loner);
        Principal principal = () -> "stats-loner";

        assertTrue(controller.filters(principal).teams().isEmpty());
        assertEquals(0, controller.overview(principal, period()).open().total());
        assertTrue(controller.breakdown(principal, period(), Dimension.TEAM, Sort.RISK, 20).isEmpty());
        assertEquals(0, controller.findings(principal, period(), FindingsMetric.OPEN, null, null, null, null, 0, 50).total());
    }

    private void assertNotFoundEverywhere(Principal principal, StatsFilter filter) {
        List<Executable> calls = List.of(
                () -> controller.overview(principal, filter),
                () -> controller.trend(principal, filter, Metric.INTRODUCED, GroupBy.NONE),
                () -> controller.aging(principal, filter, 10),
                () -> controller.remediation(principal, filter),
                () -> controller.sla(principal, filter, 10),
                () -> controller.breakdown(principal, filter, Dimension.REPOSITORY, Sort.RISK, 10),
                () -> controller.findings(principal, filter, FindingsMetric.OPEN, null, null, null, null, 0, 10));
        for (Executable call : calls) {
            ResponseStatusException error = assertThrows(ResponseStatusException.class, call);
            assertEquals(HttpStatus.NOT_FOUND, error.getStatusCode());
        }
    }

    private void fixTwoFindingsAndSuppressOne() {
        List<Finding> open = findingRepository.findAll().stream()
                .filter(finding -> finding.getCodeRepo() != null && finding.getCodeRepo().getTeam().getId() == TEAM_C)
                .filter(finding -> finding.getCodeRepoBranch().getId() == finding.getCodeRepo().getDefaultBranch().getId())
                .filter(finding -> finding.getStatus() == Finding.Status.NEW || finding.getStatus() == Finding.Status.EXISTING)
                .limit(3)
                .toList();
        assertEquals(3, open.size(), "The fixture has open findings in team C");
        open.get(0).updateStatus(Finding.Status.REMOVED, null);
        open.get(1).updateStatus(Finding.Status.REMOVED, null);
        open.get(2).suppress(Finding.SuppressedReason.ACCEPTED.name());
        findingRepository.saveAllAndFlush(open);
    }

    private FindingsPage findings(Principal principal, StatsFilter filter, FindingsMetric metric) {
        return controller.findings(principal, filter, metric, null, null, null, null, 0, 1);
    }

    private List<BreakdownRow> breakdown(Principal principal, Dimension dimension) {
        return controller.breakdown(principal, period(), dimension, Sort.OPEN, 500);
    }

    private static StatsFilter period() {
        return new StatsFilter(SINCE_FIXTURE, LocalDate.now(), null, null, null, null, null, null, null, null, null, null);
    }

    private static StatsFilter filter(List<Long> teamIds, List<Long> repoIds) {
        return new StatsFilter(SINCE_FIXTURE, LocalDate.now(), null, teamIds, repoIds, null, null, null, null, null, null, null);
    }

    private Set<Long> reposOfTeams(Long... teamIds) {
        Set<Long> teams = Set.of(teamIds);
        return StreamSupport.stream(codeRepoRepository.findAll().spliterator(), false)
                .filter(repo -> teams.contains(repo.getTeam().getId()))
                .map(CodeRepo::getId)
                .collect(Collectors.toSet());
    }

    private Set<Long> allRepos() {
        return StreamSupport.stream(codeRepoRepository.findAll().spliterator(), false).map(CodeRepo::getId).collect(Collectors.toSet());
    }

    private long openOnDefaultBranches(Set<Long> repoIds) {
        String ids = repoIds.stream().map(String::valueOf).collect(Collectors.joining(","));
        return jdbcTemplate.queryForObject("SELECT count(*) FROM finding f JOIN coderepo cr ON cr.id = f.coderepo_id "
                + "AND f.coderepo_branch_id = cr.default_branch_id WHERE f.status IN ('NEW', 'EXISTING') "
                + "AND f.coderepo_id IN (" + ids + ")", Long.class);
    }
}
