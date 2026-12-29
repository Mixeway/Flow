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
    private TeamFindingsController teamFindings;
    @Autowired
    private CloudFindingsController cloudFindings;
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

    @Test
    void detailsOfAFindingOutsideTheRepositoryAreNotFound() {
        long otherRepoFinding = jdbcTemplate.queryForObject(
                "SELECT id FROM finding WHERE coderepo_id <> ? ORDER BY id LIMIT 1", Long.class, TEAM_B_REPO);
        long ownFinding = controller.findings(manager, TEAM_B_REPO, null).get(0).id();

        ResponseStatusException elsewhere = assertThrows(ResponseStatusException.class,
                () -> controller.finding(manager, TEAM_B_REPO, otherRepoFinding));
        assertEquals(HttpStatus.NOT_FOUND, elsewhere.getStatusCode());
        ResponseStatusException hidden = assertThrows(ResponseStatusException.class,
                () -> controller.finding(user, TEAM_B_REPO, ownFinding));
        assertEquals(HttpStatus.NOT_FOUND, hidden.getStatusCode());
    }

    @Test
    void detailsSayWhyItMattersWhereItIsAndWhatHappened() {
        RepositoryFinding row = controller.findings(manager, TEAM_B_REPO, null).get(0);
        long vulnerabilityId = jdbcTemplate.queryForObject("SELECT vulnerability_id FROM finding WHERE id = ?", Long.class, row.id());
        jdbcTemplate.update("DELETE FROM vulnerability_cwe WHERE vulnerability_id = ?", vulnerabilityId);
        jdbcTemplate.update("INSERT INTO vulnerability_cwe (vulnerability_id, cwe_id) VALUES (?, 89)", vulnerabilityId);
        jdbcTemplate.update("""
                INSERT INTO finding_event (finding_id, coderepo_id, coderepo_branch_id, source, severity, from_status, to_status, occurred_at)
                SELECT id, coderepo_id, coderepo_branch_id, source, severity, 'NEW', 'EXISTING', now() - INTERVAL '2 days' FROM finding WHERE id = ?
                """, row.id());
        jdbcTemplate.update("""
                INSERT INTO comment (message, finding_id, user_id, created_date, updated_date)
                SELECT 'Looking into it', ?, id, now(), now() FROM users WHERE username = 'manager'
                """, row.id());
        jdbcTemplate.update("INSERT INTO coderepo_branch (name, coderepo_id, exists_on_remote) VALUES ('feature/x', ?, true)", TEAM_B_REPO);
        jdbcTemplate.update("""
                INSERT INTO finding (vulnerability_id, coderepo_branch_id, coderepo_id, explanation, location, severity, status, source,
                                     inserted_date, updated_date, ai_verification_grade, reopen_count)
                SELECT vulnerability_id, (SELECT id FROM coderepo_branch WHERE name = 'feature/x' AND coderepo_id = ?), coderepo_id,
                       explanation, location, severity, 'NEW', source, now(), now(), 'NOT_VERIFIED', 0
                  FROM finding WHERE id = ?
                """, TEAM_B_REPO, row.id());

        RepositoryFindingsService.FindingDetails details = controller.finding(manager, TEAM_B_REPO, row.id());

        assertEquals(row.id(), details.finding().id());
        assertEquals(row.priority(), details.finding().priority());
        assertTrue(details.owasp().contains("A03"), "CWE-89 is injection");
        Integer policyDays = jdbcTemplate.queryForList("SELECT days FROM sla_policy WHERE team_id IS NULL AND severity = ? AND criticality IS NULL",
                Integer.class, row.severity()).stream().findFirst().orElse(null);
        assertEquals(policyDays, details.slaDays());
        assertEquals(List.of("NEW", "EXISTING"), List.of(details.history().get(0).fromStatus(), details.history().get(0).toStatus()));
        assertEquals("manager", details.comments().get(0).author());
        assertEquals("Looking into it", details.comments().get(0).message());
        assertEquals(2, details.branches().size());
        assertTrue(details.branches().get(0).isDefault());
        assertEquals(row.id(), details.branches().get(0).findingId());
        assertEquals("feature/x", details.branches().get(1).name());
    }

    @Test
    void detailsCarryTheSecretAssessment() {
        long id = controller.findings(manager, TEAM_B_REPO, null).get(0).id();
        jdbcTemplate.update("""
                UPDATE finding SET original_severity = 'CRITICAL', ai_classification = 'TEST_CREDENTIAL',
                                   ai_overridden_by_user = TRUE WHERE id = ?
                """, id);

        RepositoryFindingsService.FindingDetails details = controller.finding(manager, TEAM_B_REPO, id);

        assertEquals("CRITICAL", details.scannerSeverity());
        assertEquals("TEST_CREDENTIAL", details.aiClassification());
        assertTrue(details.aiOverriddenByUser());
    }

    @Test
    void findingsOfANamelessVulnerabilityAreNamedAfterTheirRule() {
        jdbcTemplate.update("INSERT INTO vulnerability (name, inserted_date) VALUES ('', now()) ON CONFLICT (name) DO NOTHING");
        long blank = jdbcTemplate.queryForObject("SELECT id FROM vulnerability WHERE name = ''", Long.class);
        String insert = """
                INSERT INTO finding (vulnerability_id, coderepo_branch_id, coderepo_id, explanation, location, severity, status, source,
                                     inserted_date, updated_date, ai_verification_grade, reopen_count)
                SELECT ?, default_branch_id, id, ?, ?, 'CRITICAL', 'NEW', ?, now(), now(), 'NOT_VERIFIED', 0 FROM coderepo WHERE id = ?
                """;
        jdbcTemplate.update(insert, blank, "Found Secret in file docs/a.md. Full fingerprint: 9c7e27:docs/a.md:curl-auth-header:110",
                "docs/a.md:110", "SECRETS", TEAM_B_REPO);
        jdbcTemplate.update(insert, blank, "Found Secret in file docs/b.md. Full fingerprint: 9c7e27:docs/b.md:private-key:4",
                "docs/b.md:4", "SECRETS", TEAM_B_REPO);
        jdbcTemplate.update(insert, blank, null, "Settings/Merge checks", "GITLAB_SCANNER", TEAM_B_REPO);

        Set<String> names = controller.findings(manager, TEAM_B_REPO, null).stream()
                .filter(f -> Set.of("docs/a.md:110", "docs/b.md:4", "Settings/Merge checks").contains(f.location()))
                .map(RepositoryFinding::name).collect(java.util.stream.Collectors.toSet());

        assertEquals(Set.of("Secret matched by rule curl-auth-header", "Secret matched by rule private-key",
                "Unnamed gitlab scanner finding"), names);
    }

    @Test
    void aTeamListsTheDefaultBranchFindingsOfItsRepositories() {
        Long teamId = jdbcTemplate.queryForObject("SELECT team_id FROM coderepo WHERE id = ?", Long.class, TEAM_B_REPO);

        List<RepositoryFinding> findings = teamFindings.findings(manager, teamId);

        assertFalse(findings.isEmpty());
        assertEquals(findings.stream()
                .sorted(Comparator.comparingDouble(RepositoryFinding::priority).reversed().thenComparingLong(RepositoryFinding::id))
                .toList(), findings);
        Long expected = jdbcTemplate.queryForObject("""
                SELECT count(*) FROM finding f JOIN coderepo cr ON cr.id = f.coderepo_id
                 WHERE cr.team_id = ? AND f.coderepo_branch_id = cr.default_branch_id
                """, Long.class, teamId);
        assertEquals(expected, (long) findings.size());
        assertTrue(findings.stream().allMatch(finding -> finding.assetId() > 0 && finding.assetName() != null));
        assertEquals(findings.get(0).id(), teamFindings.finding(manager, teamId, findings.get(0).id()).finding().id());

        ResponseStatusException hidden = assertThrows(ResponseStatusException.class, () -> teamFindings.findings(user, teamId));
        assertEquals(HttpStatus.NOT_FOUND, hidden.getStatusCode());
    }

    @Test
    void anUnknownCloudSubscriptionIsNotFound() {
        ResponseStatusException missing = assertThrows(ResponseStatusException.class,
                () -> cloudFindings.findings(admin, 9_999_999L));
        assertEquals(HttpStatus.NOT_FOUND, missing.getStatusCode());
    }
}
