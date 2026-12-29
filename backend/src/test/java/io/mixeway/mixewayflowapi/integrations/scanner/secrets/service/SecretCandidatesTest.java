package io.mixeway.mixewayflowapi.integrations.scanner.secrets.service;

import io.mixeway.mixewayflowapi.db.entity.Finding;
import io.mixeway.mixewayflowapi.db.entity.Vulnerability;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.dto.Secret;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.dto.SecretCandidate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SecretCandidatesTest {

    @Test
    void gitleaksCandidatesKeepOnlyWhatTheFilterKept() {
        List<Secret> secrets = List.of(secret("a.env", 1), secret("b.env", 2), secret("c.env", 3));
        List<Finding> findings = List.of(finding("a.env:1"), finding("b.env:2"), finding("c.env:3"));

        List<SecretCandidate> candidates = SecretsService.gitleaksCandidates(secrets, findings, List.of(true, false, true));

        assertEquals(2, candidates.size());
        int[] kept = {0, 2};
        for (int i = 0; i < kept.length; i++) {
            SecretCandidate candidate = candidates.get(i);
            Secret source = secrets.get(kept[i]);
            assertSame(findings.get(kept[i]), candidate.finding());
            assertEquals(source.getSecret(), candidate.secret());
            assertEquals(source.getMatch(), candidate.match());
            assertEquals(source.getFile(), candidate.file());
            assertEquals(source.getStartLine(), candidate.line());
            assertEquals(source.getCommit(), candidate.commit());
            assertEquals(source.getDate(), candidate.commitDate());
            assertEquals(source.getRuleId(), candidate.ruleId());
            assertEquals(source.getEntropy(), candidate.entropy());
            assertEquals(SecretCandidate.Origin.GITLEAKS, candidate.origin());
        }
    }

    @Test
    void shorterFilterResultDropsTheRest() {
        List<Secret> secrets = List.of(secret("a.env", 1), secret("b.env", 2), secret("c.env", 3));
        List<Finding> findings = List.of(finding("a.env:1"), finding("b.env:2"), finding("c.env:3"));

        List<SecretCandidate> candidates = SecretsService.gitleaksCandidates(secrets, findings, List.of(true));

        assertEquals(1, candidates.size());
        assertSame(findings.get(0), candidates.get(0).finding());
    }

    @Test
    void sameValueInTwoFilesIsOneGroup() {
        List<SecretGroup> groups = SecretGroup.of(List.of(
                candidate("K", "a.env"), candidate("K", "b.env"), candidate("L", "a.env")));

        assertEquals(2, groups.size());
        assertEquals("K", groups.get(0).secret());
        assertEquals(2, groups.get(0).candidates().size());
        assertEquals(2, groups.get(0).rows().size());
        assertEquals("b.env:1", groups.get(0).rows().get(1).location());
        assertEquals("L", groups.get(1).secret());
    }

    @Test
    void candidateWithoutAValueIsItsOwnGroup() {
        List<SecretGroup> groups = SecretGroup.of(List.of(candidate(null, "a.env"), candidate(null, "b.env")));

        assertEquals(2, groups.size());
    }

    @Test
    void candidatesAndGroupsDoNotPrintTheValue() {
        String value = "AKIA" + "Q7LP2VX9ST4KWM1Z";
        String match = "aws_key = " + value;
        SecretCandidate candidate = new SecretCandidate(finding("a.env:7"), value, match, "a.env", 7,
                "abc", "2026-01-01T00:00:00Z", "aws-access-key", 3.5, SecretCandidate.Origin.GITLEAKS);
        SecretGroup group = SecretGroup.of(List.of(candidate)).get(0);

        for (String printed : List.of(candidate.toString(), group.toString())) {
            assertFalse(printed.contains(value));
            assertFalse(printed.contains("aws_key"));
        }
        assertTrue(candidate.toString().contains("a.env"));
    }

    @Test
    void gitleaksReportIsCreatedOutsideTheCheckout(@TempDir Path checkout) throws IOException {
        Path report = SecretsService.createGitleaksReport();
        try {
            assertTrue(report.isAbsolute());
            assertFalse(report.toRealPath().startsWith(checkout.toRealPath()));
            if (report.getFileSystem().supportedFileAttributeViews().contains("posix")) {
                assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(report));
            }
        } finally {
            Files.delete(report);
        }
    }

    private static Secret secret(String file, int line) {
        Secret secret = new Secret();
        secret.setSecret("value-" + line);
        secret.setMatch("key=value-" + line);
        secret.setFile(file);
        secret.setStartLine(line);
        secret.setCommit("commit-" + line);
        secret.setDate("2026-01-0" + line + "T00:00:00Z");
        secret.setRuleId("rule-" + line);
        secret.setEntropy(line + 0.5);
        return secret;
    }

    private static SecretCandidate candidate(String value, String file) {
        return new SecretCandidate(finding(file + ":1"), value, null, file, 1, null, null, "rule", null,
                SecretCandidate.Origin.GITLEAKS);
    }

    private static Finding finding(String location) {
        Vulnerability vulnerability = new Vulnerability("Generic API Key", null, null, null, Finding.Severity.CRITICAL, null, null, null);
        return new Finding(vulnerability, null, null, null, null, "Found Secret", location,
                Finding.Severity.CRITICAL, Finding.Source.SECRETS);
    }
}
