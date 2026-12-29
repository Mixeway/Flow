package io.mixeway.mixewayflowapi.domain.finding;

import io.mixeway.mixewayflowapi.db.entity.*;
import io.mixeway.mixewayflowapi.db.projection.SuppressedFindingProjection;
import io.mixeway.mixewayflowapi.db.repository.CodeRepoRepository;
import io.mixeway.mixewayflowapi.db.repository.FindingRepository;
import io.mixeway.mixewayflowapi.domain.coderepo.UpdateCodeRepoService;
import io.mixeway.mixewayflowapi.domain.component.GetOrCreateComponentService;
import io.mixeway.mixewayflowapi.domain.jira.JiraTicketLifecycleService;
import io.mixeway.mixewayflowapi.domain.jira.NewFindingsEvent;
import io.mixeway.mixewayflowapi.domain.suppressrule.CheckSuppressRuleService;
import io.mixeway.mixewayflowapi.domain.vulnerability.GetOrCreateVulnerabilityService;
import io.mixeway.mixewayflowapi.integrations.scanner.cloud_scanner.dto.CloudIssueReport;
import io.mixeway.mixewayflowapi.integrations.scanner.cloud_scanner.dto.CloudScannerReport;
import io.mixeway.mixewayflowapi.integrations.scanner.iac.dto.KicsReport;
import io.mixeway.mixewayflowapi.integrations.scanner.sast.dto.BearerScanSecurity;
import io.mixeway.mixewayflowapi.integrations.scanner.sast.dto.CodeScanningAlert;
import io.mixeway.mixewayflowapi.integrations.scanner.sast.dto.Item;
import io.mixeway.mixewayflowapi.integrations.scanner.sca.dto.DependabotAlert;
import io.mixeway.mixewayflowapi.integrations.scanner.sca.dto.GrypeReport;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.dto.Secret;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.dto.SecretScanningAlert;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.dto.SecretScanningOccurrence;
import jakarta.transaction.Transactional;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.hibernate.Hibernate;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Log4j2
public class CreateFindingService {
    private static final String AI_FALSE_POSITIVE_COMMENT = "Assessed and suppressed by AI";
    private static final String AI_REOPENED_COMMENT =
            "Reopened by AI: a re-assessment no longer considers this a false positive";
    private static final String REOPENED_BY_PERSON_COMMENT =
            "Reopened: a person re-activated this secret against the AI assessment";

    private final FindingRepository findingRepository;
    private final GetOrCreateVulnerabilityService getOrCreateVulnerabilityService;
    private final CheckSuppressRuleService checkSuppressRuleService;
    private final GetOrCreateComponentService getOrCreateComponentService;
    private final UpdateCodeRepoService updateCodeRepoService;
    private final CodeRepoRepository codeRepoRepository;
    private final JiraTicketLifecycleService jiraTicketLifecycleService;
    private final ApplicationEventPublisher eventPublisher;

    @Transactional
    public void saveFindings(List<Finding> newFindings, CodeRepoBranch repoWhereFindingWasFound, CodeRepo repoInWhichFindingWasFound, Finding.Source source, CloudSubscription cloudSubscription) {
        // Before merging: secrets are told apart by their fingerprint.
        for (Finding newFinding : newFindings) {
            if (newFinding.getFingerprint() == null) {
                newFinding.identifyBy(FindingFingerprint.of(newFinding));
            }
        }
        newFindings = mergeFindings(newFindings, source);
        List<Finding> existingFindings;

        // Handle different types of findings based on source
        if (source == Finding.Source.CLOUD_SCANNER || source == Finding.Source.CLOUD_ISSUE) {
            existingFindings = findingRepository.findBySourceAndCloudSubscription(source, cloudSubscription);
        } else {
            existingFindings = findingRepository.findBySourceAndCodeRepoBranchAndCodeRepo(source, repoWhereFindingWasFound, repoInWhichFindingWasFound);
        }

        // A suppression is a decision about a vulnerability at a location in the repository, not about
        // one branch: whatever was reviewed on a feature branch has to stay suppressed after the merge.
        RepoSuppressions repoSuppressions = loadRepoSuppressions(repoInWhichFindingWasFound);
        Map<String, Long> scannedPerIdentity = newFindings.stream()
                .map(this::identityKey)
                .filter(java.util.Objects::nonNull)
                .collect(Collectors.groupingBy(identity -> identity, Collectors.counting()));
        ScanContext context = new ScanContext(repoInWhichFindingWasFound, repoSuppressions, scannedPerIdentity,
                loadAssessedSecrets(source, repoInWhichFindingWasFound),
                new AtomicInteger(), new AtomicInteger(), new ArrayList<>());

        // Update or create new findings; what is left of the branch's rows was not reported.
        Collection<Finding> unreportedRows = source == Finding.Source.SECRETS
                ? saveSecrets(newFindings, existingFindings, context)
                : saveByLocation(newFindings, existingFindings, context);
        List<Finding> findingsForJira = context.findingsForJira();

        // Publish event for auto JIRA ticket creation (processed after transaction commits)
        // Includes both NEW findings and EXISTING findings without a JIRA ticket
        if (!findingsForJira.isEmpty()) {
            List<Long> findingIds = findingsForJira.stream()
                    .map(Finding::getId)
                    .collect(Collectors.toList());
            eventPublisher.publishEvent(new NewFindingsEvent(findingIds));
        }

        // Mark remaining existing findings as REMOVED
        for (Finding remainingFinding : unreportedRows) {
            if (remainingFinding.getStatus() != Finding.Status.SUPRESSED) {
                remainingFinding.updateStatus(Finding.Status.REMOVED, null);
                findingRepository.saveAndFlush(remainingFinding);
                jiraTicketLifecycleService.onFindingRemoved(remainingFinding);
            }
        }
        if (repoInWhichFindingWasFound != null) {
            log.info("[Finding Service] Saved {} findings for {}. Source: {}", newFindings.size(), repoInWhichFindingWasFound.getName(), source.toString());
            if (context.relocatedFindings().get() > 0) {
                log.info("[Finding Service] {} finding(s) in {} recognised at a new line of the same file. Source: {}",
                        context.relocatedFindings().get(), repoInWhichFindingWasFound.getName(), source);
            }
            if (context.inheritedSuppressions().get() > 0) {
                log.info("[Finding Service] {} finding(s) in {} inherited a suppression made on another branch. Source: {}",
                        context.inheritedSuppressions().get(), repoInWhichFindingWasFound.getName(), source);
            }
        } else {
            log.info("[Finding Service] Saved {} findings. Source: {}", newFindings.size(), source.toString());
        }

    }

