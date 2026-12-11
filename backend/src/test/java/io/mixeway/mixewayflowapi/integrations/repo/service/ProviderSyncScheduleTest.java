package io.mixeway.mixewayflowapi.integrations.repo.service;

import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProviderSyncScheduleTest {

    private final LocalDateTime now = LocalDateTime.of(2026, 12, 11, 15, 0);

    @Test
    void manualScheduleNeverRuns() {
        assertFalse(ProviderSyncSchedule.isDue(0, null, now));
        assertFalse(ProviderSyncSchedule.isDue(0, now.minusDays(30), now));
    }

    @Test
    void neverSyncedConnectionIsDue() {
        assertTrue(ProviderSyncSchedule.isDue(24, null, now));
    }

    @Test
    void connectionSyncsAgainOnceItsIntervalHasPassed() {
        assertFalse(ProviderSyncSchedule.isDue(24, now.minusHours(23), now));
        assertTrue(ProviderSyncSchedule.isDue(24, now.minusHours(24), now));
        assertTrue(ProviderSyncSchedule.isDue(1, now.minusMinutes(60), now));
    }

    @Test
    void onlyTheOfferedIntervalsAreAccepted() {
        assertTrue(ProviderSyncSchedule.isAllowed(0));
        assertTrue(ProviderSyncSchedule.isAllowed(168));
        assertFalse(ProviderSyncSchedule.isAllowed(2));
        assertFalse(ProviderSyncSchedule.isAllowed(-1));
    }
}
