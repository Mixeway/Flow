package io.mixeway.mixewayflowapi.api.stats.v2;

import io.mixeway.mixewayflowapi.db.entity.Criticality;
import io.mixeway.mixewayflowapi.db.entity.Finding;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * The filters every statistic takes, as query parameters. Left out, the period is the last 90 days up to today,
 * every team and repository the user may see is included, and only the default branch of each repository counts.
 *
 * @param from            first day of the period
 * @param to              last day of the period, included
 * @param granularity     length of a trend bucket; chosen from the length of the period when left out
 * @param branch          {@link BranchScope#DEFAULT} counts the default branch of each repository, ALL every branch
 * @param exploitableOnly counts only findings of vulnerabilities with a known exploit or a high EPSS percentile
 * @param assetType       {@link AssetType#CODE} counts the findings of repositories (filtered by {@code repoIds}),
 *                        CLOUD those of cloud subscriptions (filtered by {@code subscriptionIds}); branches are code only
 * @param criticalities   only repositories or subscriptions of these criticalities, when given
 */
public record StatsFilter(
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
        Granularity granularity,
        List<Long> teamIds,
        List<Long> repoIds,
        BranchScope branch,
        List<Finding.Source> sources,
        List<Finding.Severity> severities,
        Boolean exploitableOnly,
        AssetType assetType,
        List<Long> subscriptionIds,
        List<Criticality> criticalities) {

    static final int DEFAULT_PERIOD_DAYS = 90;

    public enum Granularity { DAY, WEEK, MONTH }

    public enum BranchScope { DEFAULT, ALL }

    public enum AssetType { CODE, CLOUD }

    public StatsFilter {
        to = to != null ? to : LocalDate.now();
        from = from != null ? from : to.minusDays(DEFAULT_PERIOD_DAYS - 1);
        long days = ChronoUnit.DAYS.between(from, to) + 1;
        granularity = granularity != null ? granularity
                : days <= 31 ? Granularity.DAY : days <= 180 ? Granularity.WEEK : Granularity.MONTH;
        teamIds = teamIds != null ? List.copyOf(teamIds) : List.of();
        repoIds = repoIds != null ? List.copyOf(repoIds) : List.of();
        branch = branch != null ? branch : BranchScope.DEFAULT;
        sources = sources != null ? List.copyOf(sources) : List.of();
        severities = severities != null ? List.copyOf(severities) : List.of();
        exploitableOnly = exploitableOnly != null && exploitableOnly;
        assetType = assetType != null ? assetType : AssetType.CODE;
        subscriptionIds = subscriptionIds != null ? List.copyOf(subscriptionIds) : List.of();
        criticalities = criticalities != null ? List.copyOf(criticalities) : List.of();
    }

    /** No filters at all: the defaults. */
    public static StatsFilter defaults() {
        return new StatsFilter(null, null, null, null, null, null, null, null, null, null, null, null);
    }
}
