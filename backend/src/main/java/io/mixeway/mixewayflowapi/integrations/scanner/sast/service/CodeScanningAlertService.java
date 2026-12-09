package io.mixeway.mixewayflowapi.integrations.scanner.sast.service;

import io.mixeway.mixewayflowapi.db.entity.CodeRepo;
import io.mixeway.mixewayflowapi.db.entity.CodeRepoBranch;
import io.mixeway.mixewayflowapi.db.entity.Finding;
import io.mixeway.mixewayflowapi.db.entity.Settings;
import io.mixeway.mixewayflowapi.domain.finding.CreateFindingService;
import io.mixeway.mixewayflowapi.domain.settings.FindSettingsService;
import io.mixeway.mixewayflowapi.integrations.repo.apiclient.GitHubApiClientService;
import io.mixeway.mixewayflowapi.integrations.scanner.sast.dto.CodeScanningAlert;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;

/**
 * Adds to a SAST scan what GitHub code scanning knows about the branch and Flow's own scan did not find.
 * Whatever goes wrong on GitHub's side leaves the scan with Flow's findings only.
 */
@Service
@Log4j2
@RequiredArgsConstructor
public class CodeScanningAlertService {
    private static final Duration FETCH_TIMEOUT = Duration.ofMinutes(5);

    private final FindSettingsService findSettingsService;
    private final GitHubApiClientService gitHubApiClientService;
    private final CreateFindingService createFindingService;

    /**
     * The branch's open code scanning alerts that are not among Flow's findings, as SAST findings of the branch.
     * Empty unless GitHub Advanced Security is enabled and the repository is on GitHub: code scanning reports
     * per branch, so the alerts fetched are the ones analyzed on the branch being scanned.
     */
    public List<Finding> findingsMissedByFlow(CodeRepo codeRepo, CodeRepoBranch codeRepoBranch, List<Finding> flowFindings) {
        try {
            if (!appliesTo(codeRepo, codeRepoBranch)) {
                return List.of();
            }
            List<CodeScanningAlert> alerts = gitHubApiClientService
                    .fetchOpenCodeScanningAlerts(codeRepo, codeRepoBranch.getName())
                    .collectList()
                    .block(FETCH_TIMEOUT);
            if (alerts == null || alerts.isEmpty()) {
                log.info("[Code scanning] No open code scanning alerts for {} on {}", codeRepo.getName(), codeRepoBranch.getName());
                return List.of();
            }
            List<CodeScanningAlert> missed = alertsMissedByFlow(alerts, flowFindings, codeRepoBranch.getName());
            log.info("[Code scanning] {} of {} open code scanning alerts for {} on {} were not found by Flow and are added",
                    missed.size(), alerts.size(), codeRepo.getName(), codeRepoBranch.getName());
            return createFindingService.mapCodeScanningAlertsToFindings(missed, codeRepo, codeRepoBranch);
        } catch (Exception e) {
            log.warn("[Code scanning] Could not import code scanning alerts for {} on {}, keeping Flow's SAST findings only: {}",
                    codeRepo.getName(), codeRepoBranch.getName(), e.getMessage());
            return List.of();
        }
    }

    private boolean appliesTo(CodeRepo codeRepo, CodeRepoBranch codeRepoBranch) {
        Settings settings = findSettingsService.get();
        if (settings == null || !settings.isEnableGithubAdvancedSecurity() || codeRepo.getType() != CodeRepo.RepoType.GITHUB) {
            return false;
        }
        if (codeRepo.getAccessToken() == null || codeRepo.getAccessToken().isBlank()) {
            log.warn("[Code scanning] {} has no access token, code scanning alerts are not imported", codeRepo.getName());
            return false;
        }
        return codeRepoBranch.getName() != null && !codeRepoBranch.getName().isBlank();
    }

    /**
     * Open alerts of this branch whose file and line Flow did not already report. Bearer and CodeQL name the same
     * weakness differently, so an alert is a duplicate when a Flow finding sits at the same place in the file.
     */
    static List<CodeScanningAlert> alertsMissedByFlow(List<CodeScanningAlert> alerts, List<Finding> flowFindings, String branch) {
        List<String> found = flowFindings.stream()
                .map(finding -> placeKey(finding.getLocation()))
                .filter(key -> key != null)
                .toList();
        return alerts.stream()
                .filter(CodeScanningAlert::isOpen)
                .filter(alert -> alert.onBranch(branch))
                .filter(alert -> {
                    String place = placeKey(alert.path(), alert.line());
                    return place != null && found.stream().noneMatch(known -> known.equals(place));
                })
                .toList();
    }

    /** {@code path:line} with the path written the way {@link CodeScanningAlert#normalizedPath} writes it. */
    static String placeKey(String location) {
        if (location == null) {
            return null;
        }
        int separator = location.lastIndexOf(':');
        if (separator <= 0 || separator == location.length() - 1) {
            return null;
        }
        String line = location.substring(separator + 1);
        for (int i = 0; i < line.length(); i++) {
            if (!Character.isDigit(line.charAt(i))) {
                return null;
            }
        }
        return placeKey(location.substring(0, separator), Integer.parseInt(line));
    }

    private static String placeKey(String path, Integer line) {
        String normalized = CodeScanningAlert.normalizedPath(path);
        if (normalized == null || line == null || line <= 0) {
            return null;
        }
        return normalized + ":" + line;
    }
}
