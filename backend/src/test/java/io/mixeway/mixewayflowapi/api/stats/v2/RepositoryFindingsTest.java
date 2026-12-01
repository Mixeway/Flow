package io.mixeway.mixewayflowapi.api.stats.v2;

import io.mixeway.mixewayflowapi.api.stats.v2.RepositoryFindingsService.RepositoryFinding;
import io.mixeway.mixewayflowapi.api.stats.v2.RepositoryListService.RepositoryRow;
import io.mixeway.mixewayflowapi.api.stats.v2.RepositoryListService.Sort;
import io.mixeway.mixewayflowapi.config.TestConfig;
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

import static org.junit.jupiter.api.Assertions.*;

/**
 * The findings list of a repository: only for who may see the repository, the highest priority first, with
 * priorities that add up to the risk the dashboard shows. The fixture users: {@code admin} (ADMIN), {@code user}
 * (USER) in teams 1 and 3, {@code manager} (TEAM_MANAGER) in teams 2 and 3. Repository 3 belongs to team 2.
 */
@SpringBootTest
@ActiveProfiles("ut")
@Import(TestConfig.class)
@Transactional
class RepositoryFindingsTest {

    private static final long TEAM_B_REPO = 3L;
    private static final Set<String> OPEN = Set.of("NEW", "EXISTING");

    private final Principal admin = () -> "admin";
    private final Principal user = () -> "user";
    private final Principal manager = () -> "manager";

    @Autowired
    private RepositoryListController controller;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void onlyWhoMaySeeTheRepositoryGetsItsFindings() {
        assertFalse(controller.findings(manager, TEAM_B_REPO, null).isEmpty());
        assertFalse(controller.findings(admin, TEAM_B_REPO, null).isEmpty());

        ResponseStatusException hidden = assertThrows(ResponseStatusException.class,
                () -> controller.findings(user, TEAM_B_REPO, null));
        assertEquals(HttpStatus.NOT_FOUND, hidden.getStatusCode());
    }

    @Test
    void theDefaultBranchIsListedTheHighestPriorityFirst() {
        List<RepositoryFinding> findings = controller.findings(manager, TEAM_B_REPO, null);

        assertEquals(findings.stream().sorted(Comparator.comparingDouble(RepositoryFinding::priority).reversed()).toList(),
                findings);
        Long onDefault = jdbcTemplate.queryForObject("""
                SELECT count(*) FROM finding f JOIN coderepo cr ON cr.id = f.coderepo_id
                 WHERE cr.id = ? AND f.coderepo_branch_id = cr.default_branch_id
                """, Long.class, TEAM_B_REPO);
        assertEquals(onDefault, (long) findings.size());
    }

    @Test
    void openPrioritiesAddUpToTheRiskOfTheRepository() {
        for (RepositoryRow row : controller.list(manager, null, null, null, null, null, Sort.RISK, false, 0, 100).items()) {
            List<RepositoryFinding> findings = controller.findings(manager, row.id(), null);
            List<RepositoryFinding> open = findings.stream().filter(f -> OPEN.contains(f.status())).toList();

            assertEquals(row.open(), open.size(), "Open findings of " + row.name());
            assertEquals(row.riskScore(), open.stream().mapToDouble(RepositoryFinding::priority).sum(), 0.051 + 0.005 * open.size(),
                    "Risk of " + row.name());
            assertEquals(row.exploitable(), open.stream().filter(RepositoryFinding::exploitable).count(), "Exploitable in " + row.name());
            assertTrue(findings.stream().filter(f -> !OPEN.contains(f.status()))
                    .allMatch(f -> f.priority() == 0 && f.slaDue() == null), "Resolved findings have no priority or SLA");
        }
    }

    @Test
    void exploitSignalsAndWeaknessesComeWithEachFinding() {
        RepositoryFinding first = controller.findings(manager, TEAM_B_REPO, null).stream()
                .filter(f -> OPEN.contains(f.status())).findFirst().orElseThrow();
        long vulnerabilityId = jdbcTemplate.queryForObject("SELECT vulnerability_id FROM finding WHERE id = ?", Long.class, first.id());
        jdbcTemplate.update("UPDATE vulnerability SET exploit_exists = TRUE, epss_percentile = 97.5 WHERE id = ?", vulnerabilityId);
        jdbcTemplate.update("DELETE FROM vulnerability_cwe WHERE vulnerability_id = ?", vulnerabilityId);
        jdbcTemplate.update("INSERT INTO vulnerability_cwe (vulnerability_id, cwe_id) VALUES (?, 89), (?, 79)", vulnerabilityId, vulnerabilityId);

        RepositoryFinding marked = controller.findings(manager, TEAM_B_REPO, null).stream()
                .filter(f -> f.id() == first.id()).findFirst().orElseThrow();

        assertTrue(marked.exploitExists());
        assertTrue(marked.exploitable());
        assertEquals(0.975, marked.epssPercentile(), 0.0001);
        assertEquals(List.of(79, 89), marked.cwes());
        assertTrue(marked.priority() >= first.priority() * 2 - 0.1, "An exploitable finding counts twice");
    }

    @Test
    void anotherBranchListsItsOwnFindings() {
        Long branch = jdbcTemplate.queryForList("""
                SELECT f.coderepo_branch_id FROM finding f JOIN coderepo cr ON cr.id = f.coderepo_id
                 WHERE cr.id = ? AND f.coderepo_branch_id <> cr.default_branch_id LIMIT 1
                """, Long.class, TEAM_B_REPO).stream().findFirst().orElse(null);
        if (branch == null) {
            Long defaultBranch = jdbcTemplate.queryForObject("SELECT default_branch_id FROM coderepo WHERE id = ?", Long.class, TEAM_B_REPO);
            assertEquals(controller.findings(manager, TEAM_B_REPO, null), controller.findings(manager, TEAM_B_REPO, defaultBranch));
            return;
        }
        Long onBranch = jdbcTemplate.queryForObject("SELECT count(*) FROM finding WHERE coderepo_id = ? AND coderepo_branch_id = ?",
                Long.class, TEAM_B_REPO, branch);

        assertEquals(onBranch, (long) controller.findings(manager, TEAM_B_REPO, branch).size());
    }
}
