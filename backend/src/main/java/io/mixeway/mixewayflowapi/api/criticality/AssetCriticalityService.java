package io.mixeway.mixewayflowapi.api.criticality;

import io.mixeway.mixewayflowapi.db.entity.CloudSubscription;
import io.mixeway.mixewayflowapi.db.entity.CodeRepo;
import io.mixeway.mixewayflowapi.db.entity.Criticality;
import io.mixeway.mixewayflowapi.db.entity.Team;
import io.mixeway.mixewayflowapi.db.repository.CloudSubscriptionRepository;
import io.mixeway.mixewayflowapi.db.repository.CodeRepoRepository;
import io.mixeway.mixewayflowapi.domain.user.FindUserService;
import io.mixeway.mixewayflowapi.exceptions.UnauthorizedException;
import io.mixeway.mixewayflowapi.utils.PermissionFactory;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.security.Principal;

/**
 * Sets how much a repository or cloud subscription matters to the business. A team manager decides it for the
 * assets of their teams, an administrator for any; an asset of a team the user cannot see is answered as not found.
 */
@Service
@RequiredArgsConstructor
@Log4j2
public class AssetCriticalityService {

    private final CodeRepoRepository codeRepoRepository;
    private final CloudSubscriptionRepository cloudSubscriptionRepository;
    private final PermissionFactory permissionFactory;
    private final FindUserService findUserService;

    @Transactional
    public void changeRepository(long repositoryId, Criticality criticality, Principal principal) {
        CodeRepo repo = codeRepoRepository.findById(repositoryId).orElseThrow(AssetCriticalityService::notFound);
        authorize(repo.getTeam(), principal);
        repo.changeCriticality(criticality);
        codeRepoRepository.save(repo);
        log.info("[Criticality] {} set repository {} to {}", principal.getName(), repo.getName(), repo.getCriticality());
    }

    @Transactional
    public void changeCloudSubscription(long subscriptionId, Criticality criticality, Principal principal) {
        CloudSubscription subscription = cloudSubscriptionRepository.findById(subscriptionId).orElseThrow(AssetCriticalityService::notFound);
        authorize(subscription.getTeam(), principal);
        subscription.changeCriticality(criticality);
        cloudSubscriptionRepository.save(subscription);
        log.info("[Criticality] {} set cloud subscription {} to {}", principal.getName(), subscription.getName(), subscription.getCriticality());
    }

    private void authorize(Team team, Principal principal) {
        if (permissionFactory.findById(team.getId(), principal).isEmpty()) {
            throw notFound();
        }
        String role = findUserService.findUser(principal.getName()).getHighestRole();
        if (!"ADMIN".equals(role) && !"TEAM_MANAGER".equals(role)) {
            throw new UnauthorizedException("Only a team manager sets the criticality");
        }
        permissionFactory.canUserManageTeam(team, principal);
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND);
    }
}
