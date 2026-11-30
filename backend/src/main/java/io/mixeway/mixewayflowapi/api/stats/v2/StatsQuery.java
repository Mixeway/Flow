package io.mixeway.mixewayflowapi.api.stats.v2;

import io.mixeway.mixewayflowapi.api.stats.scope.StatsAccessScope;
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
 * here, so the repositories outside the user's scope never enter a query: not in totals, rankings or drill-downs.
 *
 * <p>Queries over findings start with {@link #findingFrom()} and filter with {@link #findingWhere()}; they
 * may use the aliases {@code f} (finding), {@code cr} (repository), {@code t} (team), {@code v}
 * (vulnerability) and {@code sla} (the finding's SLA). Queries over the daily snapshot use
 * {@link #snapshotFrom()} and {@link #snapshotWhere()} with {@code s}, {@code cr} and {@code t}.
 */
final class StatsQuery {

    static final long MAX_PERIOD_DAYS = 3 * 366;

    private final StatsFilter filter;
    /** The repositories to count, or null when every repository of the platform counts. */
    private final Set<Long> repoIds;
    private final List<CodeRepo> repos;
    private final List<Team> teams;
    private final LocalDateTime now;

    private StatsQuery(StatsFilter filter, Set<Long> repoIds, List<CodeRepo> repos, List<Team> teams, LocalDateTime now) {
        this.filter = filter;
        this.repoIds = repoIds;
        this.repos = repos;
        this.teams = teams;
        this.now = now;
    }

    /**
     * @throws ResponseStatusException 404 when the filter names a team or repository outside the scope, answered
     *                                 exactly like one that does not exist; 400 when the period is not valid
     */
    static StatsQuery of(StatsAccessScope scope, StatsFilter filter) {
        if (filter.from().isAfter(filter.to())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The period starts after it ends");
        }
        if (ChronoUnit.DAYS.between(filter.from(), filter.to()) >= MAX_PERIOD_DAYS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The period is longer than three years");
        }
        List<Team> teams = scope.teams();
        List<CodeRepo> repos = scope.repos();
        boolean restricted = !scope.wholePlatform();

        if (!filter.teamIds().isEmpty()) {
            Set<Long> visibleTeams = teams.stream().map(Team::getId).collect(Collectors.toSet());
            if (!visibleTeams.containsAll(filter.teamIds())) {
                throw notFound();
            }
            Set<Long> chosen = new HashSet<>(filter.teamIds());
            teams = teams.stream().filter(team -> chosen.contains(team.getId())).toList();
            repos = repos.stream().filter(repo -> chosen.contains(repo.getTeam().getId())).toList();
            restricted = true;
        }
        if (!filter.repoIds().isEmpty()) {
            Set<Long> visibleRepos = scope.repoIds();
            if (!visibleRepos.containsAll(filter.repoIds())) {
                throw notFound();
            }
            Set<Long> chosen = new HashSet<>(filter.repoIds());
            repos = repos.stream().filter(repo -> chosen.contains(repo.getId())).toList();
            Set<Long> teamsOfRepos = repos.stream().map(repo -> repo.getTeam().getId()).collect(Collectors.toSet());
            teams = teams.stream().filter(team -> teamsOfRepos.contains(team.getId())).toList();
            restricted = true;
        }
        Set<Long> repoIds = restricted ? repos.stream().map(CodeRepo::getId).collect(Collectors.toSet()) : null;
        return new StatsQuery(filter, repoIds, repos, teams, LocalDateTime.now());
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND);
    }

    StatsFilter filter() {
        return filter;
    }

    /** No repository is left to count: every statistic is empty. */
    boolean isEmpty() {
        return repos.isEmpty();
    }

    List<CodeRepo> repos() {
        return repos.stream().sorted(Comparator.comparing(CodeRepo::getName)).toList();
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

    boolean defaultBranchOnly() {
        return filter.branch() == StatsFilter.BranchScope.DEFAULT;
    }

    /** Findings with their repository, team, vulnerability and SLA. */
    String findingFrom() {
        return "FROM finding f " + findingJoins();
    }

    /** The joins of {@link #findingFrom()} for a query that reaches the finding {@code f} another way. */
    String findingJoins() {
        return """
            JOIN coderepo cr ON cr.id = f.coderepo_id
            JOIN team t ON t.id = cr.team_id
            JOIN vulnerability v ON v.id = f.vulnerability_id
            """ + FindingSql.slaJoin("cr.team_id");
    }

    String findingWhere() {
        List<String> conditions = new ArrayList<>();
        conditions.add("f.coderepo_id IS NOT NULL");
        if (repoIds != null) {
            conditions.add("f.coderepo_id IN (:repoIds)");
        }
        if (defaultBranchOnly()) {
            conditions.add("f.coderepo_branch_id = cr.default_branch_id");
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

    /** Snapshot rows of repositories with their repository and team. The snapshot holds default branches only. */
    String snapshotFrom() {
        return """
            FROM finding_daily_snapshot s
            JOIN coderepo cr ON cr.id = s.coderepo_id
            JOIN team t ON t.id = cr.team_id
            """;
    }

    String snapshotWhere() {
        List<String> conditions = new ArrayList<>();
        conditions.add("s.coderepo_id IS NOT NULL");
        if (repoIds != null) {
            conditions.add("s.coderepo_id IN (:repoIds)");
        }
        if (!filter.sources().isEmpty()) {
            conditions.add("s.source IN (:sources)");
        }
        if (!filter.severities().isEmpty()) {
            conditions.add("s.severity IN (:severities)");
        }
        return "WHERE " + String.join(" AND ", conditions);
    }

    /** The snapshot column holding the findings this query counts. */
    String snapshotOpenColumn() {
        return filter.exploitableOnly() ? "s.exploitable_open" : "s.open_count";
    }

    /**
     * Parameters of every fragment: {@code repoIds}, {@code sources}, {@code severities}, {@code now}, the period
     * as {@code periodStart}/{@code periodEnd} and {@code fromDate}/{@code toDate}.
     */
    MapSqlParameterSource params() {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("sources", filter.sources().stream().map(Enum::name).toList())
                .addValue("severities", filter.severities().stream().map(Enum::name).toList())
                .addValue("now", now)
                .addValue("periodStart", periodStart())
                .addValue("periodEnd", periodEnd())
                .addValue("fromDate", filter.from())
                .addValue("toDate", filter.to());
        if (repoIds != null) {
            params.addValue("repoIds", repoIds);
        }
        return params;
    }
}
