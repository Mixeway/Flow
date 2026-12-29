package io.mixeway.mixewayflowapi.domain.finding;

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
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The migration that adds {@code finding.suppressed_by_ai} recognises the AI's earlier suppressions by the comment
 * it left. The test database runs it before the fixture data is loaded, so the test runs its update again.
 */
@SpringBootTest
@ActiveProfiles("ut")
@Import(TestConfig.class)
@Transactional
class AiSuppressionMarkerBackfillTest {

    private static final String CHANGESET = "--changeset siewer:secrets-llm-triage";

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void suppressionsCommentedByAiGetTheMarker() throws IOException {
        List<Long> findings = jdbcTemplate.queryForList("SELECT id FROM finding ORDER BY id LIMIT 3", Long.class);
        assertEquals(3, findings.size(), "The fixture has findings");
        findings.forEach(this::suppressAsFalsePositiveWithoutComments);
        comment(findings.get(0), "Assessed and suppressed by AI");
        comment(findings.get(1), "Ocenione przez AI");

        backfillStatements().forEach(jdbcTemplate::update);

        assertTrue(suppressedByAi(findings.get(0)));
        assertTrue(suppressedByAi(findings.get(1)));
        assertFalse(suppressedByAi(findings.get(2)));
    }

    private void suppressAsFalsePositiveWithoutComments(Long findingId) {
        jdbcTemplate.update("""
            UPDATE finding SET status = 'SUPRESSED', suppressed_reason = 'FALSE_POSITIVE', suppressed_by_ai = FALSE
             WHERE id = ?
            """, findingId);
        jdbcTemplate.update("DELETE FROM comment WHERE finding_id = ?", findingId);
    }

    private void comment(Long findingId, String message) {
        jdbcTemplate.update("INSERT INTO comment (message, finding_id, created_date, updated_date) VALUES (?, ?, now(), now())",
                message, findingId);
    }

    private boolean suppressedByAi(Long findingId) {
        return jdbcTemplate.queryForObject("SELECT suppressed_by_ai FROM finding WHERE id = ?", Boolean.class, findingId);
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
                .filter(statement -> statement.startsWith("UPDATE finding"))
                .toList();
    }
}