    /** What handling one finding of a scan needs to know about the whole scan, and what it adds to it. */
    private record ScanContext(CodeRepo codeRepo, RepoSuppressions repoSuppressions,
                               Map<String, Long> scannedPerIdentity, Map<String, List<Finding>> assessedSecrets,
                               AtomicInteger inheritedSuppressions, AtomicInteger relocatedFindings,
                               List<Finding> findingsForJira) {
    }

    /**
     * Secrets are paired with their rows by value first, see {@link SecretFindingMatcher}.
     *
     * @return the rows the scan did not report
     */
    private Collection<Finding> saveSecrets(List<Finding> scanned, List<Finding> rows, ScanContext context) {
        SecretFindingMatcher.Match match = SecretFindingMatcher.match(scanned, rows);
        for (Finding newFinding : scanned) {
            Finding existingFinding = match.paired().get(newFinding);
            if (existingFinding == null) {
                saveNewFinding(newFinding, context);
                continue;
            }
            if (match.relocated().contains(newFinding)) {
                relocate(existingFinding, newFinding, context);
            }
            updateKnownFinding(existingFinding, newFinding, context);
        }
        return match.unmatchedRows();
    }

    /**
     * Every other finding is paired with the row at its location, or with the one whose code moved there.
     *
     * @return the rows the scan did not report
     */
    private Collection<Finding> saveByLocation(List<Finding> scanned, List<Finding> rows, ScanContext context) {
        // Create a map for quick lookup of existing findings by key (vulnerability, severity, location)
        var existingFindingsMap = rows.stream()
                .collect(Collectors.toMap(this::findingKey, finding -> finding));
        // Edits elsewhere in a file move a finding to another line; it is still the same finding.
        Map<Finding, Finding> movedFindings = findMovedFindings(scanned, existingFindingsMap);

        for (Finding newFinding : scanned) {
            Finding existingFinding = existingFindingsMap.remove(findingKey(newFinding));
            if (existingFinding == null && movedFindings.containsKey(newFinding)) {
                existingFinding = movedFindings.get(newFinding);
                existingFindingsMap.remove(findingKey(existingFinding));
                relocate(existingFinding, newFinding, context);
            }
            if (existingFinding != null) {
                updateKnownFinding(existingFinding, newFinding, context);
            } else {
                saveNewFinding(newFinding, context);
            }
        }
        return existingFindingsMap.values();
    }

    private void relocate(Finding existingFinding, Finding newFinding, ScanContext context) {
        existingFinding.relocate(newFinding.getLocation(), newFinding.getExplanation());
        context.relocatedFindings().incrementAndGet();
    }

    /** The scan reports a finding the branch already has a row for. */
    private void updateKnownFinding(Finding existingFinding, Finding newFinding, ScanContext context) {
        existingFinding.identifyBy(newFinding.getFingerprint());
        existingFinding.identifyValueBy(newFinding.getValueFingerprint());
        // Before inheriting: the verdict the row has after this scan decides what may be inherited.
        if (newFinding.getSource() == Finding.Source.SECRETS) {
            reconcileSecretAssessment(existingFinding, context);
        } else {
            existingFinding.copyAiVerificationFrom(newFinding);
        }
        if (existingFinding.getStatus() != Finding.Status.SUPRESSED) {
            existingFinding.updateStatus(Finding.Status.EXISTING, null);
            // The finding was already known on this branch when the same one got suppressed on another.
            if (inheritSuppressionAtSameLocation(existingFinding, context.repoSuppressions())) {
                context.inheritedSuppressions().incrementAndGet();
                jiraTicketLifecycleService.onFindingSuppressed(existingFinding);
            }
        }
        applyAssessmentEffects(existingFinding);
        existingFinding.noteFindingDetected();  // Ensure updatedDate is always updated
        findingRepository.saveAndFlush(existingFinding);
        // Include existing findings without a JIRA ticket (e.g. JIRA integration enabled after scans started)
        if (existingFinding.getStatus() == Finding.Status.EXISTING
                && (existingFinding.getJiraTicketKey() == null || existingFinding.getJiraTicketKey().isBlank())) {
            context.findingsForJira().add(existingFinding);
        }
    }

    /** The scan reports a finding the branch has no row for. */
    private void saveNewFinding(Finding newFinding, ScanContext context) {
        // Auto-suppress across branches: if (repo, vuln, location) is already SUPRESSED in any branch, inherit that state
        newFinding.updateStatus(Finding.Status.NEW, null);
        if (newFinding.getSource() == Finding.Source.SECRETS) {
            reconcileSecretAssessment(newFinding, context);
        }
        if (inheritSuppressionAtSameLocation(newFinding, context.repoSuppressions())
                || inheritSuppressionOfMovedCode(newFinding, context.codeRepo(), context.repoSuppressions(), context.scannedPerIdentity())) {
            context.inheritedSuppressions().incrementAndGet();
        }
        applyAssessmentEffects(newFinding);
        Finding savedFinding = findingRepository.saveAndFlush(newFinding);
        checkSuppressRuleService.validate(savedFinding);
        if (savedFinding.getStatus() == Finding.Status.NEW) {
            context.findingsForJira().add(savedFinding);
        }
    }

    /** The assessed secrets of the repository by vulnerability and value; empty for every other source. */
    private Map<String, List<Finding>> loadAssessedSecrets(Finding.Source source, CodeRepo codeRepo) {
        if (source != Finding.Source.SECRETS || codeRepo == null) {
            return Map.of();
        }
        return findingRepository.findAssessedSecretsInRepo(codeRepo).stream()
                .filter(finding -> identityKey(finding) != null)
                .collect(Collectors.groupingBy(this::identityKey));
    }

    /**
     * An assessment belongs to the secret's value. A row on another branch follows the default branch's
     * assessment of its value, a person's override included; otherwise a row not yet assessed takes the
     * assessment its value already has on its own branch.
     */
    private void reconcileSecretAssessment(Finding row, ScanContext context) {
        String identity = identityKey(row);
        if (identity == null) {
            return;
        }
        List<Finding> assessed = context.assessedSecrets().getOrDefault(identity, List.of());
        if (assessed.isEmpty()) {
            return;
        }
        CodeRepoBranch defaultBranch = context.codeRepo().getDefaultBranch();
        Finding origin = isSameBranch(row.getCodeRepoBranch(), defaultBranch)
                ? null
                : bestAssessedOn(assessed, defaultBranch);
        if (origin == null && row.getAiVerificationGrade() == Finding.AiVerificationGrade.NOT_VERIFIED) {
            origin = bestAssessedOn(assessed, row.getCodeRepoBranch());
        }
        if (origin == null) {
            return;
        }
        row.copyAiVerificationFrom(origin);
        if (origin.isAiOverriddenByUser()) {
            takeOverOverride(row);
        }
    }

