package io.mixeway.mixewayflowapi.integrations.scanner.secrets.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.mixeway.mixewayflowapi.db.entity.CodeRepo;
import io.mixeway.mixewayflowapi.db.entity.CodeRepoBranch;
import io.mixeway.mixewayflowapi.db.entity.Finding;
import io.mixeway.mixewayflowapi.domain.finding.CreateFindingService;
import io.mixeway.mixewayflowapi.integrations.llm.service.LlmApiClient;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.dto.Secret;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.dto.SecretCandidate;
import io.mixeway.mixewayflowapi.utils.ScannerProcesses;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * Service responsible for running secret scanning using GitLeaks and processing the scan results.
 * This service detects secrets in the code repository and maps them to findings for further analysis.
 */
@Service
@Log4j2
@RequiredArgsConstructor
public class SecretsService {

    private final ObjectMapper objectMapper;
    private final CreateFindingService createFindingService;
    private final SecretScanningAlertService secretScanningAlertService;
    private final LlmApiClient llmApiClient;
    private final SecretFindingVerificationService secretFindingVerificationService;

    /** Hard timeout (minutes) for the gitleaks / filtering processes; overridable via SCAN_TIMEOUT_MINUTES. */
    @Value("${scan.timeout-minutes:30}")
    private int scanTimeoutMinutes;

    /**
     * Runs the GitLeaks secret scanning tool on the specified code repository and branch, processes the scan results,
     * and saves any detected secrets as findings.
     *
     * @param repoDir The directory of the code repository to be scanned.
     * @param codeRepo The code repository entity.
     * @param branch The branch of the code repository to be scanned.
     * @throws IOException If an I/O error occurs during the scanning or processing.
     * @throws InterruptedException If the scanning process is interrupted.
     */
    public void runGitleaks(String repoDir, CodeRepo codeRepo, CodeRepoBranch branch) throws IOException, InterruptedException {
        scanAndSave(repoDir, codeRepo, branch);
    }

    private List<SecretCandidate> scanAndSave(String repoDir, CodeRepo codeRepo, CodeRepoBranch branch) throws IOException, InterruptedException {
        List<SecretCandidate> candidates = scan(repoDir, codeRepo, branch);
        List<Finding> findings = candidates.stream()
                .map(SecretCandidate::finding)
                .collect(Collectors.toList());
        createFindingService.saveFindings(findings, branch, codeRepo, Finding.Source.SECRETS, null);
        return candidates;
    }

