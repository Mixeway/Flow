package io.mixeway.mixewayflowapi.integrations.scanner.sast.service;

import io.mixeway.mixewayflowapi.db.entity.Finding;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** A SAST analysis and a Secrets analysis of one repository each report their own progress. */
class SastLlmProgressTest {

    @Test
    void sourcesOfOneRepositoryAreIndependent() {
        SastLlmProgress progress = new SastLlmProgress();
        progress.begin(5L, Finding.Source.SECRETS, 4);
        progress.advance(5L, Finding.Source.SECRETS);
        assertEquals(1, progress.get(5L, Finding.Source.SECRETS).analyzed());
        assertFalse(progress.get(5L, Finding.Source.SAST).active());
        assertFalse(progress.get(5L).active());           // the version without a source = SAST
    }

    @Test
    void queuingPreparingAndClearingOneSourceLeaveTheOtherAlone() {
        SastLlmProgress progress = new SastLlmProgress();
        progress.begin(5L, 3);
        progress.advance(5L);

        progress.queue(5L, Finding.Source.SECRETS);
        assertEquals(SastLlmProgress.Phase.QUEUED, progress.get(5L, Finding.Source.SECRETS).phase());
        progress.prepare(5L, Finding.Source.SECRETS);
        assertEquals(SastLlmProgress.Phase.PREPARING, progress.get(5L, Finding.Source.SECRETS).phase());
        progress.clear(5L, Finding.Source.SECRETS);

        assertFalse(progress.get(5L, Finding.Source.SECRETS).active());
        assertEquals(new SastLlmProgress.Snapshot(true, SastLlmProgress.Phase.ANALYZING, 1, 3),
                progress.get(5L, Finding.Source.SAST));
    }
}