    /**
     * A person's re-activation of a value reaches its other rows: what the AI did to them is undone, the
     * suppression it made and the severity it lowered. A suppression made by a person stays.
     */
    static void takeOverOverride(Finding row) {
        Finding.Severity previous = row.getSeverity();
        row.overrideAi();
        if (row.getSeverity() != previous) {
            row.addComment(new Comment(severityRestoredComment(row), row));
        }
        if (row.isSuppressedByAi()) {
            row.updateStatus(Finding.Status.EXISTING, null);
            addCommentOnce(row, REOPENED_BY_PERSON_COMMENT);
        }
    }

    private static String severityRestoredComment(Finding finding) {
        return "AI assessment changed — severity restored to " + finding.getSeverity();
    }

    /**
     * The row speaking for a value on a branch: one a person re-activated against the AI first, as that decision
     * outweighs the AI's; then one still reported before a removed one; then the latest updated.
     */
    private static Finding bestAssessedOn(List<Finding> assessed, CodeRepoBranch branch) {
        return assessed.stream()
                .filter(finding -> isSameBranch(finding.getCodeRepoBranch(), branch))
                .max(Comparator.<Finding, Boolean>comparing(Finding::isAiOverriddenByUser)
                        .thenComparing(finding -> finding.getStatus() != Finding.Status.REMOVED)
                        .thenComparing(Finding::getUpdatedDate, Comparator.nullsFirst(Comparator.naturalOrder())))
                .orElse(null);
    }

    private static boolean isSameBranch(CodeRepoBranch first, CodeRepoBranch second) {
        return first != null && second != null && Objects.equals(first.getId(), second.getId());
    }

    /**
     * Pairs findings the scan reports at a location where the branch had none with the known finding
     * they are: same vulnerability, severity and fingerprint, and no longer reported where it used to be.
     * A pair is made only when it is the single possibility on both sides; identical code flagged twice
     * in a file cannot be told apart, and guessing could hand a suppression to the wrong occurrence.
     */
    private Map<Finding, Finding> findMovedFindings(List<Finding> scanned, Map<String, Finding> knownByKey) {
        Set<String> scannedKeys = scanned.stream().map(this::findingKey).collect(Collectors.toSet());
        Map<String, List<Finding>> appeared = scanned.stream()
                .filter(finding -> !knownByKey.containsKey(findingKey(finding)) && movedKey(finding) != null)
                .collect(Collectors.groupingBy(this::movedKey));
        Map<String, List<Finding>> disappeared = knownByKey.values().stream()
                .filter(finding -> !scannedKeys.contains(findingKey(finding)) && movedKey(finding) != null)
                .collect(Collectors.groupingBy(this::movedKey));

        // Scanned findings have no id yet and would all be equal to each other.
        Map<Finding, Finding> moved = new IdentityHashMap<>();
        appeared.forEach((identity, findings) -> {
            if (findings.size() != 1) {
                return;
            }
            List<Finding> candidates = disappeared.getOrDefault(identity, List.of());
            // A finding removed long ago may have left a row behind; the one still alive is the one that moved.
            List<Finding> alive = candidates.stream().filter(finding -> finding.getStatus() != Finding.Status.REMOVED).toList();
            if (alive.size() == 1) {
                moved.put(findings.get(0), alive.get(0));
            } else if (alive.isEmpty() && candidates.size() == 1) {
                moved.put(findings.get(0), candidates.get(0));
            }
        });
        return moved;
    }

    private String movedKey(Finding finding) {
        String fingerprint = FindingFingerprint.of(finding);
        if (fingerprint == null || finding.getVulnerability() == null) {
            return null;
        }
        return finding.getVulnerability().getId() + "|" + finding.getScannerSeverity() + "|" + fingerprint;
    }

    /** Suppressions in force in the repository: by vulnerability and location, and by vulnerability and fingerprint. */
    private record RepoSuppressions(Map<String, List<SuppressedFindingProjection>> byLocation,
                                    Map<String, SuppressedFindingProjection> byFingerprint) {
    }

    private RepoSuppressions loadRepoSuppressions(CodeRepo codeRepo) {
        RepoSuppressions suppressions = new RepoSuppressions(new HashMap<>(), new HashMap<>());
        if (codeRepo == null) {
            return suppressions;
        }
        LocalDate today = LocalDate.now();
        for (SuppressedFindingProjection suppressed : findingRepository.findSuppressedInRepo(codeRepo)) {
            if (isInForce(suppressed.getSuppressedReason(), suppressed.getSuppressedUntil(), today)) {
                // All of them: secrets on one line are told apart only once there is a finding to compare with.
                suppressions.byLocation()
                        .computeIfAbsent(suppressed.getVulnerabilityId() + "|" + suppressed.getLocation(), key -> new ArrayList<>())
                        .add(suppressed);
                if (suppressed.getFingerprint() != null) {
                    suppressions.byFingerprint().merge(suppressed.getVulnerabilityId() + "|" + suppressed.getFingerprint(), suppressed,
                            CreateFindingService::preferPersons);
                }
            }
        }
        return suppressions;
    }

    /** A person's decision outweighs the AI's, which a finding whose AI verdict was overridden would not take over. */
    private static SuppressedFindingProjection preferPersons(SuppressedFindingProjection kept, SuppressedFindingProjection other) {
        return Boolean.TRUE.equals(kept.getSuppressedByAi()) && !Boolean.TRUE.equals(other.getSuppressedByAi()) ? other : kept;
    }

    /**
     * Takes over a suppression in force elsewhere, along with who made it. The AI's suppression is not
     * passed on to a finding a person re-activated against the AI's verdict, nor to one whose own
     * assessment holds it real: the AI would reopen it at once, and the next scan would suppress it again.
     *
     * @return true when the finding took the suppression over
     */
    private static boolean inheritUnlessAiIsOverruled(Finding finding, Finding.SuppressedReason reason,
                                                   LocalDate until, boolean madeByAi) {
        if (madeByAi && (finding.isAiOverriddenByUser() || isAssessedAsReal(finding))) {
            return false;
        }
        finding.inheritSuppression(reason, until, madeByAi);
        return true;
    }

