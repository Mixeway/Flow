package io.mixeway.mixewayflowapi.integrations.scanner.secrets.service;

import io.mixeway.mixewayflowapi.db.entity.CodeRepo;
import io.mixeway.mixewayflowapi.db.entity.CodeRepoBranch;
import io.mixeway.mixewayflowapi.db.entity.Finding;
import io.mixeway.mixewayflowapi.domain.finding.CreateFindingService;
import io.mixeway.mixewayflowapi.domain.finding.SecretAssessment;
import io.mixeway.mixewayflowapi.integrations.llm.service.LlmApiClient;
import io.mixeway.mixewayflowapi.integrations.llm.service.LlmConversationRecorder;
import io.mixeway.mixewayflowapi.integrations.scanner.sast.service.CodeSearchService;
import io.mixeway.mixewayflowapi.integrations.scanner.sast.service.SastLlmProgress;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.dto.SecretCandidate;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.service.SecretEvidence.PathClass;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.service.SecretEvidence.Place;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.service.SecretTriagePolicy.Verdict;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;

/**
 * Lets an LLM assess the secrets of a scan, once per distinct value. The model sees masked text only, unless the
 * administrator allowed raw values, and {@link SecretTriagePolicy} has the last word on its verdict.
 * No log message here may hold a value or anything a model wrote.
 */
@Service
@Log4j2
@RequiredArgsConstructor
public class SecretFindingVerificationService {

    static final int TOOL_BUDGET = 3;
    static final int CONTEXT_RADIUS = 15;
    static final int CONTEXT_PLACES = 5;
    /** Shorter lines are too common in ordinary text to be hidden wherever they appear. */
    private static final int MIN_HIDDEN_LINE_LENGTH = 8;

    private static final Set<PathClass> PRODUCTION_PATHS = EnumSet.of(PathClass.CI, PathClass.CONFIG, PathClass.CODE);
    /** Classes that lower nothing, so no second opinion is needed. */
    private static final Set<String> CAUTIOUS_CLASSES = Set.of("REAL_SECRET", "UNCERTAIN");

    private final LlmApiClient llmApiClient;
    private final CreateFindingService createFindingService;
    private final SastLlmProgress progress;
    private final CodeSearchService codeSearchService;
    private final SecretEvidenceBuilder evidenceBuilder;
    private final SecretContextReader contextReader;

    /** What the groups of one scan share; stopped tells that the batch is over and nothing more may be saved. */
    private record Scan(List<SecretCandidate> candidates, List<String> hiddenLines,
                        SecretMask.WithheldLines withheld, boolean rawValues, String repoDir, String repoName,
                        CodeRepoBranch branch, BooleanSupplier stopped) {}

    /** A finished conversation: the verdict and every message that led to it, the system message first. */
    private record Conversation(Verdict verdict, List<Map<String, Object>> messages) {}

