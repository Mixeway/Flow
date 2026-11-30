package io.mixeway.mixewayflowapi.api.stats.scope;

import io.mixeway.mixewayflowapi.db.entity.CodeRepo;
import io.mixeway.mixewayflowapi.db.entity.Team;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class StatsAccessScopeTest {

    private final Team teamA = team(1L);
    private final Team teamB = team(2L);
    private final CodeRepo repoA1 = repo(10L, teamA);
    private final CodeRepo repoA2 = repo(11L, teamA);
    private final CodeRepo repoB1 = repo(20L, teamB);
    private final StatsAccessScope scope = new StatsAccessScope(List.of(teamA, teamB), List.of(repoA1, repoA2, repoB1));

    @Test
    void noTeamRequestedKeepsTheWholeScope() {
        assertEquals(Optional.of(scope), scope.narrowToTeam(null));
    }

    @Test
    void teamInScopeKeepsOnlyThatTeamAndItsRepositories() {
        StatsAccessScope narrowed = scope.narrowToTeam(1L).orElseThrow();

        assertEquals(List.of(teamA), narrowed.teams());
        assertEquals(Set.of(10L, 11L), narrowed.repoIds());
    }

    @Test
    void teamOutsideScopeGivesNothing() {
        assertTrue(scope.narrowToTeam(3L).isEmpty());
    }

    @Test
    void scopeWithoutTeamsHasNoRepositories() {
        StatsAccessScope empty = new StatsAccessScope(List.of(), List.of());

        assertTrue(empty.repoIds().isEmpty());
        assertTrue(empty.narrowToTeam(1L).isEmpty());
    }

    private static Team team(long id) {
        Team team = mock(Team.class);
        when(team.getId()).thenReturn(id);
        return team;
    }

    private static CodeRepo repo(long id, Team team) {
        CodeRepo repo = mock(CodeRepo.class);
        when(repo.getId()).thenReturn(id);
        when(repo.getTeam()).thenReturn(team);
        return repo;
    }
}
