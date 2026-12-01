package io.mixeway.mixewayflowapi.api.stats.v2;

import io.mixeway.mixewayflowapi.api.stats.scope.StatsAccessScope;
import io.mixeway.mixewayflowapi.db.entity.CloudSubscription;
import io.mixeway.mixewayflowapi.db.entity.CodeRepo;
import io.mixeway.mixewayflowapi.db.entity.Team;
import io.mixeway.mixewayflowapi.domain.finding.FindingSql;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The filters of a request applied to what the user may see. Every statistic builds its SQL from the fragments
 * here, so the repositories and cloud subscriptions outside the user's scope never enter a query: not in totals,
 * rankings or drill-downs.
 *
 * <p>The findings counted belong either to repositories or to cloud subscriptions ({@link StatsFilter.AssetType}).
 * Either way the asset a finding belongs to is joined as {@code cr}, with its {@code id}, {@code name} and
 * {@code team_id}, so one query serves both. Queries over findings start with {@link #findingFrom()} and filter
 * with {@link #findingWhere()}; they may use the aliases {@code f} (finding), {@code cr} (repository or cloud
 * subscription), {@code t} (team), {@code v} (vulnerability) and {@code sla} (the finding's SLA). Queries over the
 * daily snapshot use {@link #snapshotFrom()} and {@link #snapshotWhere()} with {@code s}, {@code cr} and {@code t}.
 */
final class StatsQuery {

    static final long MAX_PERIOD_DAYS = 3 * 366;

    private final StatsFilter filter;
    private final boolean cloud;
    /** The repositories or subscriptions to count, or null when every one of the platform counts. */
    private final Set<Long> assetIds;
    private final List<CodeRepo> repos;
    private final List<CloudSubscription> subscriptions;
    private final List<Team> teams;
    private final LocalDateTime now;

    private StatsQuery(StatsFilter filter, Set<Long> assetIds, List<CodeRepo> repos, List<CloudSubscription> subscriptions,
                       List<Team> teams, LocalDateTime now) {
        this.filter = filter;
        this.cloud = filter.assetType() == StatsFilter.AssetType.CLOUD;
        this.assetIds = assetIds;
        this.repos = repos;
        this.subscriptions = subscriptions;
        this.teams = teams;
        this.now = now;
    }

    /**
     * @throws ResponseStatusException 404 when the filter names a team, repository or subscription outside the scope,
     *                                 answered exactly like one that does not exist; 400 when the filter does not
     *                                 make sense
     */
    static StatsQuery of(StatsAccessScope scope, StatsFilter filter) {
        if (filter.from().isAfter(filter.to())) {
            throw badRequest("The period starts after it ends");
        }
        if (ChronoUnit.DAYS.between(filter.from(), filter.to()) >= MAX_PERIOD_DAYS) {
            throw badRequest("The period is longer than three years");
        }
        boolean cloud = filter.assetType() == StatsFilter.AssetType.CLOUD;
        if (cloud && !filter.repoIds().isEmpty() || !cloud && !filter.subscriptionIds().isEmpty()) {
            throw badRequest("Repositories go with code findings, subscriptions with cloud findings");
        }
        List<Team> teams = scope.teams();
        List<CodeRepo> repos = scope.repos();
        List<CloudSubscription> subscriptions = scope.subscriptions();
        boolean restricted = !scope.wholePlatform();

        if (!filter.teamIds().isEmpty()) {
            Set<Long> visibleTeams = teams.stream().map(Team::getId).collect(Collectors.toSet());
            if (!visibleTeams.containsAll(filter.teamIds())) {
                throw notFound();
            }
            Set<Long> chosen = new HashSet<>(filter.teamIds());
            teams = teams.stream().filter(team -> chosen.contains(team.getId())).toList();
            repos = repos.stream().filter(repo -> chosen.contains(repo.getTeam().getId())).toList();
            subscriptions = subscriptions.stream().filter(subscription -> chosen.contains(subscription.getTeam().getId())).toList();
            restricted = true;
        }
        if (!filter.repoIds().isEmpty()) {
            if (!scope.repoIds().containsAll(filter.repoIds())) {
                throw notFound();
            }
            Set<Long> chosen = new HashSet<>(filter.repoIds());
            repos = repos.stream().filter(repo -> chosen.contains(repo.getId())).toList();
            Set<Long> teamsOfRepos = repos.stream().map(repo -> repo.getTeam().getId()).collect(Collectors.toSet());
            teams = teams.stream().filter(team -> teamsOfRepos.contains(team.getId())).toList();
            restricted = true;
        }
        if (!filter.subscriptionIds().isEmpty()) {
            if (!scope.subscriptionIds().containsAll(filter.subscriptionIds())) {
                throw notFound();
            }
            Set<Long> chosen = new HashSet<>(filter.subscriptionIds());
            subscriptions = subscriptions.stream().filter(subscription -> chosen.contains(subscription.getId())).toList();
            Set<Long> teamsOfSubscriptions = subscriptions.stream().map(subscription -> subscription.getTeam().getId()).collect(Collectors.toSet());
            teams = teams.stream().filter(team -> teamsOfSubscriptions.contains(team.getId())).toList();
            restricted = true;
        }
        Set<Long> assetIds = !restricted ? null : cloud
                ? subscriptions.stream().map(CloudSubscription::getId).collect(Collectors.toSet())
                : repos.stream().map(CodeRepo::getId).collect(Collectors.toSet());
        return new StatsQuery(filter, assetIds, repos, subscriptions, teams, LocalDateTime.now());
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND);
    }

    private static ResponseStatusException badRequest(String reason) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
    }

    StatsFilter filter() {
        return filter;
    }

    boolean cloud() {
        return cloud;
    }

    /** No repository or subscription is left to count: every statistic is empty. */
    boolean isEmpty() {
        return assetCount() == 0;
    }

    /** The repositories or cloud subscriptions counted. */
    int assetCount() {
        return cloud ? subscriptions.size() : repos.size();
    }

    List<CodeRepo> repos() {
        return repos.stream().sorted(Comparator.comparing(CodeRepo::getName)).toList();
    }

    List<CloudSubscription> subscriptions() {
        return subscriptions.stream().sorted(Comparator.comparing(CloudSubscription::getName)).toList();
    }

    List<Team> teams() {
        return teams.stream().sorted(Comparator.comparing(Team::getName)).toList();
    }

    LocalDateTime now() {
        return now;
    }

    /** First moment of the period. */
    LocalDateTime periodStart() {
        return filter.from().atStartOfDay();
    }

    /** First moment after the period. */
    LocalDateTime periodEnd() {
        return filter.to().plusDays(1).atStartOfDay();
    }

    /** The period of the same length right before this one. */
    LocalDate previousFrom() {
        return filter.from().minusDays(ChronoUnit.DAYS.between(filter.from(), filter.to()) + 1);
    }

    LocalDate previousTo() {
        return filter.from().minusDays(1);
    }

    /** Only the default branch of each repository counts. */
    boolean defaultBranchOnly() {
        return !cloud && filter.branch() == StatsFilter.BranchScope.DEFAULT;
    }

    /** The daily snapshot holds what this query counts: cloud findings, or code findings of default branches. */
    boolean snapshotAvailable() {
        return cloud || defaultBranchOnly();
    }

    /** Findings with their repository or subscription, team, vulnerability and SLA. */
    String findingFrom() {
        return "FROM finding f " + findingJoins();
    }

    /** The joins of {@link #findingFrom()} for a query that reaches the finding {@code f} another way. */
    String findingJoins() {
        String asset = cloud
                ? "JOIN cloud_subscription cr ON cr.id = f.cloud_subscription_id"
                : "JOIN coderepo cr ON cr.id = f.coderepo_id";
        return asset + """

            JOIN team t ON t.id = cr.team_id
            JOIN vulnerability v ON v.id = f.vulnerability_id
            """ + FindingSql.slaJoin("cr.team_id", "cr.criticality");
    }

    String findingWhere() {
        return findingWhere(false);
    }

    /** {@link #findingWhere()}, counting the findings of every branch whatever the filter says. */
    String findingWhereOnEveryBranch() {
        return findingWhere(true);
    }

    private String findingWhere(boolean everyBranch) {
        String assetColumn = cloud ? "f.cloud_subscription_id" : "f.coderepo_id";
        List<String> conditions = new ArrayList<>();
        conditions.add(assetColumn + " IS NOT NULL");
        if (assetIds != null) {
            conditions.add(assetColumn + " IN (:assetIds)");
        }
        if (defaultBranchOnly() && !everyBranch) {
            conditions.add("f.coderepo_branch_id = cr.default_branch_id");
        }
        if (!filter.criticalities().isEmpty()) {
            conditions.add("cr.criticality IN (:criticalities)");
        }
        if (!filter.sources().isEmpty()) {
            conditions.add("f.source IN (:sources)");
        }
        if (!filter.severities().isEmpty()) {
            conditions.add("f.severity IN (:severities)");
        }
        if (filter.exploitableOnly()) {
            conditions.add(FindingSql.EXPLOITABLE);
        }
        return "WHERE " + String.join(" AND ", conditions);
    }

    /** Limits a query over another table to the repositories in scope; {@code column} holds the repository id. */
    String repoRestriction(String column) {
        return assetIds == null ? "TRUE" : column + " IN (:assetIds)";
    }

    /** Snapshot rows with their repository or subscription, and team. */
    String snapshotFrom() {
        String asset = cloud
                ? "JOIN cloud_subscription cr ON cr.id = s.cloud_subscription_id"
                : "JOIN coderepo cr ON cr.id = s.coderepo_id";
        return "FROM finding_daily_snapshot s " + asset + " JOIN team t ON t.id = cr.team_id ";
    }

    String snapshotWhere() {
        String assetColumn = cloud ? "s.cloud_subscription_id" : "s.coderepo_id";
        List<String> conditions = new ArrayList<>();
        conditions.add(assetColumn + " IS NOT NULL");
        if (assetIds != null) {
            conditions.add(assetColumn + " IN (:assetIds)");
        }
        if (!filter.criticalities().isEmpty()) {
            conditions.add("cr.criticality IN (:criticalities)");
        }
        if (!filter.sources().isEmpty()) {
            conditions.add("s.source IN (:sources)");
        }
        if (!filter.severities().isEmpty()) {
            conditions.add("s.severity IN (:severities)");
        }
        return "WHERE " + String.join(" AND ", conditions);
    }

    /** Snapshot rows of the kind of asset counted, for the latest-snapshot lookups. */
    String snapshotAssetColumn() {
        return cloud ? "cloud_subscription_id" : "coderepo_id";
    }

    /** The snapshot column holding the findings this query counts. */
    String snapshotOpenColumn() {
        return filter.exploitableOnly() ? "s.exploitable_open" : "s.open_count";
    }

    /**
     * Parameters of every fragment: {@code assetIds}, {@code sources}, {@code severities}, {@code now}, the period
     * as {@code periodStart}/{@code periodEnd} and {@code fromDate}/{@code toDate}.
     */
    MapSqlParameterSource params() {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("sources", filter.sources().stream().map(Enum::name).toList())
                .addValue("severities", filter.severities().stream().map(Enum::name).toList())
                .addValue("criticalities", filter.criticalities().stream().map(Enum::name).toList())
                .addValue("now", now)
                .addValue("periodStart", periodStart())
                .addValue("periodEnd", periodEnd())
                .addValue("fromDate", filter.from())
                .addValue("toDate", filter.to());
        if (assetIds != null) {
            params.addValue("assetIds", assetIds);
        }
        return params;
    }
}
