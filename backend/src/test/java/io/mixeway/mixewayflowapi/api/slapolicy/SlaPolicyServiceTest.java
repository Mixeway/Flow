package io.mixeway.mixewayflowapi.api.slapolicy;

import io.mixeway.mixewayflowapi.api.slapolicy.SlaPolicyService.Rule;
import io.mixeway.mixewayflowapi.api.slapolicy.SlaPolicyService.TeamRules;
import io.mixeway.mixewayflowapi.config.TestConfig;
import io.mixeway.mixewayflowapi.db.entity.Finding;
import io.mixeway.mixewayflowapi.exceptions.UnauthorizedException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.security.Principal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The fixture users: {@code admin} (ADMIN), {@code user} (USER) in teams 1 and 3, {@code manager}
 * (TEAM_MANAGER) in teams 2 and 3.
 */
@SpringBootTest
@ActiveProfiles("ut")
@Import(TestConfig.class)
@Transactional
class SlaPolicyServiceTest {

    private static final long TEAM_A = 1L;
    private static final long TEAM_B = 2L;
    private static final List<Rule> HIGH_IN_60_DAYS = List.of(new Rule(Finding.Severity.HIGH, 60, 10));

    private final Principal admin = () -> "admin";
    private final Principal user = () -> "user";
    private final Principal manager = () -> "manager";

    @Autowired
    private SlaPolicyService slaPolicyService;

    @Test
    void everyoneSeesTheGlobalSla() {
        List<Rule> global = slaPolicyService.policies(user).global();

        assertEquals(List.of(new Rule(Finding.Severity.CRITICAL, 15, 3), new Rule(Finding.Severity.HIGH, 30, 6),
                new Rule(Finding.Severity.MEDIUM, 90, 18), new Rule(Finding.Severity.LOW, 180, 36)), global);
    }

    @Test
    void teamManagerSetsTheSlaOfTheirTeamAndOnlyItsMembersSeeIt() {
        slaPolicyService.replaceForTeam(TEAM_B, HIGH_IN_60_DAYS, manager);

        assertEquals(List.of(new TeamRules(TEAM_B, "Team B", HIGH_IN_60_DAYS)), slaPolicyService.policies(manager).teams());
        assertTrue(slaPolicyService.policies(user).teams().isEmpty(), "The user is not in team B");
        assertEquals(1, slaPolicyService.policies(admin).teams().size());
    }

    @Test
    void noRulesBringTheTeamBackToTheGlobalSla() {
        slaPolicyService.replaceForTeam(TEAM_B, HIGH_IN_60_DAYS, manager);

        slaPolicyService.replaceForTeam(TEAM_B, List.of(), manager);

        assertTrue(slaPolicyService.policies(manager).teams().isEmpty());
    }

    @Test
    void teamOutsideTheScopeIsNotFound() {
        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> slaPolicyService.replaceForTeam(TEAM_A, HIGH_IN_60_DAYS, manager));

        assertEquals(HttpStatus.NOT_FOUND, error.getStatusCode());
    }

    @Test
    void regularUserCannotSetTheSlaOfTheirTeam() {
        assertThrows(UnauthorizedException.class, () -> slaPolicyService.replaceForTeam(TEAM_A, HIGH_IN_60_DAYS, user));
    }

    @Test
    void onlyAnAdministratorSetsTheGlobalSla() {
        assertThrows(UnauthorizedException.class, () -> slaPolicyService.replaceGlobal(HIGH_IN_60_DAYS, manager));

        slaPolicyService.replaceGlobal(HIGH_IN_60_DAYS, admin);

        assertEquals(HIGH_IN_60_DAYS, slaPolicyService.policies(user).global());
    }

    @Test
    void rulesHaveToMakeSense() {
        assertBadRequest(List.of(new Rule(Finding.Severity.HIGH, 30, 5), new Rule(Finding.Severity.HIGH, 60, 5)));
        assertBadRequest(List.of(new Rule(Finding.Severity.HIGH, 0, 0)));
        assertBadRequest(List.of(new Rule(Finding.Severity.HIGH, 30, 30)));
        assertBadRequest(List.of(new Rule(null, 30, 5)));
    }

    private void assertBadRequest(List<Rule> rules) {
        ResponseStatusException error = assertThrows(ResponseStatusException.class, () -> slaPolicyService.replaceGlobal(rules, admin));
        assertEquals(HttpStatus.BAD_REQUEST, error.getStatusCode());
    }
}
