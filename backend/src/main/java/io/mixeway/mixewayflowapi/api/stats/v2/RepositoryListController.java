package io.mixeway.mixewayflowapi.api.stats.v2;

import io.mixeway.mixewayflowapi.api.stats.scope.StatsScopeResolver;
import io.mixeway.mixewayflowapi.db.entity.Criticality;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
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
}
