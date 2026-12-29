package io.mixeway.mixewayflowapi.db.entity;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

/**
 * A finding keeps the severity its scanner reported apart from the one in force, and knows whether the AI
 * or a person owns its suppression.
 */
class FindingSeverityOverrideTest {

    private Finding secret(Finding.Severity severity) {
        return new Finding(mock(Vulnerability.class), null, null, null, null, "e", "a.env:3", severity, Finding.Source.SECRETS);
    }

    @Test
    void loweringKeepsTheScannerSeverity() {
        Finding f = secret(Finding.Severity.CRITICAL);

        assertTrue(f.adjustSeverity(Finding.Severity.HIGH));

        assertEquals(Finding.Severity.HIGH, f.getSeverity());
        assertEquals(Finding.Severity.CRITICAL, f.getOriginalSeverity());
        assertEquals(Finding.Severity.CRITICAL, f.getScannerSeverity());
    }

    @Test
    void loweringTwiceKeepsTheFirstScannerSeverity() {
        Finding f = secret(Finding.Severity.CRITICAL);

        f.adjustSeverity(Finding.Severity.HIGH);
        assertTrue(f.adjustSeverity(Finding.Severity.INFO));

        assertEquals(Finding.Severity.INFO, f.getSeverity());
        assertEquals(Finding.Severity.CRITICAL, f.getOriginalSeverity());
    }

    @Test
    void restoringClearsTheOriginal() {
        Finding f = secret(Finding.Severity.CRITICAL);
        f.adjustSeverity(Finding.Severity.HIGH);

        assertTrue(f.adjustSeverity(Finding.Severity.CRITICAL));

        assertEquals(Finding.Severity.CRITICAL, f.getSeverity());
        assertNull(f.getOriginalSeverity());
    }

    @Test
    void severityNeverRisesAboveTheScannerSeverity() {
        Finding f = secret(Finding.Severity.LOW);

        assertFalse(f.adjustSeverity(Finding.Severity.HIGH));

        assertEquals(Finding.Severity.LOW, f.getSeverity());
        assertNull(f.getOriginalSeverity());
    }

    @Test
    void sameSeverityIsNotAChange() {
        Finding f = secret(Finding.Severity.CRITICAL);

        assertFalse(f.adjustSeverity(Finding.Severity.CRITICAL));

        assertNull(f.getOriginalSeverity());
    }

    @Test
    void nullTargetIsIgnored() {
        Finding f = secret(Finding.Severity.CRITICAL);

        assertFalse(f.adjustSeverity(null));

        assertEquals(Finding.Severity.CRITICAL, f.getSeverity());
        assertNull(f.getOriginalSeverity());
    }

    @Test
    void leavingSuppressionClearsTheAiMarker() {
        Finding f = secret(Finding.Severity.CRITICAL);
        f.suppressByAi();
        assertEquals(Finding.Status.SUPRESSED, f.getStatus());
        assertEquals(Finding.SuppressedReason.FALSE_POSITIVE, f.getSuppressedReason());
        assertTrue(f.isSuppressedByAi());

        f.updateStatus(Finding.Status.EXISTING, null);

        assertFalse(f.isSuppressedByAi());
    }

    @Test
    void suppressionByAPersonClearsTheAiMarker() {
        Finding f = secret(Finding.Severity.CRITICAL);
        f.suppressByAi();

        f.suppress("ACCEPTED");

        assertFalse(f.isSuppressedByAi());
        assertEquals(Finding.SuppressedReason.ACCEPTED, f.getSuppressedReason());
    }

    @Test
    void inheritedSuppressionCarriesTheMarker() {
        Finding f = secret(Finding.Severity.CRITICAL);

        f.inheritSuppression(Finding.SuppressedReason.FALSE_POSITIVE, null, true);

        assertEquals(Finding.Status.SUPRESSED, f.getStatus());
        assertTrue(f.isSuppressedByAi());
    }

    @Test
    void overrideRestoresTheScannerSeverity() {
        Finding f = secret(Finding.Severity.CRITICAL);
        f.adjustSeverity(Finding.Severity.HIGH);

        f.overrideAi();

        assertEquals(Finding.Severity.CRITICAL, f.getSeverity());
        assertNull(f.getOriginalSeverity());
        assertTrue(f.isAiOverriddenByUser());
    }

    @Test
    void copiedAssessmentCarriesTheClassification() {
        Finding a = secret(Finding.Severity.CRITICAL);
        Finding b = secret(Finding.Severity.CRITICAL);
        a.setAiAssessment(Finding.AiVerificationGrade.TRUE_POSITIVE, 0.9, "r", "rec", "TEST_CREDENTIAL");

        b.copyAiVerificationFrom(a);

        assertEquals("TEST_CREDENTIAL", b.getAiClassification());
    }
}