    private boolean inheritSuppressionAtSameLocation(Finding finding, RepoSuppressions repoSuppressions) {
        if (finding.getVulnerability() == null) {
            return false;
        }
        SuppressedFindingProjection suppressed = repoSuppressions.byLocation()
                .getOrDefault(finding.getVulnerability().getId() + "|" + finding.getLocation(), List.of())
                .stream()
                .filter(candidate -> FindingFingerprint.isSameValue(finding, candidate.getFingerprint()))
                .reduce(CreateFindingService::preferPersons)
                .orElse(null);
        if (suppressed == null) {
            return false;
        }
        return inheritUnlessAiIsOverruled(finding, suppressed.getSuppressedReason(), suppressed.getSuppressedUntil(),
                Boolean.TRUE.equals(suppressed.getSuppressedByAi()));
    }

    /**
     * A merge usually shifts line numbers, so the finding reviewed on the feature branch shows up on the
     * target branch at another line of the same file. It is recognised by its fingerprint - the flagged
     * content being identical. When the scan reports that content more than once in the file there is no
     * telling which occurrence was reviewed, so none of them inherits the suppression.
     */
    private boolean inheritSuppressionOfMovedCode(Finding finding, CodeRepo codeRepo, RepoSuppressions repoSuppressions,
                                                  Map<String, Long> scannedPerIdentity) {
        String identity = identityKey(finding);
        if (codeRepo == null || identity == null || scannedPerIdentity.getOrDefault(identity, 0L) != 1L) {
            return false;
        }
        SuppressedFindingProjection sameFingerprint = repoSuppressions.byFingerprint().get(identity);
        if (sameFingerprint != null) {
            return inheritUnlessAiIsOverruled(finding, sameFingerprint.getSuppressedReason(), sameFingerprint.getSuppressedUntil(),
                    Boolean.TRUE.equals(sameFingerprint.getSuppressedByAi()));
        }
        if (!FindingFingerprint.LINE_BASED_SOURCES.contains(finding.getSource())) {
            return false;
        }
        // Findings suppressed before fingerprints were stored are recognised by their explanation.
        String file = FindingFingerprint.fileOf(finding.getLocation());
        LocalDate today = LocalDate.now();
        for (Finding suppressed : findingRepository.findSuppressedWithSameExplanation(
                codeRepo, finding.getVulnerability(), finding.getSource(), finding.getExplanation())) {
            if (file != null && file.equals(FindingFingerprint.fileOf(suppressed.getLocation()))
                    && isInForce(suppressed.getSuppressedReason(), suppressed.getSuppressedUntil(), today)
                    && inheritUnlessAiIsOverruled(finding, suppressed.getSuppressedReason(), suppressed.getSuppressedUntil(),
                            suppressed.isSuppressedByAi())) {
                return true;
            }
        }
        return false;
    }

    /** A temporary suppression expires on its end date, when the scheduler re-activates the finding. */
    private static boolean isInForce(Finding.SuppressedReason reason, LocalDate suppressedUntil, LocalDate today) {
        return reason != null && (suppressedUntil == null || suppressedUntil.isAfter(today));
    }

    /** What a finding is regardless of its line: vulnerability and fingerprint. Null without a fingerprint. */
    private String identityKey(Finding finding) {
        if (finding.getFingerprint() == null || finding.getVulnerability() == null) {
            return null;
        }
        return finding.getVulnerability().getId() + "|" + finding.getFingerprint();
    }

    /**
     * Immediately persists AI verification fields for a single SAST finding identified by its
     * branch + location. Called after each item is verified so that restarts don't discard
     * already-completed verdicts.
     */
    @Transactional
    public void saveAiVerificationForSastItem(String location, CodeRepoBranch codeRepoBranch,
            Finding.AiVerificationGrade grade, Double confidence, String reasoning, String recommendation) {
        saveAiVerification(location, codeRepoBranch, Finding.Source.SAST, grade, confidence, reasoning, recommendation);
    }

    /**
     * Immediately persists AI verification fields for a single finding identified by
     * branch + location + source.
     */
    @Transactional
    public void saveAiVerification(String location, CodeRepoBranch codeRepoBranch, Finding.Source source,
            Finding.AiVerificationGrade grade, Double confidence, String reasoning, String recommendation) {
        if (grade == null || grade == Finding.AiVerificationGrade.NOT_VERIFIED) {
            return;
        }
        List<Finding> findings = findingRepository.findByBranchAndLocationAndSourceExcludingStatus(
                codeRepoBranch, location, source, Finding.Status.REMOVED);
        for (Finding finding : findings) {
            finding.setAiVerification(grade, confidence, reasoning, recommendation);
            applyAiFalsePositive(finding);
            findingRepository.save(finding);
        }
        if (!findings.isEmpty()) {
            log.debug("[Finding Service] Intermediate AI save: {} finding(s) at {} source={} grade={} confidence={}",
                    findings.size(), location, source, grade, confidence);
        }
    }

    /** What identifies the rows of a scanned secret when its assessment is saved. */
    public record SecretRow(Long vulnerabilityId, String fingerprint, String location) {
        public static SecretRow of(Finding scanned) {
            return new SecretRow(scanned.getVulnerability() == null ? null : scanned.getVulnerability().getId(),
                    scanned.getFingerprint(), scanned.getLocation());
        }
    }

    /**
     * Records the assessment on the branch's rows of the assessed secrets and applies what it means for them.
     * It never creates a finding, and leaves removed ones alone.
     *
     * @return the number of rows updated
     */
    @Transactional
    public int saveSecretAssessment(CodeRepoBranch branch, List<SecretRow> rows, SecretAssessment assessment) {
        Set<Finding> findings = findRowsOfSecrets(branch, rows);
        SecretClassification classification = assessment.classification();
        for (Finding finding : findings) {
            finding.setAiAssessment(classification.grade(), assessment.confidence(), assessment.reasoning(),
                    assessment.recommendation(), classification.name());
            applySecretAssessmentEffects(finding);
            findingRepository.save(finding);
        }
        log.debug("[Finding Service] AI assessment {} saved on {} secret finding(s)", classification, findings.size());
        return findings.size();
    }

    /**
     * By value where it is known, by place otherwise; always of the same vulnerability. The place alone reaches
     * only rows without a value: another value on the same line has its own assessment.
     */
    private Set<Finding> findRowsOfSecrets(CodeRepoBranch branch, List<SecretRow> rows) {
        Set<Finding> findings = new LinkedHashSet<>();
        List<SecretRow> byValue = rows.stream().filter(row -> row.fingerprint() != null).toList();
        if (!byValue.isEmpty()) {
            Set<String> fingerprints = byValue.stream().map(SecretRow::fingerprint).collect(Collectors.toSet());
            findingRepository.findByCodeRepoBranchAndSourceAndFingerprintIn(branch, Finding.Source.SECRETS, fingerprints)
                    .stream()
                    .filter(finding -> byValue.stream().anyMatch(row -> isOfVulnerability(finding, row.vulnerabilityId())
                            && row.fingerprint().equals(finding.getFingerprint())))
                    .forEach(findings::add);
        }
        for (SecretRow row : rows) {
            if (row.fingerprint() == null) {
                findingRepository.findByBranchAndLocationAndSourceExcludingStatus(
                                branch, row.location(), Finding.Source.SECRETS, Finding.Status.REMOVED)
                        .stream()
                        .filter(finding -> finding.getFingerprint() == null
                                && isOfVulnerability(finding, row.vulnerabilityId()))
                        .forEach(findings::add);
            }
        }
        findings.removeIf(finding -> finding.getStatus() == Finding.Status.REMOVED);
        return findings;
    }

