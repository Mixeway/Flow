package io.mixeway.mixewayflowapi.domain.finding;

import io.mixeway.mixewayflowapi.db.entity.CodeRepo;
import io.mixeway.mixewayflowapi.db.entity.CodeRepoBranch;
import io.mixeway.mixewayflowapi.db.entity.Finding;
import io.mixeway.mixewayflowapi.db.repository.FindingEventRepository;
import io.mixeway.mixewayflowapi.db.repository.FindingRepository;
import io.mixeway.mixewayflowapi.domain.jira.JiraTicketLifecycleService;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.List;

@Service
@RequiredArgsConstructor
@Log4j2
public class UpdateFindingService {
    private final FindingRepository findingRepository;
    private final FindingEventRepository findingEventRepository;
    private final EntityManager entityManager;
    private final JiraTicketLifecycleService jiraTicketLifecycleService;
    private final ApplicationEventPublisher eventPublisher;


    public void suppressFinding(Finding finding, String reason) {
        suppressFinding(finding, reason, null);
    }

    public void suppressFinding(Finding finding, String reason, LocalDate suppressedUntil) {
        finding.suppress(reason, suppressedUntil);
        findingRepository.save(finding);
        jiraTicketLifecycleService.onFindingSuppressed(finding);
        announceReview(finding);
        log.info("[UpdateFinding] Suppressed finding {} in {} reason {} until {}", finding.getVulnerability().getName(), finding.getCodeRepo().getRepourl(), reason, suppressedUntil != null ? suppressedUntil : "indefinitely");
    }

    @Transactional
    public void suppressFindingAcrossBranches(Finding finding, Long codeRepoId, String location, Long vulnId, String reason) {
        suppressFindingAcrossBranches(finding, codeRepoId, location, vulnId, reason, null);
    }

    @Transactional
    public void suppressFindingAcrossBranches(Finding finding, Long codeRepoId, String location, Long vulnId, String reason, LocalDate suppressedUntil) {
        Finding.SuppressedReason parsedReason = parseReason(reason);

        // The bulk queries below go by location alone and would reach the other secrets on the line.
        if (finding.getSource() == Finding.Source.SECRETS && finding.getFingerprint() != null) {
            suppressValueAcrossBranches(finding, location, parsedReason, suppressedUntil);
            return;
        }

        // Capture findings with linked JIRA tickets BEFORE the bulk update so we can close
        // their tickets afterwards (the bulk JPQL update bypasses entity lifecycle hooks).
        List<Finding> findingsWithJiraTickets = findingRepository
                .findToSuppressWithJiraTicket(codeRepoId, vulnId, location);
        // Likewise the branches whose open findings are about to be suppressed.
        List<Long> reviewedBranchIds = findingRepository.findBranchIdsWithOpenFinding(codeRepoId, vulnId, location);

        // The bulk update below bypasses the findings, so their history is written here.
        findingEventRepository.recordBulkSuppression(codeRepoId, vulnId, location, parsedReason.name());
        int affected = findingRepository.bulkSuppressInRepoForSameVulnAndLocation(
                codeRepoId, vulnId, location, parsedReason, suppressedUntil
        );
        int takenOver = findingRepository.takeOverAiSuppressionsInRepo(
                codeRepoId, vulnId, location, parsedReason, suppressedUntil
        );
        // The finding passed in is detached by now; keep it in step with its row if the AI had suppressed it.
        if (finding.isSuppressedByAi()) {
            finding.suppress(parsedReason.name(), suppressedUntil);
        }

        log.info("[UpdateFinding] Suppressed {} finding(s) and took over {} suppressed by AI across repository {} at {}",
                affected, takenOver, finding.getCodeRepo().getName(), location);
        for (Long branchId : reviewedBranchIds) {
            eventPublisher.publishEvent(new FindingsReviewedEvent(codeRepoId, branchId));
        }

        for (Finding f : findingsWithJiraTickets) {
            // Reflect the new state on the detached entity so the JIRA comment carries the reason.
            f.suppress(reason);
            jiraTicketLifecycleService.onFindingSuppressed(f);
            log.info("[UpdateFinding] Triggered JIRA ticket close for finding {} (ticket {})",
                    f.getId(), f.getJiraTicketKey());
        }
    }

    /**
     * The repository-wide suppression of one secret value, row by row: open rows are suppressed, and rows the AI
     * had suppressed are taken over by the person. A suppression a person made earlier stays as it is.
     */
    private void suppressValueAcrossBranches(Finding finding, String location,
                                             Finding.SuppressedReason reason, LocalDate suppressedUntil) {
        int affected = 0;
        int takenOver = 0;
        for (Finding row : findingRepository.findAllByCodeRepoAndVulnerabilityAndLocation(
                finding.getCodeRepo(), finding.getVulnerability(), location)) {
            if (!FindingFingerprint.isSameValue(finding, row.getFingerprint())) {
                continue;
            }
            if (row.getStatus() != Finding.Status.SUPRESSED) {
                suppressFinding(row, reason.name(), suppressedUntil);
                affected++;
            } else if (row.isSuppressedByAi()) {
                row.suppress(reason.name(), suppressedUntil);
                findingRepository.save(row);
                takenOver++;
            }
        }
        log.info("[UpdateFinding] Suppressed {} finding(s) and took over {} suppressed by AI across repository {} at {}",
                affected, takenOver, finding.getCodeRepo().getName(), location);
    }

