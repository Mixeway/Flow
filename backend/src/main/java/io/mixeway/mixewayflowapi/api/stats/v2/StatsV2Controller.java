package io.mixeway.mixewayflowapi.api.stats.v2;

import io.mixeway.mixewayflowapi.api.stats.scope.StatsScopeResolver;
import io.mixeway.mixewayflowapi.api.stats.v2.StatsV2Dtos.*;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.util.List;

/**
 * Statistics of the findings the user may see: ADMIN the whole platform, everyone else the repositories of their
 * teams. Every endpoint takes the filters of {@link StatsFilter}; a team or repository outside the user's scope is
 * answered as not found. Unless the filter says otherwise only the default branch of each repository counts.
 */
@RestController
@RequestMapping("/api/v2/stats")
@RequiredArgsConstructor
public class StatsV2Controller {

    private static final int MAX_LIMIT = 500;
    private static final int MAX_PAGE_SIZE = 200;

    private final StatsScopeResolver statsScopeResolver;
    private final StatsMetricsService statsMetricsService;
    private final StatsTrendService statsTrendService;
    private final StatsBreakdownService statsBreakdownService;

    /** The teams and repositories the filters can choose from: exactly those the user may see. */
    @GetMapping("/filters")
    public FilterOptions filters(Principal principal) {
        return statsMetricsService.filterOptions(query(principal, StatsFilter.defaults()));
    }

    @GetMapping("/overview")
    public Overview overview(Principal principal, @ModelAttribute StatsFilter filter) {
        return statsMetricsService.overview(query(principal, filter));
    }

    @GetMapping("/trend")
    public Trend trend(Principal principal, @ModelAttribute StatsFilter filter,
                       @RequestParam(defaultValue = "BACKLOG") StatsTrendService.Metric metric,
                       @RequestParam(defaultValue = "SEVERITY") StatsTrendService.GroupBy groupBy) {
        return statsTrendService.trend(query(principal, filter), metric, groupBy);
    }

    @GetMapping("/aging")
    public Aging aging(Principal principal, @ModelAttribute StatsFilter filter,
                       @RequestParam(defaultValue = "20") int limit) {
        return statsMetricsService.aging(query(principal, filter), limit(limit));
    }

    @GetMapping("/remediation")
    public Remediation remediation(Principal principal, @ModelAttribute StatsFilter filter) {
        return statsMetricsService.remediation(query(principal, filter));
    }

    @GetMapping("/sla")
    public Sla sla(Principal principal, @ModelAttribute StatsFilter filter,
                   @RequestParam(defaultValue = "20") int limit) {
        return statsMetricsService.sla(query(principal, filter), limit(limit));
    }

    @GetMapping("/breakdown")
    public List<BreakdownRow> breakdown(Principal principal, @ModelAttribute StatsFilter filter,
                                        @RequestParam StatsBreakdownService.Dimension dimension,
                                        @RequestParam(defaultValue = "RISK") StatsBreakdownService.Sort sort,
                                        @RequestParam(defaultValue = "20") int limit) {
        return statsBreakdownService.breakdown(query(principal, filter), dimension, sort, limit(limit));
    }

    /** The findings a number of the statistics is made of, with the same filters as that number. */
    @GetMapping("/findings")
    public FindingsPage findings(Principal principal, @ModelAttribute StatsFilter filter,
                                 @RequestParam(defaultValue = "OPEN") StatsBreakdownService.FindingsMetric metric,
                                 @RequestParam(required = false) Long vulnerabilityId,
                                 @RequestParam(required = false) Long componentId,
                                 @RequestParam(defaultValue = "0") int page,
                                 @RequestParam(defaultValue = "50") int size) {
        return statsBreakdownService.findings(query(principal, filter), metric, vulnerabilityId, componentId,
                Math.max(page, 0), Math.min(Math.max(size, 1), MAX_PAGE_SIZE));
    }

    private StatsQuery query(Principal principal, StatsFilter filter) {
        return StatsQuery.of(statsScopeResolver.resolve(principal), filter != null ? filter : StatsFilter.defaults());
    }

    private static int limit(int limit) {
        return Math.min(Math.max(limit, 1), MAX_LIMIT);
    }
}
