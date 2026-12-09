package io.mixeway.mixewayflowapi.integrations.scanner.sca.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.mixeway.mixewayflowapi.db.entity.Component;
import io.mixeway.mixewayflowapi.db.entity.Finding;
import io.mixeway.mixewayflowapi.db.entity.Vulnerability;
import io.mixeway.mixewayflowapi.integrations.scanner.sca.dto.DependabotAlert;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class DependabotAlertServiceTest {
    private static final String ALERT = """
            {
              "number": 254,
              "state": "open",
              "dependency": {
                "package": { "ecosystem": "maven", "name": "io.opentelemetry:opentelemetry-api" },
                "manifest_path": "pom.xml",
                "version_requirement": "= 1.30.0",
                "scope": "runtime",
                "relationship": "unknown"
              },
              "security_advisory": {
                "ghsa_id": "GHSA-ccrj-gw8r-854m",
                "cve_id": "CVE-2026-118259",
                "summary": "opentelemetry-java: Quadratic CPU consumption in W3C tracestate parsing",
                "description": "### Summary",
                "severity": "medium",
                "identifiers": [
                  { "value": "GHSA-ccrj-gw8r-854m", "type": "GHSA" },
                  { "value": "CVE-2026-118259", "type": "CVE" }
                ],
                "references": [ { "url": "https://github.com/open-telemetry/opentelemetry-java/security/advisories/GHSA-ccrj-gw8r-854m" } ],
                "epss": { "percentage": 0.0049, "percentile": 0.43748 },
                "cwes": [ { "cwe_id": "CWE-1333", "name": "Inefficient Regular Expression Complexity" } ]
              },
              "security_vulnerability": {
                "package": { "ecosystem": "maven", "name": "io.opentelemetry:opentelemetry-api" },
                "severity": "medium",
                "vulnerable_version_range": "<= 1.66.0",
                "first_patched_version": { "identifier": "1.67.0" }
              },
              "html_url": "https://opl.ghe.com/IT/caap-app/security/dependabot/254"
            }
            """;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void readsTheAlert() throws Exception {
        DependabotAlert alert = objectMapper.readValue(ALERT, DependabotAlert.class);

        assertTrue(alert.isOpen());
        assertEquals("io.opentelemetry:opentelemetry-api", alert.packageName());
        assertEquals("1.30.0", alert.installedVersion());
        assertEquals("1.67.0", alert.patchedVersion());
        assertEquals("CVE-2026-118259", alert.vulnerabilityName());
        assertEquals("medium", alert.severity());
        assertTrue(alert.vulnerabilityIds().containsAll(List.of("CVE-2026-118259", "GHSA-ccrj-gw8r-854m")));
    }

    @Test
    void skipsAnAlertGrypeFoundForTheSamePackage() throws Exception {
        DependabotAlert alert = objectMapper.readValue(ALERT, DependabotAlert.class);

        List<DependabotAlert> missed = DependabotAlertService.alertsMissedByFlow(List.of(alert),
                List.of(grypeFinding("CVE-2026-118259", "opentelemetry-api")));

        assertTrue(missed.isEmpty());
    }

    @Test
    void skipsAnAlertGrypeNamedAfterItsAdvisory() throws Exception {
        DependabotAlert alert = objectMapper.readValue(ALERT, DependabotAlert.class);

        List<DependabotAlert> missed = DependabotAlertService.alertsMissedByFlow(List.of(alert),
                List.of(grypeFinding("ghsa-ccrj-gw8r-854m", "io.opentelemetry:opentelemetry-api")));

        assertTrue(missed.isEmpty());
    }

    @Test
    void keepsAnAlertGrypeDidNotFind() throws Exception {
        DependabotAlert alert = objectMapper.readValue(ALERT, DependabotAlert.class);

        List<DependabotAlert> missed = DependabotAlertService.alertsMissedByFlow(List.of(alert), List.of(
                grypeFinding("CVE-2026-118259", "opentelemetry-sdk"),
                grypeFinding("CVE-2024-0001", "opentelemetry-api")));

        assertEquals(List.of(alert), missed);
    }

    @Test
    void keepsAnAlertForAnotherVersionThanGrypeFound() throws Exception {
        DependabotAlert alert = objectMapper.readValue(ALERT, DependabotAlert.class);

        List<DependabotAlert> missed = DependabotAlertService.alertsMissedByFlow(List.of(alert),
                List.of(grypeFinding("CVE-2026-118259", "opentelemetry-api", "1.28.0")));

        assertEquals(List.of(alert), missed);
    }

    @Test
    void comparesByPackageAloneWhenTheManifestGivesARange() throws Exception {
        DependabotAlert alert = objectMapper.readValue(ALERT.replace("= 1.30.0", ">= 1.0, < 2.0"), DependabotAlert.class);

        List<DependabotAlert> missed = DependabotAlertService.alertsMissedByFlow(List.of(alert),
                List.of(grypeFinding("CVE-2026-118259", "opentelemetry-api", "1.28.0")));

        assertTrue(missed.isEmpty());
    }

    @Test
    void namesVersionsAlike() {
        assertEquals("1.2.3", DependabotAlertService.versionKey("v1.2.3"));
        assertEquals("1.2.3", DependabotAlertService.versionKey(" 1.2.3 "));
    }

    @Test
    void keepsOnlyOpenAlerts() throws Exception {
        DependabotAlert dismissed = objectMapper.readValue(ALERT.replace("\"state\": \"open\"", "\"state\": \"dismissed\""), DependabotAlert.class);

        assertTrue(DependabotAlertService.alertsMissedByFlow(List.of(dismissed), List.of()).isEmpty());
    }

    @Test
    void namesPackagesAlike() {
        assertEquals("opentelemetry-api", DependabotAlertService.packageKey("io.opentelemetry:opentelemetry-api"));
        assertEquals("core", DependabotAlertService.packageKey("@babel/core"));
        assertEquals("typing-extensions", DependabotAlertService.packageKey("Typing_Extensions"));
    }

    private static Finding grypeFinding(String vulnerabilityId, String packageName) {
        return grypeFinding(vulnerabilityId, packageName, "1.30.0");
    }

    private static Finding grypeFinding(String vulnerabilityId, String packageName, String version) {
        Vulnerability vulnerability = new Vulnerability(vulnerabilityId, null, null, null, Finding.Severity.MEDIUM, null, null, null);
        Component component = new Component("java-archive", packageName, version, "nvd");
        return new Finding(vulnerability, component, null, null, null, null, packageName + ":" + version,
                Finding.Severity.MEDIUM, Finding.Source.SCA);
    }
}
