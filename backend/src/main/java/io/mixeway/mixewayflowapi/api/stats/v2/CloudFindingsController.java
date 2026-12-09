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
 * The findings of one cloud subscription, scanner findings and issues together, in the same shape as a repository's
 * findings list. A subscription outside what the user may see is answered as not found.
 */
@RestController
@RequestMapping("/api/v2/cloud-subscriptions")
@RequiredArgsConstructor
public class CloudFindingsController {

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

    private StatsQuery query(Principal principal, long subscriptionId) {
        StatsFilter filter = new StatsFilter(null, null, null, null, null, null, null, null, null,
                StatsFilter.AssetType.CLOUD, List.of(subscriptionId), null);
        return StatsQuery.of(statsScopeResolver.resolve(principal), filter);
    }
}
