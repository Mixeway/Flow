package io.mixeway.mixewayflowapi.api.stats.scope;

import io.mixeway.mixewayflowapi.db.entity.CodeRepo;
import io.mixeway.mixewayflowapi.db.entity.Team;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The teams and repositories whose statistics a user may see. Every statistic is computed from
 * these repositories and nothing else, so totals, rankings and drill-downs cannot reach beyond them.
 */
public final class StatsAccessScope {

    private final boolean wholePlatform;
    private final List<Team> teams;
    private final List<CodeRepo> repos;

    StatsAccessScope(boolean wholePlatform, List<Team> teams, List<CodeRepo> repos) {
        this.wholePlatform = wholePlatform;
        this.teams = List.copyOf(teams);
        this.repos = List.copyOf(repos);
    }

    StatsAccessScope(List<Team> teams, List<CodeRepo> repos) {
        this(false, teams, repos);
    }

    /** True for ADMIN: the scope holds every team and repository, so queries need not list them. */
    public boolean wholePlatform() {
        return wholePlatform;
    }

    public List<Team> teams() {
        return teams;
    }

    public List<CodeRepo> repos() {
        return repos;
    }

    public Set<Long> repoIds() {
        return repos.stream().map(CodeRepo::getId).collect(Collectors.toSet());
    }

    /**
     * The part of this scope that belongs to the requested team. No team requested keeps the whole scope.
     * A team outside the scope gives nothing, so it can be answered exactly like a team that does not exist.
     */
    public Optional<StatsAccessScope> narrowToTeam(Long teamId) {
        if (teamId == null) {
            return Optional.of(this);
        }
        return teams.stream()
                .filter(team -> team.getId() == teamId)
                .findFirst()
                .map(team -> new StatsAccessScope(
                        false,
                        List.of(team),
                        repos.stream().filter(repo -> repo.getTeam().getId() == teamId).toList()));
    }
}
