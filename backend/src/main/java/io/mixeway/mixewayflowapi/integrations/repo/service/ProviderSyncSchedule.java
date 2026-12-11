package io.mixeway.mixewayflowapi.integrations.repo.service;

import java.time.LocalDateTime;
import java.util.Set;

/**
 * How often a saved repository connection is allowed to sync, and whether that time has come.
 * The same hours are offered in the Repository providers tab.
 */
public final class ProviderSyncSchedule {

    public static final int DEFAULT_HOURS = 24;

    /** {@code 0} turns the schedule off. The other values are the intervals the UI can pick. */
    public static final Set<Integer> ALLOWED_HOURS = Set.of(0, 1, 6, 12, 24, 72, 168);

    private ProviderSyncSchedule() {
    }

    public static boolean isAllowed(int hours) {
        return ALLOWED_HOURS.contains(hours);
    }

    /**
     * A connection is due when its schedule is on and the last successful sync is at least
     * one interval ago. A connection that has never synced successfully is due immediately.
     */
    public static boolean isDue(int syncIntervalHours, LocalDateTime lastSyncDate, LocalDateTime now) {
        if (syncIntervalHours <= 0) {
            return false;
        }
        return lastSyncDate == null || !lastSyncDate.plusHours(syncIntervalHours).isAfter(now);
    }
}