    private static boolean isOfVulnerability(Finding finding, Long vulnerabilityId) {
        return finding.getVulnerability() != null
                && Objects.equals(finding.getVulnerability().getId(), vulnerabilityId);
    }

    /** A secret's assessment also sets the severity; every other finding is only suppressed or reopened. */
    private void applyAssessmentEffects(Finding finding) {
        if (finding.getSource() == Finding.Source.SECRETS) {
            applySecretAssessmentEffects(finding);
        } else {
            applyAiFalsePositive(finding);
        }
    }

    /**
     * Acts on the class of a secret's assessment, to be called whenever one is recorded or copied: holds the
     * severity the class stands for, then suppresses or reopens. A finding a person re-activated against the
     * AI keeps the scanner's severity.
     */
    private void applySecretAssessmentEffects(Finding finding) {
        SecretClassification classification = SecretClassification.ofStored(finding.getAiClassification());
        if (classification == null) {
            return;
        }
        Finding.Severity previous = finding.getSeverity();
        Finding.Severity target = finding.isAiOverriddenByUser() || classification.severity() == null
                ? finding.getScannerSeverity()
                : classification.severity();
        if (finding.adjustSeverity(target)) {
            String message = finding.getSeverity() == finding.getScannerSeverity()
                    ? severityRestoredComment(finding)
                    : "AI assessment: " + classification.label() + " — severity changed from " + previous
                            + " to " + finding.getSeverity();
            finding.addComment(new Comment(message, finding));
        }
        applyAiFalsePositive(finding);
    }

    /**
     * A false-positive AI verdict suppresses the finding immediately and marks the suppression as the AI's.
     * A finding already suppressed stays with whoever suppressed it, and a finding a person re-activated
     * against the AI is left alone.
     */
    private void applyAiFalsePositive(Finding finding) {
        if (finding.isAiOverriddenByUser()) {
            return;
        }
        if (finding.getAiVerificationGrade() != Finding.AiVerificationGrade.FALSE_POSITIVE) {
            // A re-assessment may have changed a previous FALSE_POSITIVE to TRUE_POSITIVE/UNCERTAIN.
            // Undo the suppression this component set earlier, but never a human decision.
            reverseAiFalsePositiveIfNeeded(finding);
            return;
        }
        if (finding.getStatus() == Finding.Status.REMOVED || finding.getStatus() == Finding.Status.SUPRESSED) {
            return;
        }
        finding.suppressByAi();
        jiraTicketLifecycleService.onFindingSuppressed(finding);
        addCommentOnce(finding, AI_FALSE_POSITIVE_COMMENT);
    }

    /**
     * Reopens a finding the AI suppressed, once its own assessment says TRUE_POSITIVE or UNCERTAIN. A
     * suppression made by a person carries no marker and is left untouched. A finding that was never
     * assessed (NOT_VERIFIED) is left alone too: every scan passes through here, and a row that inherited
     * an AI suppression from another branch has the marker but no assessment of its own.
     */
    private void reverseAiFalsePositiveIfNeeded(Finding finding) {
        if (!finding.isSuppressedByAi()) {
            return;
        }
        if (!isAssessedAsReal(finding)) {
            return;
        }
        finding.updateStatus(Finding.Status.EXISTING, null);
        addCommentOnce(finding, AI_REOPENED_COMMENT);
    }

    /** The finding's own assessment does not consider it a false positive. A finding never assessed has no say. */
    private static boolean isAssessedAsReal(Finding finding) {
        return finding.getAiVerificationGrade() == Finding.AiVerificationGrade.TRUE_POSITIVE
                || finding.getAiVerificationGrade() == Finding.AiVerificationGrade.UNCERTAIN;
    }

    private static void addCommentOnce(Finding finding, String message) {
        boolean alreadyThere = finding.getComments().stream()
                .anyMatch(comment -> message.equals(comment.getMessage()));
        if (!alreadyThere) {
            finding.addComment(new Comment(message, finding));
        }
    }

    private String findingKey(Finding finding) {
        Long vulnId = finding.getVulnerability() != null ? finding.getVulnerability().getId() : null;
        return vulnId + "|" + finding.getScannerSeverity() + "|" + finding.getLocation();
    }

    /**
     * The vulnerability a secret is an instance of: its rule's description. Gitleaks gives none for custom rules, which
     * used to put every such secret under one blank-named vulnerability; they are named after their rule instead. The
     * changeset name-secrets-after-their-rule renamed the existing ones the same way, so they keep matching.
     */
    static String secretVulnerabilityName(Secret secret) {
        String description = secret.getDescription();
        if (description != null && !description.isBlank()) {
            return description;
        }
        String rule = secret.getRuleId() == null ? "" : secret.getRuleId().trim();
        if (rule.isEmpty()) {
            return description == null ? "" : description;
        }
        return FindingSql.SECRET_RULE_PREFIX + rule.substring(0, Math.min(rule.length(), FindingSql.SECRET_RULE_MAX_LENGTH));
    }

    public List<Finding> mapSecretsToFindings(List<Secret> secrets, CodeRepoBranch codeRepoBranch, CodeRepo codeRepo) {
        return secrets.stream().map(secret -> {
            Vulnerability vulnerability = getOrCreateVulnerabilityService.getOrCreate(secretVulnerabilityName(secret), null, null, null, null, null, null, null);
            Finding finding = new Finding(
                    vulnerability,
                    null,
                    codeRepoBranch,
                    codeRepo,
                    null,
                    "Found Secret in file " + secret.getFile() + ". Full fingerprint: " + secret.getFingerprint(),
                    secret.getFile() + ":" + secret.getStartLine(),
                    Finding.Severity.CRITICAL,
                    Finding.Source.SECRETS
            );
            finding.identifyBy(FindingFingerprint.ofSecret(secret.getFile(), secret.getRuleId(), secret.getSecret()));
            finding.identifyValueBy(FindingFingerprint.ofSecretValue(codeRepo.getId(), secret.getSecret()));
            return finding;
        }).collect(Collectors.toList());
    }

