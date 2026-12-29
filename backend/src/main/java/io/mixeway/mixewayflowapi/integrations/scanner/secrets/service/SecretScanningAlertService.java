package io.mixeway.mixewayflowapi.integrations.scanner.secrets.service;

import io.mixeway.mixewayflowapi.db.entity.CodeRepo;
import io.mixeway.mixewayflowapi.db.entity.CodeRepoBranch;
import io.mixeway.mixewayflowapi.db.entity.Finding;
import io.mixeway.mixewayflowapi.db.entity.Settings;
import io.mixeway.mixewayflowapi.domain.finding.CreateFindingService;
import io.mixeway.mixewayflowapi.domain.settings.FindSettingsService;
import io.mixeway.mixewayflowapi.integrations.repo.apiclient.GitHubApiClientService;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.SecretScanningPatterns;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.dto.SecretScanningAlert;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.dto.SecretCandidate;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.dto.SecretScanningLocation;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.dto.SecretScanningOccurrence;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Adds to a secrets scan what GitHub secret scanning knows about the repository and Flow's own scan did not find.
 * Provider patterns come from the list without a secret type. Generic patterns and the AI-detected password are
 * asked for by {@code secret_type}, because that list leaves them out. Whatever goes wrong on GitHub's side leaves
 * the scan with Flow's findings only.
 */
@Service
@Log4j2
@RequiredArgsConstructor
public class SecretScanningAlertService {
    private static final Duration FETCH_TIMEOUT = Duration.ofMinutes(2);
    /** Gitleaks writes {@code commit:file:rule:line} at the end of the explanation. */
    private static final Pattern GITLEAKS_FINGERPRINT = Pattern.compile(
            "([0-9a-fA-F]{40}):(.+):([^:]+):(\\d+)\\s*$");
    private static final Pattern COMMIT_PATH_LINE = Pattern.compile("^([0-9a-fA-F]{40}):(.+):(\\d+)$");

    private final FindSettingsService findSettingsService;
    private final GitHubApiClientService gitHubApiClientService;
    private final CreateFindingService createFindingService;

    /** The findings of {@link #candidatesMissedByFlow}. */
    public List<Finding> findingsMissedByFlow(CodeRepo codeRepo, CodeRepoBranch codeRepoBranch, List<Finding> flowFindings) {
        return candidatesMissedByFlow(codeRepo, codeRepoBranch, flowFindings).stream()
                .map(SecretCandidate::finding)
                .toList();
    }

    /**
     * Open secret scanning alerts, at the files and lines Flow did not already report, as secret findings of the branch.
     * Empty unless GitHub Advanced Security is enabled. Secret scanning is not per branch, so the repository's open
     * alerts are added to the branch being scanned.
     */
    public List<SecretCandidate> candidatesMissedByFlow(CodeRepo codeRepo, CodeRepoBranch codeRepoBranch, List<Finding> flowFindings) {
        try {
            if (!appliesTo(codeRepo, codeRepoBranch)) {
                return List.of();
            }
            List<SecretScanningAlert> alerts = new ArrayList<>(fetch("provider patterns",
                    () -> gitHubApiClientService.fetchOpenSecretScanningAlerts(codeRepo)));
            for (String secretType : SecretScanningPatterns.GENERIC_AND_AI) {
                alerts.addAll(fetch(secretType,
                        () -> gitHubApiClientService.fetchOpenSecretScanningAlerts(codeRepo, secretType)));
            }
            List<SecretScanningAlert> open = distinctOpen(alerts);
            if (open.isEmpty()) {
                log.info("[Secret scanning] No open secret scanning alerts for {}", codeRepo.getName());
                return List.of();
            }
            List<SecretScanningOccurrence> places = new ArrayList<>();
            for (SecretScanningAlert alert : open) {
                places.addAll(placesOf(codeRepo, alert));
            }
            List<SecretScanningOccurrence> missed = placesMissedByFlow(places, flowFindings);
            log.info("[Secret scanning] {} of {} secret locations for {} were not found by Flow and are added",
                    missed.size(), places.size(), codeRepo.getName());
            List<SecretCandidate> candidates = new ArrayList<>();
            for (SecretScanningOccurrence place : missed) {
                Finding finding = createFindingService.mapSecretScanningOccurrenceToFinding(place, codeRepo, codeRepoBranch);
                if (finding != null) {
                    candidates.add(candidateOf(place, finding));
                }
            }
            return candidates;
        } catch (Exception e) {
            log.warn("[Secret scanning] Could not import secret scanning alerts for {}, keeping Flow's secret findings only: {}",
                    codeRepo.getName(), e.getMessage());
            return List.of();
        }
    }

    /** GitHub gives no matched text, entropy or commit date; the value only when the alert carries it. */
    private static SecretCandidate candidateOf(SecretScanningOccurrence place, Finding finding) {
        SecretScanningAlert alert = place.alert();
        String rule = alert.getSecretType() == null ? "" : alert.getSecretType();
        return new SecretCandidate(finding, alert.getSecret(), null,
                SecretScanningOccurrence.normalizedPath(place.path()), place.line(), place.commitSha(), null,
                rule, null, SecretCandidate.Origin.GITHUB);
    }

