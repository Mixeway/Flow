package io.mixeway.mixewayflowapi.domain.findingsnapshot;

import io.mixeway.mixewayflowapi.config.TestConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The migration that creates {@code finding_daily_snapshot} rebuilds its history from the older statistics. The
 * test database runs that migration before the fixture data is loaded, so the test runs its statements again.
 */
@SpringBootTest
@ActiveProfiles("ut")
@Import(TestConfig.class)
@Transactional
class FindingSnapshotBackfillTest {

    private static final String CHANGESET = "--changeset siewer:finding-daily-snapshot";

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void historyKeepsTheLastStatisticsOfEachRepositoryAndDay() throws IOException {
        jdbcTemplate.update("DELETE FROM finding_daily_snapshot");
        backfillStatements().forEach(jdbcTemplate::update);

        Map<String, Long> expected = counts("""
            SELECT coderepo_id || '|' || day AS group_key,
                   sast_critical + sast_high + sast_medium + sast_rest + sca_critical + sca_high + sca_medium + sca_rest
                 + iac_critical + iac_high + iac_medium + iac_rest + secrets_critical + secrets_high + secrets_medium
                 + secrets_rest + gitlab_critical + gitlab_high + gitlab_medium + gitlab_rest + dast_critical + dast_high
                 + dast_medium + dast_rest AS cnt
              FROM (SELECT DISTINCT ON (coderepo_id, CAST(date_inserted AS DATE)) *, CAST(date_inserted AS DATE) AS day
                      FROM code_repo_finding_stats
                     ORDER BY coderepo_id, CAST(date_inserted AS DATE), date_inserted DESC) s
            """);
        expected.values().removeIf(count -> count == 0);
        assertFalse(expected.isEmpty(), "The fixture has older statistics");

        assertEquals(expected, counts("""
            SELECT coderepo_id || '|' || snapshot_date AS group_key, sum(open_count) AS cnt
              FROM finding_daily_snapshot WHERE coderepo_id IS NOT NULL GROUP BY 1
            """));
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM finding_daily_snapshot WHERE NOT backfilled OR open_count <= 0", Long.class));
    }

    private List<String> backfillStatements() throws IOException {
        String changelog = new ClassPathResource("db/changelog/db.changelog-master.sql").getContentAsString(StandardCharsets.UTF_8);
        String changeset = changelog.substring(changelog.indexOf(CHANGESET) + CHANGESET.length());
        int next = changeset.indexOf("--changeset");
        if (next >= 0) {
            changeset = changeset.substring(0, next);
        }
        String withoutComments = changeset.lines()
                .filter(line -> !line.trim().startsWith("--"))
                .collect(Collectors.joining("\n"));
        return Arrays.stream(withoutComments.split(";"))
                .map(String::trim)
                .filter(statement -> statement.startsWith("INSERT INTO finding_daily_snapshot"))
                .toList();
    }

    private Map<String, Long> counts(String sql) {
        Map<String, Long> counts = new HashMap<>();
        jdbcTemplate.query(sql, rs -> {
            counts.put(rs.getString("group_key"), rs.getLong("cnt"));
        });
        return counts;
    }
}
