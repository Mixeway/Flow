package io.mixeway.mixewayflowapi.integrations.scanner.secrets.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.mixeway.mixewayflowapi.db.entity.Finding;
import io.mixeway.mixewayflowapi.db.entity.Vulnerability;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.SecretScanningPatterns;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.dto.SecretScanningAlert;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.dto.SecretScanningOccurrence;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SecretScanningAlertServiceTest {
    private static final String ALERT = """
            {
              "number": 4,
              "state": "open",
              "html_url": "https://opl.ghe.com/IT/vuln-app/security/secret-scanning/4",
              "secret_type": "aws_access_key_id",
              "secret_type_display_name": "Amazon AWS Access Key ID",
              "secret": "AKIAIOSFODNN7EXAMPLE"
            }
            """;

    private static final String COMMIT = "abae2f441c27d6089c37417ebd0dff49727ecd50";
    private static final String OTHER_COMMIT = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void asksBySecretTypeOnlyForGenericAndAiPatterns() {
        assertTrue(SecretScanningPatterns.GENERIC_AND_AI.contains("rsa_private_key"));
        assertTrue(SecretScanningPatterns.GENERIC_AND_AI.contains("password"));
        assertFalse(SecretScanningPatterns.GENERIC_AND_AI.contains("aws_access_key_id"));
        assertEquals(11, SecretScanningPatterns.GENERIC_AND_AI.size());
    }

    @Test
    void readsTheAlert() throws Exception {
        SecretScanningAlert alert = objectMapper.readValue(ALERT, SecretScanningAlert.class);

        assertTrue(alert.isOpen());
        assertEquals("Amazon AWS Access Key ID", alert.vulnerabilityName());
        assertEquals("aws_access_key_id", alert.getSecretType());
    }

    @Test
    void keepsCommitPathAndLine() {
        SecretScanningOccurrence place = new SecretScanningOccurrence(new SecretScanningAlert(), COMMIT, "./src\\main\\app.py", 181);

        assertEquals(COMMIT + ":src/main/app.py:181", place.location());
        assertEquals(COMMIT + ":src/main/app.py:181", SecretScanningAlertService.placeKey(COMMIT.toUpperCase() + ":./src\\main\\app.py:181"));
    }

    @Test
    void skipsAnAlertGitleaksFoundAtTheSameCommitPathAndLine() throws Exception {
        SecretScanningOccurrence place = place("src/main/app.py", 181);

        List<SecretScanningOccurrence> missed = SecretScanningAlertService.placesMissedByFlow(List.of(place),
                List.of(gitleaksFinding(COMMIT, "src/main/app.py", 181)));

        assertTrue(missed.isEmpty());
    }

    @Test
    void keepsAnAlertForAnotherCommitOrFile() throws Exception {
        SecretScanningOccurrence place = place("src/main/app.py", 181);

        List<SecretScanningOccurrence> missed = SecretScanningAlertService.placesMissedByFlow(List.of(place), List.of(
                gitleaksFinding(OTHER_COMMIT, "src/main/app.py", 181),
                gitleaksFinding(COMMIT, "src/main/other.py", 181)));

        assertEquals(List.of(place), missed);
    }

    @Test
    void keepsOneCopyOfAnAlertReturnedTwice() throws Exception {
        SecretScanningAlert alert = objectMapper.readValue(ALERT, SecretScanningAlert.class);
        SecretScanningAlert again = objectMapper.readValue(ALERT, SecretScanningAlert.class);
        SecretScanningAlert resolved = objectMapper.readValue(ALERT.replace("\"state\": \"open\"", "\"state\": \"resolved\""), SecretScanningAlert.class);

        assertEquals(List.of(alert), SecretScanningAlertService.distinctOpen(List.of(alert, again, resolved)));
    }

    private SecretScanningOccurrence place(String path, int line) throws Exception {
        return new SecretScanningOccurrence(objectMapper.readValue(ALERT, SecretScanningAlert.class), COMMIT, path, line);
    }

    private static Finding gitleaksFinding(String commit, String path, int line) {
        Vulnerability vulnerability = new Vulnerability("Amazon AWS Access Key ID", null, null, null, Finding.Severity.CRITICAL, null, null, null);
        String explanation = "Found Secret in file " + path + ". Full fingerprint: " + commit + ":" + path + ":aws-access-key:" + line;
        return new Finding(vulnerability, null, null, null, null, explanation, path + ":" + line,
                Finding.Severity.CRITICAL, Finding.Source.SECRETS);
    }
}