    /** {@link #mapSecretScanningOccurrenceToFinding} for each occurrence, without those it cannot record. */
    @Transactional
    public List<Finding> mapSecretScanningOccurrencesToFindings(List<SecretScanningOccurrence> occurrences, CodeRepo codeRepo, CodeRepoBranch codeRepoBranch) {
        List<Finding> findings = new ArrayList<>();

        for (SecretScanningOccurrence occurrence : occurrences) {
            Finding finding = mapSecretScanningOccurrenceToFinding(occurrence, codeRepo, codeRepoBranch);
            if (finding != null) {
                findings.add(finding);
            }
        }

        return findings;
    }

    /**
     * A secret scanning alert recorded the way a Gitleaks finding is. The explanation ends with the same
     * fingerprint, {@code commit:path:rule:line}, with the secret type in place of the rule. The secret itself
     * is not written into the explanation; it only takes part in the fingerprint hash.
     *
     * @return the finding, or null when the alert has no type or location
     */
    @Transactional
    public Finding mapSecretScanningOccurrenceToFinding(SecretScanningOccurrence occurrence, CodeRepo codeRepo, CodeRepoBranch codeRepoBranch) {
        SecretScanningAlert alert = occurrence.alert();
        String name = alert.vulnerabilityName();
        String location = occurrence.location();
        String file = SecretScanningOccurrence.normalizedPath(occurrence.path());
        if (name == null || location == null || file == null) {
            log.warn("[CreateFindingService] Skipping secret scanning alert {} of {} without a type or location",
                    alert.getNumber(), codeRepo.getName());
            return null;
        }
        Vulnerability vulnerability = getOrCreateVulnerabilityService.getOrCreate(name, null, alert.getHtmlUrl(), null, null, null, null, null);
        String rule = alert.getSecretType() == null ? "" : alert.getSecretType();
        String commit = occurrence.commitSha() == null ? "" : occurrence.commitSha().trim().toLowerCase();
        String explanation = "Found Secret in file " + file + ". Full fingerprint: "
                + commit + ":" + file + ":" + rule + ":" + occurrence.line();
        Finding finding = new Finding(
                vulnerability,
                null,
                codeRepoBranch,
                codeRepo,
                null,
                explanation,
                location,
                Finding.Severity.CRITICAL,
                Finding.Source.SECRETS
        );
        finding.identifyBy(FindingFingerprint.ofSecret(
                SecretScanningOccurrence.normalizedPath(occurrence.path()), alert.getSecretType(), alert.getSecret()));
        finding.identifyValueBy(FindingFingerprint.ofSecretValue(codeRepo.getId(), alert.getSecret()));
        return finding;
    }

    public List<Finding> mapKicsReportToFindings(KicsReport kicsReport, CodeRepo codeRepo, CodeRepoBranch codeRepoBranch) {
        return kicsReport.getQueries().stream()
                .flatMap(query -> query.getFiles().stream()
                        .filter(fileIssue ->
                                !("Privilege Escalation Allowed".equals(query.getQueryName()) && fileIssue.getActualValue() != null && fileIssue.getActualValue().contains("allowPrivilegeEscalation is undefined")))
                        .map(fileIssue -> {
                            Vulnerability vulnerability = getOrCreateVulnerabilityService.getOrCreate(
                                    query.getQueryName(),
                                    query.getDescription(),
                                    query.getQueryUrl(),
                                    null,
                                    null,
                                    null,
                                    null,
                                    null,
                                    query.getCwe() != null ? List.of(query.getCwe()) : null
                            );
                            return new Finding(
                                    vulnerability,
                                    null,
                                    codeRepoBranch,
                                    codeRepo,
                                    null,
                                    fileIssue.getSearchKey() + " - expected: " + fileIssue.getExpectedValue(),
                                    fileIssue.getFileName() + ":" + fileIssue.getLine(),
                                    mapSeverity(query.getSeverity()),
                                    Finding.Source.IAC
                            );
                        })
                ).collect(Collectors.toList());
    }

    public List<Finding> mapCloudScannerReportToFindings(CloudScannerReport cloudScannerReport, CloudSubscription cloudSubscription) {
        return cloudScannerReport.getData().getVulnerabilityFindings().getNodes().stream()
                .map(node -> {
                    Vulnerability vulnerability = getOrCreateVulnerabilityService.getOrCreate(
                            node.getName(),
                            node.getCveDescription(),
                            null,
                            node.getRemediation(),
                            mapSeverity(node.getSeverity()),
                            node.getEpssProbability(),
                            node.getEpssPercentile(),
                            node.getHasExploit()
                    );
                    return new Finding(
                            vulnerability,
                            null,
                            null,
                            null,
                            cloudSubscription,
                            "Vulnerable Asset: " + node.getVulnerableAsset().getName() +
                                    ", Vulnerability in: " + node.getDetailedName() +
                                    ", Version: " + node.getVersion() +
                                    ", Fixed Version: " + node.getFixedVersion(),
                            node.getVulnerableAsset().getName() + ":" + node.getDetailedName(),
                            mapSeverity(node.getSeverity()),
                            Finding.Source.CLOUD_SCANNER
                    );
                })
                .collect(Collectors.toList());
    }

    public List<Finding> mapCloudIssueReportToFindings(CloudIssueReport cloudIssueReport, CloudSubscription cloudSubscription) {
        return cloudIssueReport.getData().getIssuesV2().getNodes().stream()
                .map(node -> {
                    Vulnerability vulnerability = getOrCreateVulnerabilityService.getOrCreate(
                            node.getSourceRules().get(0).getName(),
                            node.getSourceRules().get(0).getDescription(),
                            null,
                            node.getSourceRules().get(0).getResolutionRecommendationPlainText(),
                            mapSeverity(node.getSeverity()),
                            null,
                            null,
                            node.getValidatedAsExploitable()
                    );
                    String baseUrl = "https://app.wiz.io/issues#~(issue~'";
                    String nodeId = node.getId();

                    return new Finding(
                            vulnerability,
                            null,
                            null,
                            null,
                            cloudSubscription,
                            "Vulnerable Asset: " + node.getEntitySnapshot().getName() +
                                    ", Vulnerable Asset Type: " + node.getEntitySnapshot().getType() +
                                    ", Issue Type: " + node.getType() +
                                    ", (Details: " + baseUrl + nodeId + "))",
                            node.getEntitySnapshot().getName(),
                            mapSeverity(node.getSeverity()),
                            Finding.Source.CLOUD_ISSUE
                    );
                })
                .collect(Collectors.toList());
    }