    private Finding.SuppressedReason parseReason(String text) {
        if (text == null) throw new IllegalArgumentException("Suppressed reason is required");
        // normalize (e.g., "accepted", "ACCEPTED", "Accepted")
        String norm = text.trim().toUpperCase();
        try {
            return Finding.SuppressedReason.valueOf(norm);
        } catch (IllegalArgumentException ex) {
            // If you want friendlier aliases, map them here before throwing.
            throw new IllegalArgumentException("Unknown suppressed reason: " + text);
        }
    }

    /** Lifts a suppression that ran out; the AI may act on the finding again. */
    public void reactivate(Finding finding) {
        reactivate(finding, false);
    }

    /**
     * When a person lifts a suppression the AI made, or one of a finding the AI assessed as a false positive,
     * the AI stops acting on the finding; otherwise the next scan would suppress it again.
     */
    private void reactivate(Finding finding, boolean byUser) {
        // Read before the status changes: leaving SUPRESSED clears the marker.
        boolean overridesAi = byUser && isDismissedByAi(finding);
        finding.updateStatus(Finding.Status.EXISTING, null);
        if (overridesAi) {
            finding.overrideAi();
        }
        findingRepository.save(finding);
        announceReview(finding);
        log.info("[UpdateFinding] Re-activated finding status {} in {} reason", finding.getVulnerability().getName(), finding.getCodeRepo().getRepourl());

    }

    private static boolean isDismissedByAi(Finding finding) {
        return finding.isSuppressedByAi()
                || finding.getAiVerificationGrade() == Finding.AiVerificationGrade.FALSE_POSITIVE;
    }

    /**
     * A person re-activates the finding together with the same vulnerability at the same location on the other
     * branches of the repository. A suppression applies to the whole repository, so one left behind on
     * another branch would be inherited again by the next scan. Another secret value on the same line is a
     * different finding and keeps its suppression.
     * <p>
     * The AI assesses a secret's value and acts on every place that holds it, so a person's decision against the
     * AI reaches the same places, see {@link #overrideAiForValue}.
     */
    @Transactional
    public void reactivateAcrossBranches(Finding finding) {
        reactivate(finding, true);
        if (finding.getCodeRepo() == null || finding.getVulnerability() == null) {
            return;
        }
        if (finding.getSource() == Finding.Source.SECRETS && finding.getFingerprint() != null) {
            overrideAiForValue(finding);
        }
        int reactivated = 0;
        for (Finding sibling : findingRepository.findAllByCodeRepoAndVulnerabilityAndLocation(
                finding.getCodeRepo(), finding.getVulnerability(), finding.getLocation())) {
            if (sibling.getId() != finding.getId() && sibling.getStatus() == Finding.Status.SUPRESSED
                    && FindingFingerprint.isSameValue(finding, sibling.getFingerprint())) {
                reactivate(sibling, true);
                reactivated++;
            }
        }
        if (reactivated > 0) {
            log.info("[UpdateFinding] Re-activated {} more finding(s) across repository {} at {}",
                    reactivated, finding.getCodeRepo().getName(), finding.getLocation());
        }
    }

    /**
     * Undoes what the AI did to the other rows of the secret's value, in every file and on every branch, and keeps
     * the AI from doing it again. A row a person suppressed stays suppressed for that person's reason.
     */
    private void overrideAiForValue(Finding finding) {
        int reopened = 0;
        for (Finding row : findingRepository.findSecretsOfValue(
                finding.getCodeRepo(), finding.getFingerprint(), finding.getValueFingerprint())) {
            if (row.getId() == finding.getId() || !isDismissedByAi(row)) {
                continue;
            }
            boolean reopens = row.isSuppressedByAi();
            CreateFindingService.takeOverOverride(row);
            findingRepository.save(row);
            if (reopens) {
                announceReview(row);
                reopened++;
            }
        }
        if (reopened > 0) {
            log.info("[UpdateFinding] Re-opened {} more finding(s) of the same secret across repository {}",
                    reopened, finding.getCodeRepo().getName());
        }
    }

    /** Lets whoever reported on the finding's branch (e.g. a build status) know that it changed. */
    private void announceReview(Finding finding) {
        if (finding.getCodeRepo() == null || finding.getCodeRepoBranch() == null) {
            return;
        }
        eventPublisher.publishEvent(
                new FindingsReviewedEvent(finding.getCodeRepo().getId(), finding.getCodeRepoBranch().getId()));
    }
}
