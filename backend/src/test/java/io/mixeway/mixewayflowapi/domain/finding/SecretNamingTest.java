package io.mixeway.mixewayflowapi.domain.finding;

import io.mixeway.mixewayflowapi.config.TestConfig;
import io.mixeway.mixewayflowapi.db.entity.CodeRepo;
import io.mixeway.mixewayflowapi.db.entity.Finding;
import io.mixeway.mixewayflowapi.db.repository.CodeRepoRepository;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.dto.Secret;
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

import static org.junit.jupiter.api.Assertions.*;

/**
 * Gitleaks gives no description for custom rules. Such secrets are named after their rule, both by new scans and by
 * the migration that renamed the ones already found, so that a scan after the upgrade still recognises them.
 */
@SpringBootTest
@ActiveProfiles("ut")
@Import(TestConfig.class)
@Transactional
class SecretNamingTest {

    private static final long REPO = 1L;
    private static final String CHANGESET = "--changeset siewer:name-secrets-after-their-rule";

    @Autowired
    private CreateFindingService createFindingService;
    @Autowired
    private CodeRepoRepository codeRepoRepository;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void aSecretWithoutADescriptionIsNamedAfterItsRule() {
        assertEquals("Generic API Key", CreateFindingService.secretVulnerabilityName(secret("Generic API Key", "generic-api-key")));
        assertEquals("Secret matched by rule curl-auth-header", CreateFindingService.secretVulnerabilityName(secret("", "curl-auth-header")));
        assertEquals("Secret matched by rule curl-auth-header", CreateFindingService.secretVulnerabilityName(secret(null, " curl-auth-header ")));
        assertEquals("", CreateFindingService.secretVulnerabilityName(secret("", "")));
    }

    @Test
    void secretsFoundBeforeTheUpgradeAreRecognisedByTheNextScan() throws IOException {
        jdbcTemplate.update("INSERT INTO vulnerability (name, inserted_date) VALUES ('', now()) ON CONFLICT (name) DO NOTHING");
        long blank = jdbcTemplate.queryForObject("SELECT id FROM vulnerability WHERE name = ''", Long.class);
        long known = insertSecret(blank, "docs/a.md", 110, "9c7e27:docs/a.md:curl-auth-header:110");
        long unparsable = insertSecret(blank, "docs/b.md", 4, "no fingerprint here");

        runChangeset();

        long renamed = vulnerabilityOf(known);
        assertEquals("Secret matched by rule curl-auth-header",
                jdbcTemplate.queryForObject("SELECT name FROM vulnerability WHERE id = ?", String.class, renamed));
        assertEquals(blank, vulnerabilityOf(unparsable), "Without a rule to read the finding stays where it was");

        CodeRepo repo = codeRepoRepository.findById(REPO).orElseThrow();
        Secret again = secret("", "curl-auth-header");
        again.setFile("docs/a.md");
        again.setStartLine(110);
        Finding scanned = createFindingService.mapSecretsToFindings(List.of(again), repo.getDefaultBranch(), repo).get(0);

        assertEquals(renamed, scanned.getVulnerability().getId(), "The next scan names it the same, so it matches");
        assertEquals("docs/a.md:110", scanned.getLocation());
        assertEquals(Finding.Severity.CRITICAL, scanned.getSeverity());
    }

    private long insertSecret(long vulnerabilityId, String file, int line, String fingerprint) {
        jdbcTemplate.update("""
                INSERT INTO finding (vulnerability_id, coderepo_branch_id, coderepo_id, explanation, location, severity, status,
                                     source, inserted_date, updated_date, ai_verification_grade, reopen_count)
                SELECT ?, default_branch_id, id, ?, ?, 'CRITICAL', 'EXISTING', 'SECRETS', now(), now(), 'NOT_VERIFIED', 0
                  FROM coderepo WHERE id = ?
                """, vulnerabilityId, "Found Secret in file " + file + ". Full fingerprint: " + fingerprint, file + ":" + line, REPO);
        return jdbcTemplate.queryForObject("SELECT max(id) FROM finding", Long.class);
    }

    private long vulnerabilityOf(long findingId) {
        return jdbcTemplate.queryForObject("SELECT vulnerability_id FROM finding WHERE id = ?", Long.class, findingId);
    }

    /** Runs the changeset as it is written in the changelog, statement by statement. */
    private void runChangeset() throws IOException {
        String changelog = new ClassPathResource("db/changelog/db.changelog-master.sql").getContentAsString(StandardCharsets.UTF_8);
        int start = changelog.indexOf(CHANGESET);
        assertTrue(start >= 0, "The changeset is in the changelog");
        int end = changelog.indexOf("--changeset", start + CHANGESET.length());
        String body = changelog.substring(start + CHANGESET.length(), end < 0 ? changelog.length() : end);
        String sql = Arrays.stream(body.split("\n")).filter(line -> !line.trim().startsWith("--")).reduce("", (a, b) -> a + b + "\n");
        for (String statement : sql.split(";")) {
            if (!statement.isBlank()) {
                jdbcTemplate.execute(statement);
            }
        }
    }

    private static Secret secret(String description, String ruleId) {
        Secret secret = new Secret();
        secret.setDescription(description);
        secret.setRuleId(ruleId);
        secret.setFile("docs/a.md");
        secret.setStartLine(1);
        secret.setSecret("s3cr3t");
        return secret;
    }
}
