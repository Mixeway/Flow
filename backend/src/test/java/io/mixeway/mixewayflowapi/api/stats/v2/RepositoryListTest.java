package io.mixeway.mixewayflowapi.api.stats.v2;

import io.mixeway.mixewayflowapi.api.stats.v2.RepositoryListService.Attention;
import io.mixeway.mixewayflowapi.api.stats.v2.RepositoryListService.RepositoryPage;
import io.mixeway.mixewayflowapi.api.stats.v2.RepositoryListService.RepositoryRow;
import io.mixeway.mixewayflowapi.api.stats.v2.RepositoryListService.Sort;
import io.mixeway.mixewayflowapi.api.stats.v2.StatsBreakdownService.Dimension;
import io.mixeway.mixewayflowapi.config.TestConfig;
import io.mixeway.mixewayflowapi.domain.findingsnapshot.TakeFindingSnapshotService;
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
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The dashboard's repository list holds exactly the repositories the caller may see, with numbers that agree with
 * the statistics. The fixture users: {@code admin} (ADMIN), {@code user} (USER) in teams 1 and 3, {@code manager}
 * (TEAM_MANAGER) in teams 2 and 3. Repository 3 belongs to team 2.
 */
@SpringBootTest
@ActiveProfiles("ut")
@Import(TestConfig.class)
@Transactional
class RepositoryListTest {

    private static final long TEAM_A = 1L;
    private static final long TEAM_B_REPO = 3L;

    private final Principal admin = () -> "admin";
    private final Principal user = () -> "user";
    private final Principal manager = () -> "manager";

    @Autowired
    private RepositoryListController controller;
    @Autowired
    private StatsV2Controller statsController;
    @Autowired
    private TakeFindingSnapshotService takeFindingSnapshotService;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void eachRoleListsOnlyTheRepositoriesItMaySee() {
        assertEquals(reposOfTeams(1, 3), ids(list(user)));
        assertEquals(reposOfTeams(2, 3), ids(list(manager)));
        assertEquals(Set.copyOf(jdbcTemplate.queryForList("SELECT id FROM coderepo", Long.class)), ids(list(admin)));

        ResponseStatusException outside = assertThrows(ResponseStatusException.class,
                () -> controller.list(manager, List.of(TEAM_A), null, null, null, null, Sort.RISK, false, 0, 100));
        assertEquals(HttpStatus.NOT_FOUND, outside.getStatusCode());
    }

    @Test
    void numbersOfARowAgreeWithTheStatistics() {
        StatsFilter defaults = StatsFilter.defaults();
        List<StatsV2Dtos.BreakdownRow> ranking = statsController.breakdown(manager, defaults, Dimension.REPOSITORY,
                StatsBreakdownService.Sort.OPEN, 100);
        for (RepositoryRow row : list(manager).items()) {
            StatsV2Dtos.BreakdownRow same = ranking.stream().filter(rank -> rank.key().equals(String.valueOf(row.id())))
                    .findFirst().orElse(null);
            assertEquals(same != null ? same.open() : 0, row.open(), "Open findings of " + row.name());
            assertEquals(same != null ? same.riskScore() : 0, row.riskScore(), 0.11, "Risk of " + row.name());
            assertEquals(row.open(), row.critical() + row.high() + row.medium() + row.low());
        }
    }

    @Test
    void theRiskiestRepositoryComesFirst() {
        List<Double> risks = list(admin).items().stream().map(RepositoryRow::riskScore).toList();

        assertEquals(risks.stream().sorted(Comparator.reverseOrder()).toList(), risks);
    }

