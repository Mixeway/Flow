package io.mixeway.mixewayflowapi.api.stats.v2;

import io.mixeway.mixewayflowapi.api.stats.scope.StatsScopeResolver;
import io.mixeway.mixewayflowapi.api.stats.v2.RepositoryFindingsService.FindingDetails;
import io.mixeway.mixewayflowapi.api.stats.v2.RepositoryFindingsService.RepositoryFinding;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.util.List;

/**
 * The findings of one team's repositories, the same shape as a repository's findings list: default branch only,
 * the highest priority first. A team outside what the user may see is answered as not found. Cloud findings of the
 * team's subscriptions are on the subscription, not here, so these numbers match the team's row on the dashboard.
 */
@RestController
@RequestMapping("/api/v2/teams")
@RequiredArgsConstructor
public class TeamFindingsController {

    private final StatsScopeResolver statsScopeResolver;
    private final RepositoryFindingsService repositoryFindingsService;

    @GetMapping("/{id}/findings")
    public List<RepositoryFinding> findings(Principal principal, @PathVariable long id) {
        return repositoryFindingsService.findings(query(principal, id));
    }

    @GetMapping("/{id}/findings/{findingId}")
    public FindingDetails finding(Principal principal, @PathVariable long id, @PathVariable long findingId) {
        return repositoryFindingsService.details(query(principal, id), findingId);
    }

    private StatsQuery query(Principal principal, long teamId) {
        StatsFilter filter = new StatsFilter(null, null, null, List.of(teamId), null, null, null, null, null,
                StatsFilter.AssetType.CODE, null, null);
        return StatsQuery.of(statsScopeResolver.resolve(principal), filter);
    }
}
