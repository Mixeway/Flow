package io.mixeway.mixewayflowapi.db.entity;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A finding knows when it was fixed, suppressed and came back, and reports each change of its status.
 */
class FindingLifecycleTest {

    private final Finding finding = new Finding(null, null, null, null, null,
            "explanation", "src/App.java:1", Finding.Severity.HIGH, Finding.Source.SAST);

    @Test
    void disappearingFromTheScansMarksTheFindingResolved() {
        finding.updateStatus(Finding.Status.REMOVED, null);

        assertNotNull(finding.getResolvedAt());
        assertEquals(List.of(change(Finding.Status.NEW, Finding.Status.REMOVED)), changes());
    }

    @Test
    void comingBackAfterBeingFixedIsAReopening() {
        finding.updateStatus(Finding.Status.REMOVED, null);
        finding.updateStatus(Finding.Status.EXISTING, null);

        assertNull(finding.getResolvedAt());
        assertEquals(1, finding.getReopenCount());
        assertEquals(List.of(change(Finding.Status.NEW, Finding.Status.REMOVED),
                change(Finding.Status.REMOVED, Finding.Status.EXISTING)), changes());
    }

    @Test
    void suppressingRecordsWhenAndWhy() {
        finding.suppress("ACCEPTED", LocalDate.now().plusDays(30));

        assertNotNull(finding.getSuppressedAt());
        Finding.StatusChange change = finding.statusChanges().get(0);
        assertEquals(Finding.Status.SUPRESSED, change.to());
        assertEquals(Finding.SuppressedReason.ACCEPTED, change.suppressedReason());
    }

    @Test
    void liftingASuppressionIsNotAReopening() {
        finding.updateStatus(Finding.Status.SUPRESSED, Finding.SuppressedReason.WONT_FIX);
        finding.updateStatus(Finding.Status.EXISTING, null);

        assertNull(finding.getSuppressedAt());
        assertEquals(0, finding.getReopenCount());
    }

    @Test
    void keepingTheSameStatusChangesNothing() {
        finding.updateStatus(Finding.Status.NEW, null);
        finding.suppress("not a reason");

        assertTrue(finding.statusChanges().isEmpty());
        assertNull(finding.getResolvedAt());
        assertNull(finding.getSuppressedAt());
    }

    @Test
    void publishedChangesAreNotPublishedAgain() {
        finding.updateStatus(Finding.Status.REMOVED, null);
        finding.clearStatusChanges();

        assertTrue(finding.statusChanges().isEmpty());
    }

    @Test
    void beingReportedAgainUpdatesWhenTheFindingWasLastSeen() {
        finding.noteFindingDetected();

        assertNotNull(finding.getLastSeenAt());
    }

    private List<List<Finding.Status>> changes() {
        return finding.statusChanges().stream().map(change -> change(change.from(), change.to())).toList();
    }

    private static List<Finding.Status> change(Finding.Status from, Finding.Status to) {
        return List.of(from, to);
    }
}
