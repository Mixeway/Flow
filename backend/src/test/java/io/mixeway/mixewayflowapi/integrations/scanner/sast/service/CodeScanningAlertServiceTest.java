package io.mixeway.mixewayflowapi.integrations.scanner.sast.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.mixeway.mixewayflowapi.db.entity.Finding;
import io.mixeway.mixewayflowapi.db.entity.Vulnerability;
import io.mixeway.mixewayflowapi.integrations.scanner.sast.dto.CodeScanningAlert;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CodeScanningAlertServiceTest {
    private static final String ALERT = """
            {
              "number": 6,
              "state": "open",
              "html_url": "https://opl.ghe.com/IT/vuln-app/security/code-scanning/6",
              "rule": {
                "id": "py/sql-injection",
                "severity": "error",
                "description": "SQL query built from user-controlled sources",
                "name": "py/sql-injection",
                "tags": ["external/cwe/cwe-089", "security"],
                "full_description": "Building a SQL query from user-controlled sources is vulnerable to insertion of malicious SQL code.",
                "security_severity_level": "high"
              },
              "tool": { "name": "CodeQL", "version": "2.27.6" },
              "most_recent_instance": {
                "ref": "refs/heads/test",
                "state": "open",
                "message": { "text": "This SQL query depends on a user-provided value." },
                "location": { "path": "app.py", "start_line": 181, "end_line": 181 }
              }
            }
            """;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void readsTheAlert() throws Exception {
        CodeScanningAlert alert = objectMapper.readValue(ALERT, CodeScanningAlert.class);

        assertTrue(alert.isOpen());
        assertTrue(alert.onBranch("test"));
        assertEquals("SQL query built from user-controlled sources", alert.vulnerabilityName());
        assertEquals("py/sql-injection", alert.ruleId());
        assertEquals("high", alert.severity());
        assertEquals(List.of("CWE-89"), alert.cwes());
        assertEquals("app.py:181", alert.location());
        assertEquals("CodeQL", alert.toolName());
        assertEquals("This SQL query depends on a user-provided value.", alert.messageText());
    }

    @Test
    void mapsARuleSeverityWhenTheAlertGivesNoSecurityLevel() throws Exception {
        CodeScanningAlert alert = objectMapper.readValue(ALERT.replace("\"security_severity_level\": \"high\"", "\"security_severity_level\": null"), CodeScanningAlert.class);

        assertEquals("high", alert.severity());
    }

    @Test
    void skipsAnAlertBearerFoundAtTheSamePlace() throws Exception {
        CodeScanningAlert alert = objectMapper.readValue(ALERT, CodeScanningAlert.class);

        List<CodeScanningAlert> missed = CodeScanningAlertService.alertsMissedByFlow(List.of(alert),
                List.of(bearerFinding("app.py:181")), "test");

        assertTrue(missed.isEmpty());
    }

    @Test
    void skipsAnAlertWhosePathIsWrittenDifferently() throws Exception {
        CodeScanningAlert alert = objectMapper.readValue(ALERT.replace("\"path\": \"app.py\"", "\"path\": \"./src\\\\app.py\""), CodeScanningAlert.class);

        List<CodeScanningAlert> missed = CodeScanningAlertService.alertsMissedByFlow(List.of(alert),
                List.of(bearerFinding("src/app.py:181")), "test");

        assertTrue(missed.isEmpty());
        assertEquals("src/app.py:181", alert.location());
    }

    @Test
    void keepsAnAlertBearerDidNotFind() throws Exception {
        CodeScanningAlert alert = objectMapper.readValue(ALERT, CodeScanningAlert.class);

        List<CodeScanningAlert> missed = CodeScanningAlertService.alertsMissedByFlow(List.of(alert), List.of(
                bearerFinding("app.py:180"),
                bearerFinding("other.py:181")), "test");

        assertEquals(List.of(alert), missed);
    }

    @Test
    void keepsOnlyOpenAlertsOfTheScannedBranch() throws Exception {
        CodeScanningAlert dismissed = objectMapper.readValue(ALERT.replace("\"state\": \"open\"", "\"state\": \"dismissed\""), CodeScanningAlert.class);
        CodeScanningAlert otherBranch = objectMapper.readValue(ALERT.replace("refs/heads/test", "refs/heads/main"), CodeScanningAlert.class);

        assertTrue(CodeScanningAlertService.alertsMissedByFlow(List.of(dismissed, otherBranch), List.of(), "test").isEmpty());
    }

    @Test
    void keepsTheLineWhenThePathIsLongerThanTheLocationAllows() throws Exception {
        String path = "a".repeat(250) + ".py";
        CodeScanningAlert alert = objectMapper.readValue(ALERT.replace("app.py", path), CodeScanningAlert.class);

        String location = alert.location();
        assertNotNull(location);
        assertTrue(location.length() <= 200);
        assertTrue(location.endsWith(":181"));
    }

    private static Finding bearerFinding(String location) {
        Vulnerability vulnerability = new Vulnerability("SQL injection", null, null, null, Finding.Severity.HIGH, null, null, null);
        return new Finding(vulnerability, null, null, null, null, null, location, Finding.Severity.HIGH, Finding.Source.SAST);
    }
}
