package io.mixeway.mixewayflowapi.integrations.scanner.sca.service;

import io.mixeway.mixewayflowapi.db.entity.CodeRepo;
import io.mixeway.mixewayflowapi.db.entity.CodeRepoBranch;
import io.mixeway.mixewayflowapi.db.entity.Finding;
import io.mixeway.mixewayflowapi.db.entity.Settings;
import io.mixeway.mixewayflowapi.domain.finding.CreateFindingService;
import io.mixeway.mixewayflowapi.domain.settings.FindSettingsService;
import io.mixeway.mixewayflowapi.integrations.repo.apiclient.GitHubApiClientService;
import io.mixeway.mixewayflowapi.integrations.scanner.sca.dto.DependabotAlert;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Adds to an SCA scan what GitHub Dependabot knows about the repository and Flow's own scan did not find.
 * Whatever goes wrong on GitHub's side leaves the scan with Flow's findings only.
 */
@Service
@Log4j2
@RequiredArgsConstructor
public class DependabotAlertService {
    private static final Duration FETCH_TIMEOUT = Duration.ofMinutes(5);

    private final FindSettingsService findSettingsService;
    private final GitHubApiClientService gitHubApiClientService;
    private final CreateFindingService createFindingService;

    /**
     * The repository's open Dependabot alerts that are not among Flow's findings, as SCA findings of the branch.
     * Empty unless GitHub Advanced Security is enabled and the branch is the default branch of a GitHub repository:
     * Dependabot reports on the default branch only.
     */
    public List<Finding> findingsMissedByFlow(CodeRepo codeRepo, CodeRepoBranch codeRepoBranch, List<Finding> flowFindings) {
        try {
            if (!appliesTo(codeRepo, codeRepoBranch)) {
                return List.of();
            }
            List<DependabotAlert> alerts = gitHubApiClientService.fetchOpenDependabotAlerts(codeRepo)
                    .collectList()
                    .block(FETCH_TIMEOUT);
            if (alerts == null || alerts.isEmpty()) {
                log.info("[Dependabot] No open Dependabot alerts for {}", codeRepo.getName());
                return List.of();
            }
            List<DependabotAlert> missed = alertsMissedByFlow(alerts, flowFindings);
            log.info("[Dependabot] {} of {} open Dependabot alerts for {} were not found by Flow and are added",
                    missed.size(), alerts.size(), codeRepo.getName());
            return createFindingService.mapDependabotAlertsToFindings(missed, codeRepo, codeRepoBranch);
        } catch (Exception e) {
            log.warn("[Dependabot] Could not import Dependabot alerts for {}, keeping Flow's SCA findings only: {}",
                    codeRepo.getName(), e.getMessage());
            return List.of();
        }
    }

    private boolean appliesTo(CodeRepo codeRepo, CodeRepoBranch codeRepoBranch) {
        Settings settings = findSettingsService.get();
        if (settings == null || !settings.isEnableGithubAdvancedSecurity() || codeRepo.getType() != CodeRepo.RepoType.GITHUB) {
            return false;
        }
        if (codeRepo.getAccessToken() == null || codeRepo.getAccessToken().isBlank()) {
            log.warn("[Dependabot] {} has no access token, Dependabot alerts are not imported", codeRepo.getName());
            return false;
        }
        CodeRepoBranch defaultBranch = codeRepo.getDefaultBranch();
        return defaultBranch != null && defaultBranch.getId() == codeRepoBranch.getId();
    }

    /**
     * Open alerts whose advisory Flow did not report for the same package and version. Grype names a match after its
     * CVE, or its GHSA when it has none, so an alert is a duplicate when any of its identifiers names a Flow finding
     * of the package. An alert whose manifest gives only a version range is compared by package alone.
     */
    static List<DependabotAlert> alertsMissedByFlow(List<DependabotAlert> alerts, List<Finding> flowFindings) {
        List<Finding> withComponent = flowFindings.stream()
                .filter(finding -> finding.getVulnerability() != null && finding.getComponent() != null)
                .toList();
        Set<String> foundInVersion = withComponent.stream()
                .map(finding -> key(finding.getVulnerability().getName(), finding.getComponent().getName(), finding.getComponent().getVersion()))
                .collect(Collectors.toSet());
        Set<String> foundInPackage = withComponent.stream()
                .map(finding -> key(finding.getVulnerability().getName(), finding.getComponent().getName(), null))
                .collect(Collectors.toSet());
        return alerts.stream()
                .filter(DependabotAlert::isOpen)
                .filter(alert -> {
                    String version = alert.installedVersion();
                    Set<String> found = version == null ? foundInPackage : foundInVersion;
                    return alert.vulnerabilityIds().stream()
                            .noneMatch(id -> found.contains(key(id, alert.packageName(), version)));
                })
                .toList();
    }

    private static String key(String vulnerabilityId, String packageName, String version) {
        return vulnerabilityId.trim().toUpperCase(Locale.ROOT) + "|" + packageKey(packageName)
                + (version == null ? "" : "|" + versionKey(version));
    }

    /** Go modules are versioned "v1.2.3" in one source and "1.2.3" in the other. */
    static String versionKey(String version) {
        String trimmed = version.trim().toLowerCase(Locale.ROOT);
        return trimmed.startsWith("v") && trimmed.length() > 1 && Character.isDigit(trimmed.charAt(1))
                ? trimmed.substring(1)
                : trimmed;
    }

    /**
     * A package by its own name: Dependabot writes "io.opentelemetry:opentelemetry-api" and "@babel/core" where Grype
     * may give the artifact alone, and Python names differ in case and in "_" against "-".
     */
    static String packageKey(String packageName) {
        if (packageName == null) {
            return "";
        }
        String name = packageName.trim().toLowerCase(Locale.ROOT);
        int separator = Math.max(name.lastIndexOf(':'), name.lastIndexOf('/'));
        if (separator >= 0 && separator < name.length() - 1) {
            name = name.substring(separator + 1);
        }
        return name.replace('_', '-').replace('.', '-');
    }
}
