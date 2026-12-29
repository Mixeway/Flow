package io.mixeway.mixewayflowapi.integrations.scanner.sast.service;

import io.mixeway.mixewayflowapi.db.entity.Finding;
import org.springframework.stereotype.Component;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * In-process state of the LLM analyses, one per repository and source (SAST or SECRETS): waiting in the queue,
 * preparing (clone + scan), then a counter of findings already reviewed by the LLM.
 * Lives only for the duration of one analysis in this JVM.
 */
@Component
public class SastLlmProgress {

    public enum Phase {
        IDLE,
        QUEUED,
        PREPARING,
        ANALYZING
    }

    public record Snapshot(boolean active, Phase phase, int analyzed, int total) {
        public static Snapshot idle() {
            return new Snapshot(false, Phase.IDLE, 0, 0);
        }
    }

    private static final class Progress {
        private final Phase phase;
        private final int total;
        private final AtomicInteger analyzed = new AtomicInteger();

        private Progress(Phase phase, int total) {
            this.phase = phase;
            this.total = total;
        }
    }

    private record Key(long repoId, Finding.Source source) {
    }

    private final ConcurrentHashMap<Key, Progress> byAnalysis = new ConcurrentHashMap<>();

    public void queue(long repoId) {
        queue(repoId, Finding.Source.SAST);
    }

    public void queue(long repoId, Finding.Source source) {
        byAnalysis.putIfAbsent(new Key(repoId, source), new Progress(Phase.QUEUED, 0));
    }

    public void prepare(long repoId) {
        prepare(repoId, Finding.Source.SAST);
    }

    public void prepare(long repoId, Finding.Source source) {
        byAnalysis.put(new Key(repoId, source), new Progress(Phase.PREPARING, 0));
    }

    public void begin(long repoId, int total) {
        begin(repoId, Finding.Source.SAST, total);
    }

    public void begin(long repoId, Finding.Source source, int total) {
        if (total <= 0) {
            byAnalysis.remove(new Key(repoId, source));
            return;
        }
        byAnalysis.put(new Key(repoId, source), new Progress(Phase.ANALYZING, total));
    }

    public void advance(long repoId) {
        advance(repoId, Finding.Source.SAST);
    }

    public void advance(long repoId, Finding.Source source) {
        Progress progress = byAnalysis.get(new Key(repoId, source));
        if (progress != null) {
            progress.analyzed.incrementAndGet();
        }
    }

    public void clear(long repoId) {
        clear(repoId, Finding.Source.SAST);
    }

    public void clear(long repoId, Finding.Source source) {
        byAnalysis.remove(new Key(repoId, source));
    }

    public Snapshot get(long repoId) {
        return get(repoId, Finding.Source.SAST);
    }

    public Snapshot get(long repoId, Finding.Source source) {
        Progress progress = byAnalysis.get(new Key(repoId, source));
        if (progress == null) {
            return Snapshot.idle();
        }
        int analyzed = Math.min(progress.analyzed.get(), progress.total);
        return new Snapshot(true, progress.phase, analyzed, progress.total);
    }
}