    /** Assesses the values whose severity, as the scanner reported it, is configured for analysis. */
    public void verify(List<SecretCandidate> candidates, String repoDir, CodeRepo codeRepo, CodeRepoBranch branch) {
        Set<Finding.Severity> severities = llmApiClient.analysisSeverities(Finding.Source.SECRETS);
        List<SecretGroup> groups = SecretGroup.of(candidates).stream()
                .filter(group -> group.candidates().stream()
                        .anyMatch(candidate -> severities.contains(candidate.finding().getScannerSeverity())))
                .toList();
        long repoId = codeRepo.getId();
        progress.begin(repoId, Finding.Source.SECRETS, groups.size());
        if (groups.isEmpty()) {
            return;
        }

        ExecutorService pool = Executors.newFixedThreadPool(
                Math.max(1, Math.min(groups.size(), llmApiClient.scanConcurrency(Finding.Source.SECRETS))),
                SecretFindingVerificationService::daemonThread);
        try {
            HiddenLines hidden = hiddenLines(candidates, repoDir);
            Scan scan = new Scan(candidates, hidden.texts(),
                    SecretMask.WithheldLines.of(candidates, hidden.unreadable(), repoDir),
                    llmApiClient.sendsRawSecretValues(), repoDir, codeRepo.getName(), branch, pool::isShutdown);
            List<Callable<Void>> tasks = new ArrayList<>();
            for (SecretGroup group : groups) {
                int number = tasks.size() + 1;
                tasks.add(() -> {
                    assessAndSave(group, number, scan);
                    progress.advance(repoId, Finding.Source.SECRETS);
                    return null;
                });
            }
            // Cancels what is left when the time is up or the wait is interrupted.
            List<Future<Void>> results = pool.invokeAll(tasks,
                    llmApiClient.batchTimeoutMinutes(Finding.Source.SECRETS), TimeUnit.MINUTES);
            long cancelled = results.stream().filter(Future::isCancelled).count();
            if (cancelled > 0) {
                log.warn("[SecretVerification] Time limit reached [for: {}], {} of {} secrets were not assessed",
                        scan.repoName(), cancelled, groups.size());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            pool.shutdownNow();
        }
    }

    /** A worker that is still busy must not keep the application from stopping. */
    private static Thread daemonThread(Runnable task) {
        Thread thread = Executors.defaultThreadFactory().newThread(task);
        thread.setDaemon(true);
        return thread;
    }

    /** One version of a file in which the scanner reported lines. */
    private record FileVersion(String file, String commit) {}

    /** The texts to hide wherever they appear, and the candidates whose line gave none because it could not be read. */
    private record HiddenLines(List<String> texts, List<SecretCandidate> unreadable) {}

    /**
     * The lines of the candidates that have neither a value nor a matched text. Their numbers hold for the reported
     * commit only, so the text is what finds such a line where it has moved to.
     */
    private HiddenLines hiddenLines(List<SecretCandidate> candidates, String repoDir) {
        Map<FileVersion, List<SecretCandidate>> reported = candidates.stream()
                .filter(candidate -> SecretMask.knownText(candidate) == null)
                .collect(Collectors.groupingBy(candidate -> new FileVersion(candidate.file(), candidate.commit())));
        Set<String> texts = new LinkedHashSet<>();
        List<SecretCandidate> unreadable = new ArrayList<>();
        reported.forEach((version, inVersion) -> {
            Map<Integer, String> lines = contextReader.linesAt(repoDir, version.file(), version.commit(),
                    inVersion.stream().map(SecretCandidate::line).toList());
            for (SecretCandidate candidate : inVersion) {
                String line = lines.get(candidate.line());
                if (line == null) {
                    unreadable.add(candidate);
                } else if (line.trim().length() >= MIN_HIDDEN_LINE_LENGTH) {
                    texts.add(line.trim());
                }
            }
        });
        return new HiddenLines(List.copyOf(texts), unreadable);
    }

    private void assessAndSave(SecretGroup group, int number, Scan scan) {
        try {
            SecretMask mask = SecretMask.of(group, scan.candidates(), scan.hiddenLines(), scan.withheld(), scan.rawValues());
            SecretEvidence evidence = evidenceBuilder.build(group, scan.repoDir(), mask);
            Optional<SecretAssessment> assessment = SecretTriagePolicy.decideWithoutLlm(evidence)
                    .or(() -> askTheModel(group, number, evidence, mask, scan));
            if (assessment.isPresent() && !scan.stopped().getAsBoolean() && !Thread.currentThread().isInterrupted()) {
                createFindingService.saveSecretAssessment(scan.branch(), group.rows(),
                        withoutValues(assessment.get(), mask));
            }
        } catch (Exception | StackOverflowError e) {
            // A stack overflow is what a hostile search pattern of the model ends in.
            log.warn("[SecretVerification] Secret {} was not assessed [for: {}]: {}",
                    number, scan.repoName(), e.getClass().getSimpleName());
        }
    }

    private static SecretAssessment withoutValues(SecretAssessment assessment, SecretMask mask) {
        return new SecretAssessment(assessment.classification(), assessment.confidence(),
                mask.redactForStorage(assessment.reasoning()), mask.redactForStorage(assessment.recommendation()));
    }

    // The conversation

    private Optional<SecretAssessment> askTheModel(SecretGroup group, int number, SecretEvidence evidence,
                                                   SecretMask mask, Scan scan) {
        // Without a begun conversation the recorder writes nothing, so raw values never reach its files.
        if (!scan.rawValues()) {
            beginRecording(group, number, mask, scan);
        }
        SecretAssessment assessment = null;
        try {
            assessment = converse(group, evidence, mask, scan)
                    .map(conversation -> SecretTriagePolicy.conclude(conversation.verdict(),
                            isConfirmed(conversation, mask), evidence,
                            SecretCitations.resolve(conversation.verdict().evidence(), scan.repoDir())))
                    .orElse(null);
            return Optional.ofNullable(assessment);
        } finally {
            LlmConversationRecorder.finish(assessment == null ? null : assessment.classification().name(),
                    assessment == null ? null : assessment.confidence());
        }
    }

    private static void beginRecording(SecretGroup group, int number, SecretMask mask, Scan scan) {
        SecretCandidate first = group.candidates().get(0);
        String vulnerability = first.finding().getVulnerability() == null
                ? null : first.finding().getVulnerability().getName();
        LlmConversationRecorder.begin(scan.repoName(), "secret-" + number, first.ruleId(), vulnerability,
                mask.redact(first.file()), first.line());
    }

    /** Lets the model use the tools within the budget; empty when it gives no usable verdict. */
    private Optional<Conversation> converse(SecretGroup group, SecretEvidence evidence, SecretMask mask, Scan scan) {
        List<Map<String, Object>> messages = new ArrayList<>();
        messages.add(message("system", SecretTriagePrompts.ASSESSMENT));
        messages.add(message("user", openingMessage(group, evidence, mask, scan)));
        int toolCalls = 0;
        boolean repaired = false;
        while (!scan.stopped().getAsBoolean()) {
            String content = chat(messages);
            if (content.isBlank()) {
                return Optional.empty();
            }
            messages.add(message("assistant", mask.redact(content)));
            SecretTriageAnswer answer = SecretTriageAnswer.of(content);
            if (answer.isFinal()) {
                return Optional.of(new Conversation(answer.verdict(), messages));
            }
            if (answer.asksForATool() && toolCalls < TOOL_BUDGET) {
                toolCalls++;
                String result = "Result of " + answer.action() + ":\n" + runTool(answer, mask, scan.repoDir());
                messages.add(message("user", toolCalls < TOOL_BUDGET
                        ? result : result + "\n\n" + SecretTriagePrompts.VERDICT_REQUIRED));
            } else if (!repaired) {
                repaired = true;
                messages.add(message("user", toolCalls < TOOL_BUDGET ? SecretTriagePrompts.REPAIR
                        : SecretTriagePrompts.REPAIR + " " + SecretTriagePrompts.VERDICT_REQUIRED));
            } else {
                return Optional.empty();
            }
        }
        return Optional.empty();
    }

    private String openingMessage(SecretGroup group, SecretEvidence evidence, SecretMask mask, Scan scan) {
        Set<String> seen = new HashSet<>();
        String context = evidence.places().stream()
                .sorted(Comparator.comparing((Place place) -> !PRODUCTION_PATHS.contains(place.pathClass())))
                .filter(place -> seen.add(place.file() + ":" + place.line()))
                .limit(CONTEXT_PLACES)
                // Masked by the reader, which needs the whole file for it.
                .map(place -> contextReader.around(scan.repoDir(), place, evidence.inHead(), CONTEXT_RADIUS, mask))
                .collect(Collectors.joining("\n\n"));
        return mask.redact(SecretTriagePrompts.evidence(group, evidence, mask::redact)) + "\nCONTEXT\n" + context;
    }

    /** The result as the model may see it. */
    private String runTool(SecretTriageAnswer answer, SecretMask mask, String repoDir) {
        return switch (answer.action()) {
            case "search_repo" -> {
                String pattern = answer.text("pattern");
                String revealed = mask.reveal(pattern);
                String hits = codeSearchService.searchRepo(repoDir, revealed, answer.text("path_glob"));
                // An empty result repeats the pattern, where quoting may have split the value.
                yield mask.redactHits(revealed.equals(pattern) ? hits : hits.replace(revealed, pattern));
            }
            case "read_file" -> {
                // The code search trims the path as well: both calls must mean the same file.
                String path = answer.text("path").trim();
                yield mask.redactLines(path, codeSearchService.readFile(repoDir, path,
                        answer.number("start_line"), answer.number("end_line")));
            }
            default -> mask.redact(codeSearchService.findFiles(repoDir, answer.text("glob")));
        };
    }

    // The second opinion

    /** Whether the verdict may stand: a class that lowers the finding needs the reviewer's explicit agreement. */
    private boolean isConfirmed(Conversation conversation, SecretMask mask) {
        Verdict verdict = conversation.verdict();
        if (CAUTIOUS_CLASSES.contains(verdict.classification().toUpperCase(Locale.ROOT))) {
            return true;
        }
        List<Map<String, Object>> messages = conversation.messages();
        // The last message is the verdict itself; all of them were masked when they were added.
        String exchange = messages.subList(2, messages.size() - 1).stream()
                .map(message -> "[" + message.get("role") + "]\n" + message.get("content"))
                .collect(Collectors.joining("\n\n"));
        String content = chat(List.of(
                message("system", SecretTriagePrompts.PEER_REVIEW),
                message("user", messages.get(1).get("content")
                        + "\n\nCONVERSATION\n" + (exchange.isEmpty() ? "The verdict was given at once." : exchange)
                        + "\n\n" + mask.redact(SecretTriagePrompts.proposal(verdict)))));
        return SecretTriageAnswer.of(content).agrees();
    }

    /** The answer's text, empty when there is none. */
    private String chat(List<Map<String, Object>> messages) {
        LlmApiClient.LlmResponse response =
                llmApiClient.chatCompletion(List.copyOf(messages), true, Finding.Source.SECRETS);
        return response == null || response.isEmpty() ? "" : response.content();
    }

    private static Map<String, Object> message(String role, String content) {
        return Map.of("role", role, "content", content);
    }
}
