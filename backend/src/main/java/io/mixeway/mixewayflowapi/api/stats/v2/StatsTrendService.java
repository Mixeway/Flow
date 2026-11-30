package io.mixeway.mixewayflowapi.api.stats.v2;

import io.mixeway.mixewayflowapi.api.stats.v2.StatsV2Dtos.Trend;
import io.mixeway.mixewayflowapi.api.stats.v2.StatsV2Dtos.TrendPoint;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Statistics over time, one point per day, week or month of the period. */
@Service
@RequiredArgsConstructor
class StatsTrendService {

    /** What a trend counts. */
    enum Metric {
        /** Open findings at the end of each bucket, from the daily snapshot. */
        BACKLOG,
        /** Findings first found in each bucket. */
        INTRODUCED,
        /** Findings fixed in each bucket that are still fixed. */
        FIXED,
        /** Findings suppressed in each bucket that are still suppressed. */
        SUPPRESSED
    }

    enum GroupBy { NONE, SEVERITY, SOURCE, TEAM, REPOSITORY }

    static final String TOTAL = "TOTAL";

    private final NamedParameterJdbcTemplate jdbcTemplate;

    Trend trend(StatsQuery query, Metric metric, GroupBy groupBy) {
        StatsFilter filter = query.filter();
        if (metric == Metric.BACKLOG && !query.defaultBranchOnly()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "The backlog history holds the default branch of each repository only");
        }
        if (query.isEmpty()) {
            return new Trend(metric.name(), filter.granularity().name(), groupBy.name(), List.of(), null);
        }
        return metric == Metric.BACKLOG ? backlog(query, groupBy) : flow(query, metric, groupBy);
    }

    private Trend backlog(StatsQuery query, GroupBy groupBy) {
        StatsFilter filter = query.filter();
        String sql = "SELECT s.snapshot_date AS day, " + group(groupBy, "s") + " AS grp, sum(" + query.snapshotOpenColumn() + ") AS n "
                + query.snapshotFrom() + query.snapshotWhere()
                + " AND s.snapshot_date BETWEEN :fromDate AND :toDate GROUP BY 1, 2 ORDER BY 1";
        // The backlog of a bucket is the one of its last day with a snapshot.
        Map<LocalDate, LocalDate> lastDayOfBucket = new TreeMap<>();
        Map<LocalDate, Map<String, Long>> byDay = new TreeMap<>();
        jdbcTemplate.query(sql, query.params(), rs -> {
            LocalDate day = rs.getObject("day", LocalDate.class);
            byDay.computeIfAbsent(day, key -> new LinkedHashMap<>()).put(rs.getString("grp"), rs.getLong("n"));
            lastDayOfBucket.merge(bucketOf(day, filter.granularity()), day, (a, b) -> a.isAfter(b) ? a : b);
        });
        List<TrendPoint> points = new ArrayList<>();
        lastDayOfBucket.forEach((bucket, day) -> points.add(new TrendPoint(bucket, byDay.get(day))));

        String backfilledSql = "SELECT max(s.snapshot_date) " + query.snapshotFrom() + query.snapshotWhere()
                + " AND s.backfilled AND s.snapshot_date BETWEEN :fromDate AND :toDate";
        LocalDate backfilledUntil = jdbcTemplate.queryForObject(backfilledSql, query.params(), LocalDate.class);
        return new Trend(Metric.BACKLOG.name(), filter.granularity().name(), groupBy.name(), points, backfilledUntil);
    }

    private Trend flow(StatsQuery query, Metric metric, GroupBy groupBy) {
        StatsFilter filter = query.filter();
        String moment = switch (metric) {
            case INTRODUCED -> "f.inserted_date";
            case FIXED -> "f.resolved_at";
            case SUPPRESSED -> "f.suppressed_at";
            case BACKLOG -> throw new IllegalStateException();
        };
        String counted = switch (metric) {
            case INTRODUCED -> StatsSql.INTRODUCED;
            case FIXED -> StatsSql.FIXED;
            case SUPPRESSED -> StatsSql.SUPPRESSED;
            case BACKLOG -> throw new IllegalStateException();
        };
        String sql = "SELECT CAST(date_trunc(:unit, " + moment + ") AS DATE) AS bucket, " + group(groupBy, "f") + " AS grp, count(*) AS n "
                + query.findingFrom() + query.findingWhere() + " AND " + counted + " GROUP BY 1, 2 ORDER BY 1";

        Map<LocalDate, Map<String, Long>> byBucket = new TreeMap<>();
        for (LocalDate bucket = bucketOf(filter.from(), filter.granularity()); !bucket.isAfter(filter.to());
             bucket = next(bucket, filter.granularity())) {
            byBucket.put(bucket, new LinkedHashMap<>());
        }
        jdbcTemplate.query(sql, query.params().addValue("unit", filter.granularity().name().toLowerCase()), rs -> {
            byBucket.computeIfAbsent(rs.getObject("bucket", LocalDate.class), key -> new LinkedHashMap<>())
                    .put(rs.getString("grp"), rs.getLong("n"));
        });
        List<TrendPoint> points = new ArrayList<>();
        byBucket.forEach((bucket, values) -> points.add(new TrendPoint(bucket, values)));
        return new Trend(metric.name(), filter.granularity().name(), groupBy.name(), points, null);
    }

    /** The group of a row; {@code alias} is the finding ({@code f}) or snapshot ({@code s}). */
    private static String group(GroupBy groupBy, String alias) {
        return switch (groupBy) {
            case NONE -> "'" + TOTAL + "'";
            case SEVERITY -> alias + ".severity";
            case SOURCE -> alias + ".source";
            case TEAM -> "t.name";
            case REPOSITORY -> "cr.name";
        };
    }

    /** First day of the bucket the day falls in; weeks start on Monday, as in PostgreSQL. */
    static LocalDate bucketOf(LocalDate day, StatsFilter.Granularity granularity) {
        return switch (granularity) {
            case DAY -> day;
            case WEEK -> day.with(DayOfWeek.MONDAY);
            case MONTH -> day.withDayOfMonth(1);
        };
    }

    private static LocalDate next(LocalDate bucket, StatsFilter.Granularity granularity) {
        return switch (granularity) {
            case DAY -> bucket.plusDays(1);
            case WEEK -> bucket.plusWeeks(1);
            case MONTH -> bucket.plusMonths(1);
        };
    }
}