    public Finding mapGitLabScannerReportToFindings(CodeRepo codeRepo, CodeRepoBranch codeRepoBranch, String name, String severity, String explanation, String location, String description, String remediation) {
        Vulnerability vulnerability = getOrCreateVulnerabilityService.getOrCreate(
                name,
                description,
                null,
                remediation,
                mapSeverity(severity),
                null,
                null,
                null
        );

        return new Finding(
                vulnerability,
                null,
                codeRepoBranch,
                codeRepo,
                null,
                explanation == null ? "Incorrect configuration of " + location : explanation,
                location,
                mapSeverity(severity),
                Finding.Source.GITLAB_SCANNER
        );
    }

    private Finding.Severity mapSeverity(String severity) {
        if (severity == null) {
            return Finding.Severity.INFO;
        }
        return switch (severity.toUpperCase()) {
            case "CRITICAL" -> Finding.Severity.CRITICAL;
            case "HIGH" -> Finding.Severity.HIGH;
            case "MEDIUM" -> Finding.Severity.MEDIUM;
            case "LOW" -> Finding.Severity.LOW;
            case "INFO", "UNKNOWN", "NEGLIGIBLE" -> Finding.Severity.INFO;
            default -> {
                log.warn("[CreateFindingService] Unrecognized severity '{}', recording finding as INFO", severity);
                yield Finding.Severity.INFO;
            }
        };
    }

    /** Folds what a scan reports twice into one; two secrets on one line stay two. */
    private List<Finding> mergeFindings(List<Finding> findings, Finding.Source source) {
        // Use a LinkedHashMap to preserve the order of insertion
        Map<String, Finding> mergedFindingsMap = new LinkedHashMap<>();

        for (Finding finding : findings) {
            String key = generateKey(finding, source);
            if (!mergedFindingsMap.containsKey(key)) {
                mergedFindingsMap.put(key, finding);
            } else {
                Finding existingFinding = mergedFindingsMap.get(key);
                existingFinding.copyAiVerificationFrom(finding);
            }
        }

        return new ArrayList<>(mergedFindingsMap.values());
    }

    private String generateKey(Finding finding, Finding.Source source) {
        String key = finding.getLocation() + "|" + finding.getVulnerability().getId();
        return source == Finding.Source.SECRETS ? key + "|" + finding.getFingerprint() : key;
    }

    public List<Finding> mapBearerScanToFindings(BearerScanSecurity scanSecurity, CodeRepo codeRepo, CodeRepoBranch codeRepoBranch) {
        List<Finding> findings = new ArrayList<>();

        if (scanSecurity.getCritical() != null) {
            findings.addAll(mapItemsToFindings(
                    scanSecurity.getCritical().stream()
                            .filter(item -> !item.getTitle().equals("Usage of hard-coded secret"))
                            .toList(),
                    codeRepoBranch,
                    codeRepo, Finding.Severity.CRITICAL));
        }
        if (scanSecurity.getHigh() != null) {
            findings.addAll(mapItemsToFindings(scanSecurity.getHigh(), codeRepoBranch, codeRepo, Finding.Severity.HIGH));
        }
        if (scanSecurity.getMedium() != null) {
            findings.addAll(mapItemsToFindings(scanSecurity.getMedium(), codeRepoBranch, codeRepo, Finding.Severity.MEDIUM));
        }
        if (scanSecurity.getLow() != null) {
            findings.addAll(mapItemsToFindings(scanSecurity.getLow(), codeRepoBranch, codeRepo, Finding.Severity.LOW));
        }

        return findings;
    }

    @Transactional
    public List<Finding> mapGrypeReportToFindings(GrypeReport grypeReport, CodeRepo codeRepo, CodeRepoBranch codeRepoBranch) {
        List<Finding> findings = new ArrayList<>();

        for (GrypeReport.Match match : grypeReport.getMatches()) {
            GrypeReport.Vulnerability vuln = match.getVulnerability();
            GrypeReport.Artifact artifact = match.getArtifact();

            Component component = getOrCreateComponentService.getOrCreate(
                    artifact.getName(),
                    artifact.getType(),
                    artifact.getVersion(),
                    "nvd"
            );

            BigDecimal epssProbability = null;
            BigDecimal epssPercentile = null;
            if (vuln.getEpss() != null && !vuln.getEpss().isEmpty()) {
                epssProbability = BigDecimal.valueOf(vuln.getEpss().get(0).getEpss());
                epssPercentile = BigDecimal.valueOf(vuln.getEpss().get(0).getPercentile());
            }

            String recommendation = null;
            if (vuln.getFix() != null && vuln.getFix().getVersions() != null && !vuln.getFix().getVersions().isEmpty()) {
                recommendation = "Update package to version " + vuln.getFix().getVersions().get(0);
            }

            Boolean hasExploit = (vuln.getKnownExploited() != null && !vuln.getKnownExploited().isEmpty());

            Vulnerability vulnerability = getOrCreateVulnerabilityService.getOrCreate(
                    vuln.getId(),
                    vuln.getDescription(),
                    vuln.getDataSource(),
                    recommendation,
                    mapSeverity(vuln.getSeverity()),
                    epssProbability,
                    epssPercentile,
                    hasExploit,
                    vuln.getCwes() != null ? vuln.getCwes().stream().map(GrypeReport.Cwe::getCwe).toList() : null
            );

            Hibernate.initialize(vulnerability.getComponents());
            if (!vulnerability.getComponents().contains(component)) {
                vulnerability.getComponents().add(component);
            }

            String location = (artifact.getName() != null ? artifact.getName() : "") +
                    (artifact.getVersion() != null ? ":" + artifact.getVersion() : "");

            Finding finding = new Finding(
                    vulnerability,
                    component,
                    codeRepoBranch,
                    codeRepo,
                    null,
                    vuln.getDescription(),
                    location,
                    mapSeverity(vuln.getSeverity()),
                    Finding.Source.SCA
            );
            findings.add(finding);
        }

        return findings;
    }

