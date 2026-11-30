package io.mixeway.mixewayflowapi.api.stats;

import io.mixeway.mixewayflowapi.api.stats.dto.TopRepoFindingsDto;
import io.mixeway.mixewayflowapi.api.stats.dto.TopVulnerabilityDto;
import io.mixeway.mixewayflowapi.api.stats.scope.StatsAccessScope;
import io.mixeway.mixewayflowapi.api.stats.scope.StatsScopeResolver;
import io.mixeway.mixewayflowapi.db.entity.CodeRepo;
import io.mixeway.mixewayflowapi.db.entity.CodeRepoFindingStats;
import io.mixeway.mixewayflowapi.db.entity.Team;
import io.mixeway.mixewayflowapi.db.repository.CodeRepoFindingStatsRepository;
import io.mixeway.mixewayflowapi.db.repository.FindingRepository;
import io.mixeway.mixewayflowapi.db.repository.ScanInfoRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Statistics of the Statistics page. Every endpoint works on the caller's {@link StatsAccessScope}, narrowed
 * to one team when {@code teamId} is given; a team outside the scope is answered as not found.
 * Snapshot based numbers and the rankings both count the default branch of each repository.
 */
@RestController
@RequestMapping("/api/v1/stats")
@RequiredArgsConstructor
@Log4j2
public class StatsController {

    private final CodeRepoFindingStatsRepository codeRepoFindingStatsRepository;
    private final StatsScopeResolver statsScopeResolver;
    private final ScanInfoRepository scanInfoRepository;
    private final FindingRepository findingRepository;

