package io.mixeway.mixewayflowapi.api.stats.v2;

import io.mixeway.mixewayflowapi.api.stats.scope.StatsScopeResolver;
import io.mixeway.mixewayflowapi.api.stats.v2.StatsV2Dtos.*;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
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
    private static final int MAX_EXPORT_ROWS = 10_000;

    private final StatsScopeResolver statsScopeResolver;
    private final StatsMetricsService statsMetricsService;
    private final StatsTrendService statsTrendService;
    private final StatsBreakdownService statsBreakdownService;
    private final StatsCoverageService statsCoverageService;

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
                                 @RequestParam(required = false) Integer cweId,
                                 @RequestParam(required = false) String owaspCategory,
                                 @RequestParam(defaultValue = "0") int page,
                                 @RequestParam(defaultValue = "50") int size) {
        return statsBreakdownService.findings(query(principal, filter), metric,
                narrowing(vulnerabilityId, componentId, cweId, owaspCategory),
                Math.max(page, 0), Math.min(Math.max(size, 1), MAX_PAGE_SIZE));
    }

    /** The same findings as {@code /findings}, every page at once (up to 10,000), as CSV. */
    @GetMapping(value = "/findings.csv", produces = "text/csv")
    public ResponseEntity<String> findingsCsv(Principal principal, @ModelAttribute StatsFilter filter,
                                              @RequestParam(defaultValue = "OPEN") StatsBreakdownService.FindingsMetric metric,
                                              @RequestParam(required = false) Long vulnerabilityId,
                                              @RequestParam(required = false) Long componentId,
                                              @RequestParam(required = false) Integer cweId,
                                              @RequestParam(required = false) String owaspCategory) {
        List<FindingRow> rows = statsBreakdownService.allFindings(query(principal, filter), metric,
                narrowing(vulnerabilityId, componentId, cweId, owaspCategory), MAX_EXPORT_ROWS);
        return csv(StatsCsv.findings(rows), "findings-" + metric.name().toLowerCase() + ".csv");
    }

    /** A ranking of {@code /breakdown}, up to 500 rows, as CSV. */
    @GetMapping(value = "/breakdown.csv", produces = "text/csv")
    public ResponseEntity<String> breakdownCsv(Principal principal, @ModelAttribute StatsFilter filter,
                                               @RequestParam StatsBreakdownService.Dimension dimension,
                                               @RequestParam(defaultValue = "RISK") StatsBreakdownService.Sort sort) {
        List<BreakdownRow> rows = statsBreakdownService.breakdown(query(principal, filter), dimension, sort, MAX_LIMIT);
        return csv(StatsCsv.breakdown(rows), dimension.name().toLowerCase() + "-ranking.csv");
    }

    /** Whether the scanners run on the repositories in scope; source and severity filters do not apply. */
    @GetMapping("/coverage")
    public Coverage coverage(Principal principal, @ModelAttribute StatsFilter filter,
                             @RequestParam(defaultValue = "20") int limit) {
        return statsCoverageService.coverage(query(principal, filter), limit(limit));
    }

    /**
     * Findings first found on feature branches in the period, and how many were fixed before they reached the
     * default branch. Counts every branch whatever the branch filter says.
     */
    @GetMapping("/shift-left")
    public ShiftLeft shiftLeft(Principal principal, @ModelAttribute StatsFilter filter) {
        return statsCoverageService.shiftLeft(query(principal, filter));
    }

    /** What the AI verification made of the findings first found in the period. */
    @GetMapping("/ai-triage")
    public AiTriage aiTriage(Principal principal, @ModelAttribute StatsFilter filter) {
        return statsCoverageService.aiTriage(query(principal, filter));
    }

    private static StatsBreakdownService.FindingsNarrowing narrowing(Long vulnerabilityId, Long componentId,
                                                                     Integer cweId, String owaspCategory) {
        if (owaspCategory != null && !owaspCategory.matches("A(0[1-9]|10)|" + StatsBreakdownService.NOT_MAPPED)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown OWASP Top 10 category");
        }
        return new StatsBreakdownService.FindingsNarrowing(vulnerabilityId, componentId, cweId, owaspCategory);
    }

    private static ResponseEntity<String> csv(String body, String fileName) {
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(fileName).build().toString())
                .body(body);
    }

    private StatsQuery query(Principal principal, StatsFilter filter) {
        return StatsQuery.of(statsScopeResolver.resolve(principal), filter != null ? filter : StatsFilter.defaults());
    }

    private static int limit(int limit) {
        return Math.min(Math.max(limit, 1), MAX_LIMIT);
    }
}