    /**
     * Scans the branch for secrets without saving anything.
     *
     * @return the secrets Gitleaks found and the filter kept, followed by those only GitHub secret scanning knows about
     */
    List<SecretCandidate> scan(String repoDir, CodeRepo codeRepo, CodeRepoBranch branch) throws IOException, InterruptedException {
        List<Secret> secrets;
        StringBuilder output = new StringBuilder();
        // The report holds every value in plain text, so it never lies in the checkout and does not outlive the scan.
        Path report = createGitleaksReport();
        try {
            ProcessBuilder pb = new ProcessBuilder("gitleaks", "detect", "--source", ".", "-r", report.toString());
            pb.directory(new File(repoDir));
            executeCommand(pb);
            secrets = objectMapper.readValue(report.toFile(), new TypeReference<List<Secret>>() {});

            String scriptPath = "/app/secrets_filtering_service.py";
            ProcessBuilder pythonPb = new ProcessBuilder("python3", scriptPath, report.toString());
            pythonPb.directory(new File(repoDir));
            pythonPb.redirectErrorStream(true);
            Process process = ScannerProcesses.start(pythonPb);
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    output.append(line);
                }
                if (!process.waitFor(scanTimeoutMinutes, TimeUnit.MINUTES)) {
                    log.warn("[GitLeaks SecretScan] Secret filtering did not finish within {} minutes. Terminating process [for: {}].",
                            scanTimeoutMinutes, repoDir);
                }
            } finally {
                ScannerProcesses.killTree(process);
            }
        } finally {
            deleteGitleaksReport(report);
        }

        String secretFilteringResult = output.toString();
        String result = secretFilteringResult.replaceAll("[\\[\\]\\s]", "");
        List<Boolean> filterResults = Arrays.stream(result.split(","))
                .map(s -> s.equalsIgnoreCase("true"))
                .collect(Collectors.toList());

        log.info("[GitLeaks SecretScan] GitLeaks Secret scan performed. Found {} threats [for: {}], recognized {} as valid findings.", secrets.size(), repoDir, filterResults.stream().filter(Boolean::booleanValue).count());
        List<Finding> findings = createFindingService.mapSecretsToFindings(secrets, branch, codeRepo);

        List<SecretCandidate> candidates = new ArrayList<>(gitleaksCandidates(secrets, findings, filterResults));
        log.info("[GitLeaks SecretScan] GitLeaks Secret scan results saved [for: {}]", repoDir);
        candidates.addAll(secretScanningAlertService.candidatesMissedByFlow(codeRepo, branch,
                candidates.stream().map(SecretCandidate::finding).collect(Collectors.toList())));
        return candidates;
    }

    /** An empty file in the system's temporary directory, readable by the application's user only. */
    static Path createGitleaksReport() throws IOException {
        return Files.createTempFile("gitleaks-", ".json").toAbsolutePath();
    }

    private static void deleteGitleaksReport(Path report) {
        try {
            Files.deleteIfExists(report);
        } catch (IOException e) {
            log.warn("[GitLeaks SecretScan] The report {} could not be deleted: {}", report, e.getClass().getSimpleName());
        }
    }

    /**
     * The Gitleaks secrets the filter kept, each with its finding. {@code findings} and {@code kept} follow the order
     * of {@code secrets}; a secret the filter gave no answer for is dropped.
     */
    static List<SecretCandidate> gitleaksCandidates(List<Secret> secrets, List<Finding> findings, List<Boolean> kept) {
        List<SecretCandidate> candidates = new ArrayList<>();
        for (int i = 0; i < findings.size() && i < kept.size(); i++) {
            if (kept.get(i)) {
                Secret secret = secrets.get(i);
                candidates.add(new SecretCandidate(findings.get(i), secret.getSecret(), secret.getMatch(),
                        secret.getFile(), secret.getStartLine(), secret.getCommit(), secret.getDate(),
                        secret.getRuleId(), secret.getEntropy(), SecretCandidate.Origin.GITLEAKS));
            }
        }
        return candidates;
    }

    /**
     * Runs the same scan as {@link #runGitleaks}, saves its findings and lets the LLM assess them when one is
     * configured for secrets.
     */
    public void runGitleaksWithLlmEvaluation(String repoDir, CodeRepo codeRepo, CodeRepoBranch branch) throws IOException, InterruptedException {
        List<SecretCandidate> candidates = scanAndSave(repoDir, codeRepo, branch);
        if (llmApiClient.isEnabled(Finding.Source.SECRETS)) {
            secretFindingVerificationService.verify(candidates, repoDir, codeRepo, branch);
        }
    }

    /**
     * Executes the command specified by the provided {@link ProcessBuilder} and waits for its completion.
     *
     * @param pb The {@link ProcessBuilder} that defines the command to be executed.
     * @throws IOException If an I/O error occurs during the execution of the command.
     * @throws InterruptedException If the process is interrupted while waiting for completion.
     */
    private void executeCommand(ProcessBuilder pb) throws IOException, InterruptedException {
        Process process = ScannerProcesses.start(pb);
        try {
            if (!process.waitFor(scanTimeoutMinutes, TimeUnit.MINUTES)) {
                log.warn("[GitLeaks SecretScan] gitleaks did not finish within {} minutes. Terminating process.", scanTimeoutMinutes);
            }
        } finally {
            ScannerProcesses.killTree(process);
        }
    }
}
