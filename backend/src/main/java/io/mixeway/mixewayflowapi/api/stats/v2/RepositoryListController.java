package io.mixeway.mixewayflowapi.api.stats.v2;

import io.mixeway.mixewayflowapi.api.stats.scope.StatsScopeResolver;
import io.mixeway.mixewayflowapi.db.entity.Criticality;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.util.List;

/**
 * The repositories of the dashboard, limited like every statistic to what the user may see: ADMIN the whole
 * platform, everyone else the repositories of their teams. A team outside the scope is answered as not found.
 */
@RestController
@RequestMapping("/api/v2/repositories")
@RequiredArgsConstructor
public class RepositoryListController {

    private static final int MAX_PAGE_SIZE = 100;

    private final StatsScopeResolver statsScopeResolver;
    private final RepositoryListService repositoryListService;
    private final RepositoryFindingsService repositoryFindingsService;

    @GetMapping
    public RepositoryListService.RepositoryPage list(Principal principal,
                                                     @RequestParam(required = false) List<Long> teamIds,
                                                     @RequestParam(required = false) List<Long> ids,
                                                     @RequestParam(required = false) List<Criticality> criticalities,
                                                     @RequestParam(required = false) String search,
                                                     @RequestParam(required = false) List<RepositoryListService.Attention> attention,
                                                     @RequestParam(defaultValue = "RISK") RepositoryListService.Sort sort,
                                                     @RequestParam(defaultValue = "false") boolean ascending,
                                                     @RequestParam(defaultValue = "0") int page,
                                                     @RequestParam(defaultValue = "25") int size) {
        StatsFilter filter = new StatsFilter(null, null, null, teamIds, ids, null, null, null, null, null, null, criticalities);
        StatsQuery query = StatsQuery.of(statsScopeResolver.resolve(principal), filter);
        return repositoryListService.list(query, search, attention != null ? attention : List.of(), sort, ascending,
                Math.max(page, 0), Math.min(Math.max(size, 1), MAX_PAGE_SIZE));
    }

    /**
     * The findings of one branch of a repository, the highest priority first.
     *
     * @param branchId the branch; the default branch when left out
     */
    @GetMapping("/{id}/findings")
    public List<RepositoryFindingsService.RepositoryFinding> findings(Principal principal, @PathVariable long id,
                                                                      @RequestParam(required = false) Long branchId) {
        StatsFilter filter = new StatsFilter(null, null, null, null, List.of(id), null, null, null, null, null, null, null);
        StatsQuery query = StatsQuery.of(statsScopeResolver.resolve(principal), filter);
        return repositoryFindingsService.findings(query, id, branchId);
    }

    /** One finding of the repository with what the details panel shows: why it matters, where, what to do, history. */
    @GetMapping("/{id}/findings/{findingId}")
    public RepositoryFindingsService.FindingDetails finding(Principal principal, @PathVariable long id,
                                                            @PathVariable long findingId) {
        StatsFilter filter = new StatsFilter(null, null, null, null, List.of(id), null, null, null, null, null, null, null);
        StatsQuery query = StatsQuery.of(statsScopeResolver.resolve(principal), filter);
        return repositoryFindingsService.details(query, id, findingId);
    }
}