    @Test
    void attentionFiltersKeepTheRepositoriesThatNeedIt() {
        jdbcTemplate.update("""
            INSERT INTO scan_info (coderepo_id, coderepo_branch_id, commit_id, inserted_date, sca_scan_status, sast_scan_status,
                                   iac_scan_status, secrets_scan_status, sca_high, sca_critical, sast_high, sast_critical,
                                   iac_high, iac_critical, secrets_high, secrets_critical)
            SELECT id, default_branch_id, 'fresh', now(), 'SUCCESS', 'SUCCESS', 'SUCCESS', 'SUCCESS', 0, 0, 0, 0, 0, 0, 0, 0
              FROM coderepo WHERE id = ?
            """, TEAM_B_REPO);
        RepositoryPage all = list(manager);

        RepositoryPage stale = controller.list(manager, null, null, null, null, List.of(Attention.STALE), Sort.RISK, false, 0, 100);
        assertFalse(ids(stale).contains(TEAM_B_REPO), "Scanned today");
        assertEquals(all.attention().get("STALE"), stale.total());
        assertTrue(stale.items().stream().allMatch(row -> row.lastScan() == null || row.daysSinceLastScan() > 7));

        RepositoryPage critical = controller.list(manager, null, null, null, null, List.of(Attention.CRITICAL), Sort.RISK, false, 0, 100);
        assertEquals(all.items().stream().filter(row -> row.critical() > 0).count(), critical.total());
        assertEquals(all.attention().get("CRITICAL"), critical.total());
    }

    @Test
    void searchMatchesNameUrlOrTeam() {
        String name = jdbcTemplate.queryForObject("SELECT name FROM coderepo WHERE id = ?", String.class, TEAM_B_REPO);

        RepositoryPage found = controller.list(manager, null, null, null, name.toUpperCase(), null, Sort.NAME, true, 0, 100);

        assertTrue(ids(found).contains(TEAM_B_REPO));
        assertTrue(found.items().stream().allMatch(row -> row.name().toLowerCase().contains(name.toLowerCase())
                || row.url().toLowerCase().contains(name.toLowerCase()) || row.teamName().toLowerCase().contains(name.toLowerCase())));
    }

    @Test
    void trendEndsWithTodaysBacklog() {
        takeFindingSnapshotService.takeSnapshot();

        for (RepositoryRow row : list(manager).items()) {
            assertEquals(RepositoryListService.TREND_DAYS, row.trend().size());
            Long today = row.trend().get(row.trend().size() - 1);
            assertEquals(row.open(), today == null ? 0 : today, "Today's backlog of " + row.name());
        }
    }

    @Test
    void idsNarrowTheListToTheRepositoriesAsked() {
        Long own = reposOfTeams(2).iterator().next();

        RepositoryPage asked = controller.list(manager, null, List.of(own), null, null, null, Sort.RISK, false, 0, 100);

        assertEquals(Set.of(own), ids(asked));
        ResponseStatusException foreign = assertThrows(ResponseStatusException.class,
                () -> controller.list(manager, null, reposOfTeams(1).stream().toList(), null, null, null, Sort.RISK, false, 0, 100));
        assertEquals(HttpStatus.NOT_FOUND, foreign.getStatusCode());
    }

    @Test
    void pagesHoldTheRequestedNumberOfRows() {
        long total = list(admin).total();

        RepositoryPage first = controller.list(admin, null, null, null, null, null, Sort.NAME, true, 0, 2);
        RepositoryPage second = controller.list(admin, null, null, null, null, null, Sort.NAME, true, 1, 2);

        assertEquals(total, first.total());
        assertEquals(Math.min(2, total), first.items().size());
        assertTrue(second.items().stream().noneMatch(row -> ids(first).contains(row.id())));
    }

    private RepositoryPage list(Principal principal) {
        return controller.list(principal, null, null, null, null, null, Sort.RISK, false, 0, 100);
    }

    private static Set<Long> ids(RepositoryPage page) {
        return page.items().stream().map(RepositoryRow::id).collect(Collectors.toSet());
    }

    private Set<Long> reposOfTeams(long... teamIds) {
        String ids = java.util.Arrays.stream(teamIds).mapToObj(String::valueOf).collect(Collectors.joining(","));
        return Set.copyOf(jdbcTemplate.queryForList("SELECT id FROM coderepo WHERE team_id IN (" + ids + ")", Long.class));
    }

}
