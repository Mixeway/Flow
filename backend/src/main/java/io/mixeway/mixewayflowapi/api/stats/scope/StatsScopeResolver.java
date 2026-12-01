package io.mixeway.mixewayflowapi.api.stats.scope;

import io.mixeway.mixewayflowapi.db.entity.CodeRepo;
import io.mixeway.mixewayflowapi.db.entity.Team;
import io.mixeway.mixewayflowapi.db.entity.CloudSubscription;
import io.mixeway.mixewayflowapi.db.repository.CloudSubscriptionRepository;
import io.mixeway.mixewayflowapi.db.repository.CodeRepoRepository;
import io.mixeway.mixewayflowapi.domain.user.FindUserService;
import io.mixeway.mixewayflowapi.utils.PermissionFactory;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.security.Principal;
import java.util.List;

/**
 * Works out which statistics a user may see: ADMIN the whole platform, everyone else the teams they belong to
 * (for a TEAM_MANAGER the teams they manage) and the repositories and cloud subscriptions of those teams.
 */
@Component
@RequiredArgsConstructor
public class StatsScopeResolver {

    private final PermissionFactory permissionFactory;
    private final FindUserService findUserService;
    private final CodeRepoRepository codeRepoRepository;
    private final CloudSubscriptionRepository cloudSubscriptionRepository;

    public StatsAccessScope resolve(Principal principal) {
        boolean admin = "ADMIN".equals(findUserService.findUser(principal.getName()).getHighestRole());
        List<Team> teams = permissionFactory.findTeams(principal);
        List<CodeRepo> repos = teams.isEmpty() ? List.of() : codeRepoRepository.findByTeamIn(teams);
        List<CloudSubscription> subscriptions = teams.isEmpty() ? List.of() : cloudSubscriptionRepository.findByTeamIn(teams);
        return new StatsAccessScope(admin, teams, repos, subscriptions);
    }
}