    private boolean appliesTo(CodeRepo codeRepo, CodeRepoBranch codeRepoBranch) {
        Settings settings = findSettingsService.get();
        if (settings == null || !settings.isEnableGithubAdvancedSecurity() || codeRepo.getType() != CodeRepo.RepoType.GITHUB) {
            return false;
        }
        if (codeRepo.getAccessToken() == null || codeRepo.getAccessToken().isBlank()) {
            log.warn("[Secret scanning] {} has no access token, secret scanning alerts are not imported", codeRepo.getName());
            return false;
        }
        return codeRepoBranch.getName() != null && !codeRepoBranch.getName().isBlank();
    }

    private List<SecretScanningAlert> fetch(String what, AlertCall call) {
        try {
            List<SecretScanningAlert> alerts = call.fetch().collectList().block(FETCH_TIMEOUT);
            return alerts == null ? List.of() : alerts;
        } catch (Exception e) {
            log.warn("[Secret scanning] Could not read {} alerts, continuing with the others: {}", what, e.getMessage());
            return List.of();
        }
    }

    private List<SecretScanningOccurrence> placesOf(CodeRepo codeRepo, SecretScanningAlert alert) {
        if (alert.getNumber() == null) {
            return List.of();
        }
        List<SecretScanningLocation> locations;
        try {
            locations = gitHubApiClientService.fetchSecretScanningLocations(codeRepo, alert.getNumber())
                    .collectList()
                    .block(FETCH_TIMEOUT);
        } catch (Exception e) {
            log.warn("[Secret scanning] Could not read locations of alert {} for {}: {}",
                    alert.getNumber(), codeRepo.getName(), e.getMessage());
            return List.of();
        }
        if (locations == null) {
            return List.of();
        }
        List<SecretScanningOccurrence> places = new ArrayList<>();
        for (SecretScanningLocation location : locations) {
            String path = location.path();
            String commit = location.commitSha();
            Integer line = location.line();
            if (commit == null || !commit.matches("(?i)[0-9a-f]{40}") || path == null || path.isBlank() || line == null || line <= 0) {
                continue;
            }
            places.add(new SecretScanningOccurrence(alert, commit, path, line));
        }
        return places;
    }

    /** Open alerts once each. The generic queries can repeat an alert the unfiltered list already returned. */
    static List<SecretScanningAlert> distinctOpen(List<SecretScanningAlert> alerts) {
        Map<Integer, SecretScanningAlert> byNumber = new LinkedHashMap<>();
        for (SecretScanningAlert alert : alerts) {
            if (alert.isOpen() && alert.getNumber() != null) {
                byNumber.putIfAbsent(alert.getNumber(), alert);
            }
        }
        return List.copyOf(byNumber.values());
    }

    /**
     * Locations Flow did not already report at the same commit, path and line. Gitleaks records that commit in the
     * fingerprint at the end of the explanation ({@code commit:file:rule:line}).
     */
    static List<SecretScanningOccurrence> placesMissedByFlow(List<SecretScanningOccurrence> places, List<Finding> flowFindings) {
        List<String> found = flowFindings.stream()
                .map(SecretScanningAlertService::placeKey)
                .filter(key -> key != null)
                .toList();
        List<SecretScanningOccurrence> missed = new ArrayList<>();
        List<String> added = new ArrayList<>();
        for (SecretScanningOccurrence place : places) {
            String key = place.placeKey();
            if (key == null || found.contains(key) || added.contains(key)) {
                continue;
            }
            added.add(key);
            missed.add(place);
        }
        return missed;
    }

    /** {@code commit:path:line} from the fingerprint in the explanation, or from a location that still carries the commit. */
    static String placeKey(Finding finding) {
        String fromFingerprint = placeKeyFromFingerprint(finding.getExplanation());
        if (fromFingerprint != null) {
            return fromFingerprint;
        }
        return placeKey(finding.getLocation());
    }

    static String placeKey(String location) {
        if (location == null) {
            return null;
        }
        Matcher matcher = COMMIT_PATH_LINE.matcher(location.trim());
        if (!matcher.matches()) {
            return null;
        }
        String path = SecretScanningOccurrence.normalizedPath(matcher.group(2));
        if (path == null) {
            return null;
        }
        return matcher.group(1).toLowerCase() + ":" + path + ":" + matcher.group(3);
    }

    private static String placeKeyFromFingerprint(String explanation) {
        if (explanation == null) {
            return null;
        }
        Matcher matcher = GITLEAKS_FINGERPRINT.matcher(explanation.trim());
        if (!matcher.find()) {
            return null;
        }
        String path = SecretScanningOccurrence.normalizedPath(matcher.group(2));
        if (path == null) {
            return null;
        }
        return matcher.group(1).toLowerCase() + ":" + path + ":" + matcher.group(4);
    }

    @FunctionalInterface
    private interface AlertCall {
        Flux<SecretScanningAlert> fetch();
    }
}