    /**
     * Returns vulnerability trend data over time for repositories the user has access to
     */
    @GetMapping("/trend")
    public ResponseEntity<?> getVulnerabilityTrend(Principal principal,
                                                   @RequestParam(required = false) Long teamId,
                                                   @RequestParam(required = false) Integer days) {
        Optional<StatsAccessScope> scope = scope(principal, teamId);
        if (scope.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        int daysToFetch = days != null ? days : 30;
        LocalDateTime startDate = LocalDateTime.now().minusDays(daysToFetch);

        Set<Long> repoIds = scope.get().repoIds();
        List<CodeRepoFindingStats> allStats = repoIds.isEmpty()
                ? List.of()
                : codeRepoFindingStatsRepository.findByCodeRepoIdsInsertedAfter(repoIds, startDate);

        // Group stats by date and aggregate the counts
        Map<String, Map<String, Integer>> trendData = new LinkedHashMap<>();
        for (CodeRepoFindingStats stat : allStats) {
            String dateKey = stat.getDateInserted().toLocalDate().toString();
            Map<String, Integer> dailyData = trendData.computeIfAbsent(dateKey, key -> new HashMap<>());

            updateCount(dailyData, "sastCritical", stat.getSastCritical());
            updateCount(dailyData, "sastHigh", stat.getSastHigh());
            updateCount(dailyData, "sastMedium", stat.getSastMedium());
            updateCount(dailyData, "sastRest", stat.getSastRest());

            updateCount(dailyData, "scaCritical", stat.getScaCritical());
            updateCount(dailyData, "scaHigh", stat.getScaHigh());
            updateCount(dailyData, "scaMedium", stat.getScaMedium());
            updateCount(dailyData, "scaRest", stat.getScaRest());

            updateCount(dailyData, "iacCritical", stat.getIacCritical());
            updateCount(dailyData, "iacHigh", stat.getIacHigh());
            updateCount(dailyData, "iacMedium", stat.getIacMedium());
            updateCount(dailyData, "iacRest", stat.getIacRest());

            updateCount(dailyData, "secretsCritical", stat.getSecretsCritical());
            updateCount(dailyData, "secretsHigh", stat.getSecretsHigh());
            updateCount(dailyData, "secretsMedium", stat.getSecretsMedium());
            updateCount(dailyData, "secretsRest", stat.getSecretsRest());

            updateCount(dailyData, "gitlabCritical", stat.getGitlabCritical());
            updateCount(dailyData, "gitlabHigh", stat.getGitlabHigh());
            updateCount(dailyData, "gitlabMedium", stat.getGitlabMedium());
            updateCount(dailyData, "gitlabRest", stat.getGitlabRest());

            updateCount(dailyData, "dastCritical", stat.getDastCritical());
            updateCount(dailyData, "dastHigh", stat.getDastHigh());
            updateCount(dailyData, "dastMedium", stat.getDastMedium());
            updateCount(dailyData, "dastRest", stat.getDastRest());

            updateCount(dailyData, "openFindings", stat.getOpenedFindings());
            updateCount(dailyData, "removedFindings", stat.getRemovedFindings());
            updateCount(dailyData, "reviewedFindings", stat.getReviewedFindings());
        }

        List<Map<String, Object>> result = new ArrayList<>();
        for (Map.Entry<String, Map<String, Integer>> entry : trendData.entrySet()) {
            Map<String, Object> item = new HashMap<>(entry.getValue());
            item.put("date", entry.getKey());
            result.add(item);
        }
        return ResponseEntity.ok(result);
    }

    /**
     * Returns summary statistics for repositories the user has access to
     */
    @GetMapping("/summary")
    public ResponseEntity<?> getVulnerabilitySummary(Principal principal,
                                                     @RequestParam(required = false) Long teamId) {
        Optional<StatsAccessScope> scope = scope(principal, teamId);
        if (scope.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        Collection<CodeRepoFindingStats> latestStats = latestStatsByRepo(scope.get()).values();

        int criticalTotal = 0;
        int highTotal = 0;
        int mediumTotal = 0;
        int lowTotal = 0;
        int sastTotal = 0;
        int scaTotal = 0;
        int iacTotal = 0;
        int secretsTotal = 0;
        int gitlabTotal = 0;
        int dastTotal = 0;
        int openTotal = 0;
        int removedTotal = 0;
        int reviewedTotal = 0;
        int totalAvgFixTime = 0;
        int reposWithFixTimeData = 0;

        for (CodeRepoFindingStats stat : latestStats) {
            criticalTotal += critical(stat);
            highTotal += high(stat);
            mediumTotal += medium(stat);
            lowTotal += low(stat);

            sastTotal += stat.getSastCritical() + stat.getSastHigh() + stat.getSastMedium() + stat.getSastRest();
            scaTotal += stat.getScaCritical() + stat.getScaHigh() + stat.getScaMedium() + stat.getScaRest();
            iacTotal += stat.getIacCritical() + stat.getIacHigh() + stat.getIacMedium() + stat.getIacRest();
            secretsTotal += stat.getSecretsCritical() + stat.getSecretsHigh() + stat.getSecretsMedium() + stat.getSecretsRest();
            gitlabTotal += stat.getGitlabCritical() + stat.getGitlabHigh() + stat.getGitlabMedium() + stat.getGitlabRest();
            dastTotal += stat.getDastCritical() + stat.getDastHigh() + stat.getDastMedium() + stat.getDastRest();

            openTotal += stat.getOpenedFindings();
            removedTotal += stat.getRemovedFindings();
            reviewedTotal += stat.getReviewedFindings();

            if (stat.getAverageFixTime() > 0) {
                totalAvgFixTime += stat.getAverageFixTime();
                reposWithFixTimeData++;
            }
        }

        Map<String, Object> summary = new HashMap<>();
        summary.put("totalRepos", scope.get().repos().size());

        summary.put("criticalTotal", criticalTotal);
        summary.put("highTotal", highTotal);
        summary.put("mediumTotal", mediumTotal);
        summary.put("lowTotal", lowTotal);

        summary.put("sastTotal", sastTotal);
        summary.put("scaTotal", scaTotal);
        summary.put("iacTotal", iacTotal);
        summary.put("secretsTotal", secretsTotal);
        summary.put("gitlabTotal", gitlabTotal);
        summary.put("dastTotal", dastTotal);

        summary.put("openTotal", openTotal);
        summary.put("removedTotal", removedTotal);
        summary.put("reviewedTotal", reviewedTotal);

        int avgFixTime = reposWithFixTimeData > 0 ? totalAvgFixTime / reposWithFixTimeData : 0;
        summary.put("averageFixTime", avgFixTime);

        return ResponseEntity.ok(summary);
    }

    /**
     * Returns repositories with the most vulnerabilities that the user has access to
     */
    @GetMapping("/top-repos")
    public ResponseEntity<?> getTopVulnerableRepos(Principal principal,
                                                   @RequestParam(required = false) Long teamId,
                                                   @RequestParam(required = false) Integer limit) {
        Optional<StatsAccessScope> scope = scope(principal, teamId);
        if (scope.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        int resultsLimit = limit != null ? limit : 10;
        Map<Long, CodeRepoFindingStats> latestStats = latestStatsByRepo(scope.get());

        List<Map<String, Object>> repoStats = new ArrayList<>();
        for (CodeRepo repo : scope.get().repos()) {
            CodeRepoFindingStats stat = latestStats.get(repo.getId());
            if (stat == null) {
                continue;
            }
            Map<String, Object> repoData = new HashMap<>();
            repoData.put("repoId", repo.getId());
            repoData.put("repoName", repo.getName());
            repoData.put("teamName", repo.getTeam().getName());
            repoData.put("criticalCount", critical(stat));
            repoData.put("highCount", high(stat));
            repoData.put("totalVulnerabilities", stat.getOpenedFindings());
            repoData.put("averageFixTime", stat.getAverageFixTime());
            repoStats.add(repoData);
        }

        repoStats.sort((a, b) -> Integer.compare((Integer) b.get("totalVulnerabilities"), (Integer) a.get("totalVulnerabilities")));
        return ResponseEntity.ok(repoStats.stream().limit(resultsLimit).collect(Collectors.toList()));
    }

    /**
     * Returns vulnerability statistics grouped by team for teams the user has access to
     */
    @GetMapping("/teams-summary")
    public ResponseEntity<?> getTeamsSummary(Principal principal,
                                             @RequestParam(required = false) Long teamId) {
        Optional<StatsAccessScope> scope = scope(principal, teamId);
        if (scope.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        Map<Long, CodeRepoFindingStats> latestStats = latestStatsByRepo(scope.get());
        Map<Long, List<CodeRepo>> reposByTeam = scope.get().repos().stream()
                .collect(Collectors.groupingBy(repo -> repo.getTeam().getId()));

        List<Map<String, Object>> teamStats = new ArrayList<>();
        for (Team team : scope.get().teams()) {
            List<CodeRepo> teamRepos = reposByTeam.getOrDefault(team.getId(), List.of());

            int criticalTotal = 0;
            int highTotal = 0;
            int totalVulns = 0;
            int fixedVulns = 0;
            for (CodeRepo repo : teamRepos) {
                CodeRepoFindingStats stat = latestStats.get(repo.getId());
                if (stat != null) {
                    criticalTotal += critical(stat);
                    highTotal += high(stat);
                    totalVulns += stat.getOpenedFindings();
                    fixedVulns += stat.getRemovedFindings();
                }
            }

            Map<String, Object> teamData = new HashMap<>();
            teamData.put("teamId", team.getId());
            teamData.put("teamName", team.getName());
            teamData.put("repoCount", teamRepos.size());
            teamData.put("criticalCount", criticalTotal);
            teamData.put("highCount", highTotal);
            teamData.put("totalVulnerabilities", totalVulns);
            teamData.put("fixedVulnerabilities", fixedVulns);
            teamStats.add(teamData);
        }

        teamStats.sort((a, b) -> Integer.compare((Integer) b.get("totalVulnerabilities"), (Integer) a.get("totalVulnerabilities")));
        return ResponseEntity.ok(teamStats);
    }

    @GetMapping("/top-repos-detailed")
    public ResponseEntity<?> getTopReposDetailed(Principal principal,
                                                 @RequestParam(required = false) Long teamId,
                                                 @RequestParam(required = false) Integer limit) {
        Optional<StatsAccessScope> scope = scope(principal, teamId);
        if (scope.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        Set<Long> repoIds = scope.get().repoIds();
        if (repoIds.isEmpty()) {
            return ResponseEntity.ok(Collections.emptyList());
        }
        int resultsLimit = limit != null ? limit : 20;

        List<Object[]> rows = findingRepository.findTopReposDetailed(new ArrayList<>(repoIds), resultsLimit);
        List<TopRepoFindingsDto> result = rows.stream().map(r -> new TopRepoFindingsDto(
                ((Number) r[0]).longValue(),
                (String) r[1],
                (String) r[2],
                ((Number) r[3]).longValue(),
                ((Number) r[4]).longValue(),
                ((Number) r[5]).longValue(),
                ((Number) r[6]).longValue(),
                ((Number) r[7]).longValue(),
                ((Number) r[8]).longValue(),
                ((Number) r[9]).longValue(),
                ((Number) r[10]).longValue(),
                ((Number) r[11]).longValue()
        )).collect(Collectors.toList());

        return ResponseEntity.ok(result);
    }

    @GetMapping("/top-vulnerabilities")
    public ResponseEntity<?> getTopVulnerabilities(Principal principal,
                                                   @RequestParam String source,
                                                   @RequestParam(required = false) Long teamId,
                                                   @RequestParam(required = false) Integer limit) {
        Optional<StatsAccessScope> scope = scope(principal, teamId);
        if (scope.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        Set<Long> repoIds = scope.get().repoIds();
        if (repoIds.isEmpty()) {
            return ResponseEntity.ok(Collections.emptyList());
        }
        int resultsLimit = limit != null ? limit : 20;

        List<Object[]> rows = findingRepository.findTopVulnerabilitiesBySource(new ArrayList<>(repoIds), source, resultsLimit);
        List<TopVulnerabilityDto> result = rows.stream().map(r -> new TopVulnerabilityDto(
                ((Number) r[0]).longValue(),
                (String) r[1],
                (String) r[2],
                ((Number) r[3]).longValue()
        )).collect(Collectors.toList());

        return ResponseEntity.ok(result);
    }

    /**
     * Returns aggregated dashboard statistics including team count, scan counts, etc.
     */
    @GetMapping("/dashboard-metrics")
    public ResponseEntity<?> getDashboardMetrics(Principal principal) {
        StatsAccessScope scope = statsScopeResolver.resolve(principal);
        Set<Long> repoIds = scope.repoIds();

        long totalScans = 0;
        long monthlyScans = 0;
        if (!repoIds.isEmpty()) {
            totalScans = scanInfoRepository.countByCodeRepo_IdIn(repoIds);
            monthlyScans = scanInfoRepository.countByCodeRepo_IdInAndInsertedDateAfter(repoIds, LocalDateTime.now().minusDays(30));
        }

        Map<String, Object> dashboardMetrics = new HashMap<>();
        dashboardMetrics.put("teams", scope.teams().size());
        dashboardMetrics.put("totalScans", totalScans);
        dashboardMetrics.put("monthlyScans", monthlyScans);
        return ResponseEntity.ok(dashboardMetrics);
    }

    private Optional<StatsAccessScope> scope(Principal principal, Long teamId) {
        return statsScopeResolver.resolve(principal).narrowToTeam(teamId);
    }

    private Map<Long, CodeRepoFindingStats> latestStatsByRepo(StatsAccessScope scope) {
        Set<Long> repoIds = scope.repoIds();
        if (repoIds.isEmpty()) {
            return Map.of();
        }
        // Two snapshots stamped with the same time would both be the newest; either one stands for the repo.
        return codeRepoFindingStatsRepository.findLatestByCodeRepoIds(repoIds).stream()
                .collect(Collectors.toMap(stat -> stat.getCodeRepo().getId(), Function.identity(), (first, second) -> first));
    }

    private static int critical(CodeRepoFindingStats stat) {
        return stat.getSastCritical() + stat.getScaCritical() + stat.getIacCritical()
                + stat.getSecretsCritical() + stat.getGitlabCritical() + stat.getDastCritical();
    }

    private static int high(CodeRepoFindingStats stat) {
        return stat.getSastHigh() + stat.getScaHigh() + stat.getIacHigh()
                + stat.getSecretsHigh() + stat.getGitlabHigh() + stat.getDastHigh();
    }

    private static int medium(CodeRepoFindingStats stat) {
        return stat.getSastMedium() + stat.getScaMedium() + stat.getIacMedium()
                + stat.getSecretsMedium() + stat.getGitlabMedium() + stat.getDastMedium();
    }

    private static int low(CodeRepoFindingStats stat) {
        return stat.getSastRest() + stat.getScaRest() + stat.getIacRest()
                + stat.getSecretsRest() + stat.getGitlabRest() + stat.getDastRest();
    }

    private void updateCount(Map<String, Integer> map, String key, int value) {
        map.merge(key, value, Integer::sum);
    }
}
