package io.mixeway.mixewayflowapi.api.stats.scope;

import io.mixeway.mixewayflowapi.db.entity.CloudSubscription;
import io.mixeway.mixewayflowapi.db.entity.CodeRepo;
import io.mixeway.mixewayflowapi.db.entity.Team;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The teams, repositories and cloud subscriptions whose statistics a user may see. Every statistic is computed from
 * these repositories and nothing else, so totals, rankings and drill-downs cannot reach beyond them.
 */
public final class StatsAccessScope {

    private final boolean wholePlatform;
    private final List<Team> teams;
    private final List<CodeRepo> repos;
    private final List<CloudSubscription> subscriptions;

    StatsAccessScope(boolean wholePlatform, List<Team> teams, List<CodeRepo> repos, List<CloudSubscription> subscriptions) {
        this.wholePlatform = wholePlatform;
        this.teams = List.copyOf(teams);
        this.repos = List.copyOf(repos);
        this.subscriptions = List.copyOf(subscriptions);
    }

    StatsAccessScope(List<Team> teams, List<CodeRepo> repos) {
        this(false, teams, repos, List.of());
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

    /** The cloud subscriptions of the teams in scope. */
    public List<CloudSubscription> subscriptions() {
        return subscriptions;
    }

    public Set<Long> subscriptionIds() {
        return subscriptions.stream().map(CloudSubscription::getId).collect(Collectors.toSet());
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
                        repos.stream().filter(repo -> repo.getTeam().getId() == teamId).toList(),
                        subscriptions.stream().filter(subscription -> subscription.getTeam().getId() == teamId).toList()));
    }
}