    /**
     * Dependabot alerts recorded the way Grype's matches are: the vulnerability named after its CVE, the finding
     * located at the package and the version the manifest uses. Alerts without a package or advisory are skipped.
     */
    @Transactional
    public List<Finding> mapDependabotAlertsToFindings(List<DependabotAlert> alerts, CodeRepo codeRepo, CodeRepoBranch codeRepoBranch) {
        List<Finding> findings = new ArrayList<>();

        for (DependabotAlert alert : alerts) {
            String packageName = alert.packageName();
            String vulnerabilityName = alert.vulnerabilityName();
            if (packageName == null || packageName.isBlank() || vulnerabilityName == null) {
                log.warn("[CreateFindingService] Skipping Dependabot alert {} of {} without a package or advisory",
                        alert.getNumber(), codeRepo.getName());
                continue;
            }
            DependabotAlert.SecurityAdvisory advisory = alert.getSecurityAdvisory();
            String version = alert.installedVersion();

            Component component = version == null ? null : getOrCreateComponentService.getOrCreate(
                    packageName,
                    componentTypeOf(alert.packageEcosystem()),
                    version,
                    "nvd"
            );

            BigDecimal epssProbability = null;
            BigDecimal epssPercentile = null;
            if (advisory.getEpss() != null) {
                epssProbability = advisory.getEpss().getPercentage() == null ? null : BigDecimal.valueOf(advisory.getEpss().getPercentage());
                epssPercentile = advisory.getEpss().getPercentile() == null ? null : BigDecimal.valueOf(advisory.getEpss().getPercentile());
            }

            String recommendation = alert.patchedVersion() == null ? null : "Update package to version " + alert.patchedVersion();
            String reference = advisory.getReferences() == null ? null : advisory.getReferences().stream()
                    .map(DependabotAlert.Reference::getUrl)
                    .filter(url -> url != null && !url.isBlank())
                    .findFirst()
                    .orElse(null);
            String description = advisory.getDescription() != null && !advisory.getDescription().isBlank()
                    ? advisory.getDescription()
                    : advisory.getSummary();

            Vulnerability vulnerability = getOrCreateVulnerabilityService.getOrCreate(
                    vulnerabilityName,
                    description,
                    reference,
                    recommendation,
                    mapSeverity(alert.severity()),
                    epssProbability,
                    epssPercentile,
                    null,
                    advisory.getCwes() != null ? advisory.getCwes().stream().map(DependabotAlert.Cwe::getCweId).toList() : null
            );

            if (component != null) {
                Hibernate.initialize(vulnerability.getComponents());
                if (!vulnerability.getComponents().contains(component)) {
                    vulnerability.getComponents().add(component);
                }
            }

            String location = packageName + (version != null ? ":" + version : "");
            if (location.length() > 200) {
                location = location.substring(0, 200);
            }

            String explanation = (description == null ? "" : description + "\n\n")
                    + "Reported by GitHub Dependabot"
                    + (alert.getDependency() != null && alert.getDependency().getManifestPath() != null
                        ? " in " + alert.getDependency().getManifestPath() : "")
                    + (alert.getHtmlUrl() != null ? ": " + alert.getHtmlUrl() : "");

            findings.add(new Finding(
                    vulnerability,
                    component,
                    codeRepoBranch,
                    codeRepo,
                    null,
                    explanation,
                    location,
                    mapSeverity(alert.severity()),
                    Finding.Source.SCA
            ));
        }

        return findings;
    }

    /**
     * Code scanning alerts recorded the way Bearer's findings are: the vulnerability named after the rule, the finding
     * located at the file and line. Alerts without a rule or a location are skipped.
     */
    @Transactional
    public List<Finding> mapCodeScanningAlertsToFindings(List<CodeScanningAlert> alerts, CodeRepo codeRepo, CodeRepoBranch codeRepoBranch) {
        List<Finding> findings = new ArrayList<>();

        for (CodeScanningAlert alert : alerts) {
            String name = alert.vulnerabilityName();
            String location = alert.location();
            if (name == null || location == null) {
                log.warn("[CreateFindingService] Skipping code scanning alert {} of {} without a rule or location",
                        alert.getNumber(), codeRepo.getName());
                continue;
            }

            Vulnerability vulnerability = getOrCreateVulnerabilityService.getOrCreate(
                    name,
                    alert.descriptionText(),
                    alert.getHtmlUrl(),
                    null,
                    mapSeverity(alert.severity()),
                    null,
                    null,
                    null,
                    alert.cwes()
            );

            String tool = alert.toolName();
            String message = alert.messageText();
            String explanation = (message == null || message.isBlank() ? "" : message + "\n\n")
                    + "Reported by GitHub code scanning"
                    + (tool != null ? " (" + tool + ")" : "")
                    + (alert.ruleId() != null ? ", rule " + alert.ruleId() : "")
                    + (alert.getHtmlUrl() != null ? ": " + alert.getHtmlUrl() : "");

            findings.add(new Finding(
                    vulnerability,
                    null,
                    codeRepoBranch,
                    codeRepo,
                    null,
                    explanation,
                    location,
                    mapSeverity(alert.severity()),
                    Finding.Source.SAST
            ));
        }

        return findings;
    }

    /** Grype's package type for a Dependabot ecosystem, so both record a package's component alike. */
    private static String componentTypeOf(String ecosystem) {
        if (ecosystem == null) {
            return null;
        }
        return switch (ecosystem.toLowerCase()) {
            case "maven" -> "java-archive";
            case "pip" -> "python";
            case "go" -> "go-module";
            case "rubygems" -> "gem";
            case "nuget" -> "dotnet";
            case "composer" -> "php-composer";
            case "rust" -> "rust-crate";
            case "pub" -> "dart-pub";
            default -> ecosystem.toLowerCase();
        };
    }

    private List<Finding> mapItemsToFindings(List<Item> items, CodeRepoBranch codeRepoBranch, CodeRepo codeRepo, Finding.Severity severity) {
        return items.stream().map(item -> {
            Vulnerability vulnerability = getOrCreateVulnerabilityService.getOrCreate(item.getTitle(), item.getDescription(), null, item.getDocumentationUrl(), null, null, null, null, item.getCweIds());
            Finding finding = new Finding(
                    vulnerability,
                    null,
                    codeRepoBranch,
                    codeRepo,
                    null,
                    "Code where problem is found: " + item.getCodeExtract(),
                    item.getFilename() + ":" + item.getLineNumber(),
                    severity,
                    Finding.Source.SAST
            );

            if (item.getAiVerdict() != null) {
                Finding.AiVerificationGrade grade = switch (item.getAiVerdict()) {
                    case "TRUE_POSITIVE" -> Finding.AiVerificationGrade.TRUE_POSITIVE;
                    case "FALSE_POSITIVE" -> Finding.AiVerificationGrade.FALSE_POSITIVE;
                    case "UNCERTAIN" -> Finding.AiVerificationGrade.UNCERTAIN;
                    default -> Finding.AiVerificationGrade.NOT_VERIFIED;
                };
                finding.setAiVerification(grade, item.getAiConfidence(), item.getAiReasoning(), item.getAiRecommendation());
            }

            return finding;
        }).collect(Collectors.toList());
    }
}