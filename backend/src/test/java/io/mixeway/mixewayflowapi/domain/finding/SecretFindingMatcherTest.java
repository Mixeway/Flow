package io.mixeway.mixewayflowapi.domain.finding;

import io.mixeway.mixewayflowapi.db.entity.Finding;
import io.mixeway.mixewayflowapi.db.entity.Vulnerability;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SecretFindingMatcherTest {

    private final Vulnerability vulnerability = vulnerability();

    @Test
    void duplicateRowsOfOneIdentityDoNotThrowAndTheLiveOneWins() {
        Finding removed = row(1, "a.env:3", "K");
        removed.updateStatus(Finding.Status.REMOVED, null);
        Finding live = row(2, "a.env:3", "K");
        Finding scanned = secret("a.env:3", "K");

        var match = SecretFindingMatcher.match(List.of(scanned), List.of(removed, live));

        assertSame(live, match.paired().get(scanned));
        assertEquals(List.of(removed), match.unmatchedRows());
    }

    @Test
    void locationsWithoutANumericLineAreOrderedLastAndDoNotThrow() {
        Finding numbered = row(1, "a.env:3", "K");
        Finding unnumbered = row(2, "a.env", "K");
        Finding scannedNumbered = secret("a.env:7", "K");
        Finding scannedUnnumbered = secret("a.env", "K");

        var match = SecretFindingMatcher.match(List.of(scannedNumbered, scannedUnnumbered), List.of(numbered, unnumbered));

        assertSame(unnumbered, match.paired().get(scannedUnnumbered));
        assertSame(numbered, match.paired().get(scannedNumbered));
        assertEquals(Set.of(scannedNumbered), match.relocated());
        assertTrue(match.unmatchedRows().isEmpty());
    }

    private static Vulnerability vulnerability() {
        Vulnerability vulnerability = mock(Vulnerability.class);
        when(vulnerability.getId()).thenReturn(7L);
        return vulnerability;
    }

    private Finding secret(String location, String value) {
        String file = FindingFingerprint.fileOf(location) == null ? location : FindingFingerprint.fileOf(location);
        Finding finding = new Finding(vulnerability, null, null, null, null,
                "Found Secret in file " + file + ". Full fingerprint: c0ffee:" + file + ":rule:1",
                location, Finding.Severity.CRITICAL, Finding.Source.SECRETS);
        finding.identifyBy(FindingFingerprint.ofSecret(file, "rule", value));
        return finding;
    }

    private Finding row(long id, String location, String value) {
        Finding finding = secret(location, value);
        ReflectionTestUtils.setField(finding, "id", id);
        finding.updateStatus(Finding.Status.EXISTING, null);
        return finding;
    }
}
