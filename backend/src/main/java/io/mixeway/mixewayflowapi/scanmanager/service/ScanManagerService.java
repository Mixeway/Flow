package io.mixeway.mixewayflowapi.scanmanager.service;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.mixeway.mixewayflowapi.db.entity.*;
import io.mixeway.mixewayflowapi.db.repository.CloudSubscriptionRepository;
import io.mixeway.mixewayflowapi.domain.cloudsubscription.UpdateCloudSubscriptionService;
import io.mixeway.mixewayflowapi.domain.coderepo.UpdateCodeRepoService;
import io.mixeway.mixewayflowapi.domain.finding.CreateFindingService;
import io.mixeway.mixewayflowapi.domain.settings.FindSettingsService;
import io.mixeway.mixewayflowapi.domain.vulnerability.FindVulnerabilityService;
import io.mixeway.mixewayflowapi.domain.vulnerability.UpdateVulnerabilityService;
import io.mixeway.mixewayflowapi.exceptions.GitException;
import io.mixeway.mixewayflowapi.exceptions.ScanThrottledException;
import io.mixeway.mixewayflowapi.integrations.repo.service.BitbucketScanReportService;
import io.mixeway.mixewayflowapi.integrations.repo.service.GitCommentService;
import io.mixeway.mixewayflowapi.integrations.repo.service.GitService;
import io.mixeway.mixewayflowapi.integrations.scanner.cloud_scanner.dto.CloudIssueReport;
import io.mixeway.mixewayflowapi.integrations.scanner.cloud_scanner.dto.CloudScannerReport;
import io.mixeway.mixewayflowapi.integrations.scanner.cloud_scanner.service.CloudIssueService;
import io.mixeway.mixewayflowapi.integrations.scanner.cloud_scanner.service.CloudScannerService;
import io.mixeway.mixewayflowapi.integrations.scanner.gitlab_scanner.service.GitLabScannerService;
import io.mixeway.mixewayflowapi.integrations.scanner.iac.service.IaCService;
import io.mixeway.mixewayflowapi.integrations.scanner.sast.service.SASTService;
import io.mixeway.mixewayflowapi.integrations.scanner.sast.service.SastLlmProgress;
import io.mixeway.mixewayflowapi.integrations.scanner.sca.apiclient.KEVApiClient;
import io.mixeway.mixewayflowapi.integrations.scanner.sca.dto.CatalogDto;
import io.mixeway.mixewayflowapi.integrations.scanner.sca.dto.VulnerabilityDto;
import io.mixeway.mixewayflowapi.integrations.scanner.sca.service.SCAGrypeService;
import io.mixeway.mixewayflowapi.integrations.scanner.sca.service.SCAService;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.service.SecretsService;
import io.mixeway.mixewayflowapi.integrations.scanner.zap.service.ZAPService;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.BodyInserters;
import org.springframework.web.reactive.function.client.WebClient;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;

import java.io.File;
import java.io.IOException;
import java.net.MalformedURLException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Service for managing and orchestrating code repository scans.
 */
@Service
@Log4j2
@RequiredArgsConstructor
public class ScanManagerService {

    private final GitService gitService;
    private final SecretsService secretsService;
    private final IaCService iaCService;
    private final SASTService sastService;
    private final SastLlmProgress sastLlmProgress;
    private final ZAPService zapService;
    private final ConcurrentHashMap<Long, Boolean> scanningRepos = new ConcurrentHashMap<>();
    private final UpdateCodeRepoService updateCodeRepoService;
    private final SCAService scaService;
    private final GitCommentService gitCommentService;
    private final BitbucketScanReportService bitbucketScanReportService;
    private final KEVApiClient kevApiClient;
    private final UpdateVulnerabilityService updateVulnerabilityService;
    private final CloudScannerService cloudScannerService;
    private final CloudIssueService cloudIssueService;
    private final UpdateCloudSubscriptionService updateCloudSubscriptionService;
    private final CreateFindingService createFindingService;
    private final CloudSubscriptionRepository cloudSubscriptionRepository;
    private final FindSettingsService findSettingsService;
    private final WebClient webClient;


    private final AtomicInteger zapScansRunning = new AtomicInteger(0);

    /**
     * Number of worker threads for the per-repository scan orchestrators ({@link #executorService}),
     * for the individual scanner tasks ({@link #scanExecutorService}), and the hard per-scanner /
     * per-orchestrator timeouts. All overridable via properties / environment so they can be tuned
     * without rebuilding the image (e.g. SCAN_EXECUTOR_THREADS, SCAN_TASK_THREADS,
     * SCAN_TIMEOUT_MINUTES in docker-compose).
     *
     * IMPORTANT: one repository scan consumes several scanExecutorService threads at once
     * (SAST + SCA + IaC + Secrets + ZAP). Keep scan.task-executor.threads comfortably larger than
     * scan.executor.threads * (scanners per repo) or the two pools starve each other.
     */
    @Value("${scan.executor.threads:10}")
    private int executorThreads;
    @Value("${scan.task-executor.threads:30}")
    private int scanExecutorThreads;
    @Value("${scan.max-concurrent:10}")
    private int maxConcurrentScans;
    /** Hard cap on how long a single scanner process may run before its task is abandoned. */
    @Value("${scan.timeout-minutes:30}")
    private int scanTimeoutMinutes;
    /** Overall per-repository scan deadline (cancels all scanner futures). Must exceed scan.timeout-minutes. */
    @Value("${scan.overall-timeout-minutes:120}")
    private int scanOverallTimeoutMinutes;

    private Semaphore semaphore; // Limit concurrent scans (initialized in @PostConstruct)
    //private final ConcurrentHashMap<Long, Lock> repoLocks = new ConcurrentHashMap<>(); // Ensure no parallel scans for the same repo
    private final ConcurrentHashMap<Long, Object> repoLocks = new ConcurrentHashMap<>();

    private ExecutorService executorService;
    private ExecutorService scanExecutorService;
    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(1);

    /** Builds the configurable thread pools once properties have been injected. */
    @PostConstruct
    void initScanPools() {
        this.semaphore = new Semaphore(maxConcurrentScans);
        this.executorService = Executors.newFixedThreadPool(executorThreads);
        this.scanExecutorService = Executors.newFixedThreadPool(scanExecutorThreads);
        log.info("[ScanManagerService] Scan pools initialized: executorThreads={}, taskThreads={}, maxConcurrent={}, scanTimeoutMin={}, overallTimeoutMin={}",
                executorThreads, scanExecutorThreads, maxConcurrentScans, scanTimeoutMinutes, scanOverallTimeoutMinutes);
    }
    /** One SAST LLM analysis at a time; further requests wait in this queue. */
    private final ThreadPoolExecutor sastLlmExecutor = singleAnalysisExecutor("sast-llm-analysis");
    /** One Secrets LLM analysis at a time; further requests wait in this queue. */
    private final ThreadPoolExecutor secretsLlmExecutor = singleAnalysisExecutor("secrets-llm-analysis");
    /** One job per repository at a time (scan, AI analysis, SBOM scan); further requests for the repo wait. */
    private final RepoScanQueue repoScanQueue = new RepoScanQueue();

    // Counters for tracking parallel scans
    private final AtomicInteger totalScansRunning = new AtomicInteger(0);
    private final AtomicInteger sastScansRunning = new AtomicInteger(0);
    private final AtomicInteger scaScansRunning = new AtomicInteger(0);
    private final AtomicInteger iacScansRunning = new AtomicInteger(0);
    private final AtomicInteger secretScansRunning = new AtomicInteger(0);
    private final AtomicInteger gitlabScansRunning = new AtomicInteger(0);
    private final FindVulnerabilityService findVulnerabilityService;

    // Throttling cache: Repositories being scanned or scanned within the last 30 minutes
    private final Cache<Long, Boolean> scanThrottler = Caffeine.newBuilder()
            .expireAfterWrite(10, TimeUnit.MINUTES)
            .build();
    private final GitLabScannerService gitLabScannerService;
    private final SCAGrypeService sCAGrypeService;

    /** The commit and merge request of a scan that left the dependencies to an SBOM from the pipeline. */
    private record AwaitedSbom(String commit, Long pullRequestId) {
    }

    /** Number of SBOMs uploaded by pipelines that are queued or being scanned, by repository id. */
    private final ConcurrentHashMap<Long, Integer> pipelineSbomScans = new ConcurrentHashMap<>();

    /** Scans whose SBOM the pipeline has yet to upload, by branch id. */
    private final Cache<Long, AwaitedSbom> awaitedSboms = Caffeine.newBuilder()
            .expireAfterWrite(6, TimeUnit.HOURS)
            .build();


    /**
     * Initiates a scan for a given repository and branch.
     * Implements throttling to prevent multiple scans within 5 minutes.
     *
     * @param codeRepo       The code repository to scan.
     * @param codeRepoBranch The branch of the code repository to scan.
     * @param commitId       The commit ID to scan. If null, the latest commit on the branch will be scanned.
     * @param iid            Optional merge request IID for processing merge comments.
     * @return {@code true} when the scan waits behind another scan or AI analysis of the same repository
     */
    public boolean scanRepository(CodeRepo codeRepo, CodeRepoBranch codeRepoBranch, String commitId, Long iid) {
        return requestScan(codeRepo, codeRepoBranch, commitId, iid, false) == ScanRequest.QUEUED;
    }

    /** What became of a request to scan a repository. */
    public enum ScanRequest {
        /** The scan is running. */
        STARTED,
        /** The scan waits behind another scan or AI analysis of the same repository. */
        QUEUED,
        /** Ignored: the repository is being scanned or was scanned a moment ago. */
        THROTTLED
    }

    /**
     * Like {@link #scanRepository}, and tells a throttled request apart from a started one.
     *
     * @param sbomFromPipeline the repository's pipeline builds the SBOM itself and uploads it with
     *                         {@link #scanRepositoryFromPipelineSbom}: the scan leaves the dependencies
     *                         alone and its verdict is held back until that SBOM has been scanned
     */
    public ScanRequest requestScan(CodeRepo codeRepo, CodeRepoBranch codeRepoBranch, String commitId, Long iid,
                                   boolean sbomFromPipeline) {
        // Get or create a lock object for the repository
        Object repoLock = repoLocks.computeIfAbsent(codeRepo.getId(), k -> new Object());

        synchronized (repoLock) {
            // Check if a scan is already running or was run within the last 5 minutes
            Boolean existing = scanThrottler.getIfPresent(codeRepo.getId());
            if (existing != null) {
                log.info("[ScanManagerService] Scan for repo {} is already running or was run within the last 10 minutes. Ignoring request.", codeRepo.getName());
                try {
                    // If you have the actual branch entity and commitId here, pass them.
                    // If not, default to the repo's default branch and commitId = null.
                    updateCodeRepoService.createThrottledScanInfo(codeRepo, codeRepo.getDefaultBranch(), commitId);
                    log.info("[ScanManagerService] Created throttled ScanInfo snapshot for repo {} (branch: {})",
                            codeRepo.getName(),
                            codeRepo.getDefaultBranch() != null ? codeRepo.getDefaultBranch().getName() : "<null>");
                } catch (Exception e) {
                    log.warn("[ScanManagerService] Unable to create throttled ScanInfo snapshot: {}", e.getMessage());
                }

                return ScanRequest.THROTTLED;
            }

            // Add repository to the throttler cache
            scanThrottler.put(codeRepo.getId(), Boolean.TRUE);
        }

        boolean queued = repoScanQueue.submit(codeRepo.getId(), executorService, () -> {
            try {
                // Set scan running status
                updateCodeRepoService.setScanRunning(codeRepo);

                String repoDir = "/tmp/" + codeRepo.getName();
                String commit = "";
//                AtomicBoolean scaScanPerformed = new AtomicBoolean(false);
                Future<?> timeoutFuture = null;

                try {
                    log.info("[ScanManagerService] Starting scan for {} with branch {}", codeRepo.getRepourl(), codeRepoBranch.getName());

                    validateInputs(codeRepo, codeRepoBranch);

                    String repoUrl = codeRepo.getRepourl();
                    io.mixeway.mixewayflowapi.db.entity.CodeRepo.RepoType repoType = codeRepo.getType();
                    String accessToken = codeRepo.getAccessToken();

                    // Clone or fetch the repository
                    commit = fetchRepository(commitId, repoUrl, accessToken, codeRepoBranch, repoDir, repoType);

                    // Run scans in parallel
                    Future<Void> secretScanFuture = runSecretScan(repoDir, codeRepo, codeRepoBranch);
//                    Future<Void> scaScanFuture = runSCAScan(repoDir, codeRepo, codeRepoBranch, scaScanPerformed); Dependency Track version
                    // With the SBOM coming from the pipeline the dependencies are scanned when it arrives.
                    Future<Void> scaScanFuture = sbomFromPipeline ? null : runSCAScan(repoDir, codeRepo, codeRepoBranch);
                    Future<Void> sastScanFuture = runSASTScan(repoDir, codeRepo, codeRepoBranch);
                    Future<Void> iacScanFuture = runIACScan(repoDir, codeRepo, codeRepoBranch);
                    Future<Void> gitlabScanFuture = null;
                    if (io.mixeway.mixewayflowapi.db.entity.CodeRepo.RepoType.GITLAB.equals(repoType)) {
                        gitlabScanFuture = runGitLabScan(codeRepo);
                    }
                    Future<Void> zapScanFuture = runZAPScan(repoDir, codeRepo, codeRepoBranch);

                    List<Future<Void>> scanFutures = new ArrayList<>(Arrays.asList(
                            secretScanFuture, sastScanFuture, iacScanFuture, zapScanFuture
                    ));
                    if (scaScanFuture != null) {
                        scanFutures.add(scaScanFuture);
                    }
                    if (gitlabScanFuture != null) {
                        scanFutures.add(gitlabScanFuture);
                    }


                    // Schedule a timeout task to cancel scans
                    timeoutFuture = this.scheduler.schedule(() -> {
                        // Cancel the scans
                        for (Future<Void> future : scanFutures) {
                            future.cancel(true);
                        }
                        log.error("[ScanManagerService] Scan timed out for repo {}.", codeRepo.getName());
                    }, scanOverallTimeoutMinutes, TimeUnit.MINUTES);

                    // Wait for all scans to complete, bounded so a hung scanner can never block
                    // this orchestrator thread (and thus the executor pool) indefinitely.
                    for (Future<Void> future : scanFutures) {
                        try {
                            future.get(scanOverallTimeoutMinutes, TimeUnit.MINUTES); // Wait for scan to complete
                        } catch (CancellationException ce) {
                            log.warn("[ScanManagerService] Scan task was cancelled.");
                        } catch (InterruptedException ie) {
                            log.warn("[ScanManagerService] Scan task was interrupted.");
                            Thread.currentThread().interrupt();
                        } catch (TimeoutException te) {
                            log.error("[ScanManagerService] Scan task exceeded {} min for repo {}; abandoning it.",
                                    scanOverallTimeoutMinutes, codeRepo.getName());
                            future.cancel(true);
                        } catch (ExecutionException ee) {
                            log.error("[ScanManagerService] Exception during scan task: {}", ee.getMessage(), ee);
                        }
                    }

                    // If scans completed before timeout, cancel the timeout task
                    if (timeoutFuture != null && !timeoutFuture.isDone()) {
                        timeoutFuture.cancel(false);
                    }

                } catch (Exception e) {
                    log.error("[ScanManagerService] Exception during scan, failed to fetch repository: {} - {}", codeRepo.getRepourl(), e.getMessage(), e);
                } finally {
                    // Update status
                    try {
//                        updateCodeRepoService.updateCodeRepoStatus(codeRepo, codeRepoBranch, scaScanPerformed.get(), commit);
                        updateCodeRepoService.updateCodeRepoStatus(codeRepo, codeRepoBranch, commit);
                    } catch (Exception updateEx) {
                        log.error("[ScanManagerService] Failed to update CodeRepo status for {}: {}", codeRepo.getName(), updateEx.getMessage(), updateEx);
                    }

                    // Clean up
                    try {
                        cleanUp(repoDir);
                    } catch (IOException cleanupEx) {
                        log.error("[ScanManagerService] Failed to clean up repository directory {}: {}", repoDir, cleanupEx.getMessage());
                    }

                    if (sbomFromPipeline) {
                        // The verdict (build status, merge request comment) waits for the SBOM.
                        awaitedSboms.put(codeRepoBranch.getId(), new AwaitedSbom(commit, iid));
                        try {
                            bitbucketScanReportService.publishAwaitingSbom(codeRepo, codeRepoBranch, commit);
                        } catch (Exception e) {
                            log.error("[Scan Service] Bitbucket publish while waiting for the SBOM failed for {}: {}",
                                    codeRepo.getName(), e.getMessage(), e);
                        }
                    } else if (CodeRepo.RepoType.BITBUCKET.equals(codeRepo.getType())) {
                        try {
                            bitbucketScanReportService.publishAfterScan(codeRepo, codeRepoBranch, commit, iid);
                        } catch (Exception e) {
                            log.error("[Scan Service] Bitbucket publish after scan failed for {}: {}", codeRepo.getName(), e.getMessage(), e);
                        }
                    } else if (iid != null && iid > 0) {
                        try {
                            gitCommentService.processMergeComment(codeRepo, codeRepoBranch, iid);
                        } catch (MalformedURLException e) {
                            log.error("[Scan Service] Unable to process Merge request - {}", e.getLocalizedMessage());
                        }
                    }
                }
            } finally {
                // Remove the repository from the locks map
                repoLocks.remove(codeRepo.getId());
            }
        });
        if (queued) {
            log.info("[ScanManagerService] Scan for repo {} added to queue, waiting for the running scan or AI analysis of this repo",
                    codeRepo.getName());
        }
        return queued ? ScanRequest.QUEUED : ScanRequest.STARTED;
    }

    /**
     * Whether an SBOM uploaded by the repository's pipeline is still waiting to be scanned or being
     * scanned - until it is, the findings of the repository are not the result of the pipeline's scan.
     */
    public boolean isPipelineSbomScanPending(Long repoId) {
        return pipelineSbomScans.containsKey(repoId);
    }

    public void scanRepositorySync(CodeRepo codeRepo, CodeRepoBranch codeRepoBranch, String commitId, Long iid) {
        // Get or create a lock object for the repository
        Object repoLock = repoLocks.computeIfAbsent(codeRepo.getId(), k -> new Object());

        synchronized (repoLock) {
            // Check if a scan is already running or was run within the last 5 minutes
            Boolean existing = scanThrottler.getIfPresent(codeRepo.getId());
            if (existing != null) {
                log.info("[ScanManagerService] Scan for repo {} is already running or was run within the last 10 minutes. Ignoring request.", codeRepo.getName());
                try {
                    // If you have the actual branch entity and commitId here, pass them.
                    // If not, default to the repo's default branch and commitId = null.
                    updateCodeRepoService.createThrottledScanInfo(codeRepo, codeRepo.getDefaultBranch(), commitId);
                    log.info("[ScanManagerService] Created throttled ScanInfo snapshot for repo {} (branch: {})",
                            codeRepo.getName(),
                            codeRepo.getDefaultBranch() != null ? codeRepo.getDefaultBranch().getName() : "<null>");
                } catch (Exception e) {
                    log.warn("[ScanManagerService] Unable to create throttled ScanInfo snapshot: {}", e.getMessage());
                }

                return;
            }

            // Add repository to the throttler cache
            scanThrottler.put(codeRepo.getId(), Boolean.TRUE);
        }

        boolean ran = repoScanQueue.runBlocking(codeRepo.getId(), () -> {
            try {
                // Set scan running status
                updateCodeRepoService.setScanRunning(codeRepo);

                String repoDir = "/tmp/" + codeRepo.getName();
                String commit = "";
//                AtomicBoolean scaScanPerformed = new AtomicBoolean(false);
                Future<?> timeoutFuture = null;

                try {
                    log.info("[ScanManagerService] Starting scan for {} with branch {}", codeRepo.getRepourl(), codeRepoBranch.getName());

                    validateInputs(codeRepo, codeRepoBranch);

                    String repoUrl = codeRepo.getRepourl();
                    io.mixeway.mixewayflowapi.db.entity.CodeRepo.RepoType repoType = codeRepo.getType();
                    String accessToken = codeRepo.getAccessToken();

                    // Clone or fetch the repository
                    commit = fetchRepository(commitId, repoUrl, accessToken, codeRepoBranch, repoDir, repoType);

                    // Run scans in parallel
                    Future<Void> secretScanFuture = runSecretScan(repoDir, codeRepo, codeRepoBranch);
//                    Future<Void> scaScanFuture = runSCAScan(repoDir, codeRepo, codeRepoBranch, scaScanPerformed); Dependency Track version
                    Future<Void> scaScanFuture = runSCAScan(repoDir, codeRepo, codeRepoBranch);
                    Future<Void> sastScanFuture = runSASTScan(repoDir, codeRepo, codeRepoBranch);
                    Future<Void> iacScanFuture = runIACScan(repoDir, codeRepo, codeRepoBranch);
                    Future<Void> gitlabScanFuture = null;
                    if (io.mixeway.mixewayflowapi.db.entity.CodeRepo.RepoType.GITLAB.equals(repoType)) {
                        gitlabScanFuture = runGitLabScan(codeRepo);
                    }
                    Future<Void> zapScanFuture = runZAPScan(repoDir, codeRepo, codeRepoBranch);

                    List<Future<Void>> scanFutures = new ArrayList<>(Arrays.asList(
                            secretScanFuture, scaScanFuture, sastScanFuture, iacScanFuture, zapScanFuture
                    ));
                    if (gitlabScanFuture != null) {
                        scanFutures.add(gitlabScanFuture);
                    }


                    // Schedule a timeout task to cancel scans
                    timeoutFuture = this.scheduler.schedule(() -> {
                        // Cancel the scans
                        for (Future<Void> future : scanFutures) {
                            future.cancel(true);
                        }
                        log.error("[ScanManagerService] Scan timed out for repo {}.", codeRepo.getName());
                    }, scanOverallTimeoutMinutes, TimeUnit.MINUTES);

                    // Wait for all scans to complete, bounded so a hung scanner can never block
                    // this orchestrator thread (and thus the executor pool) indefinitely.
                    for (Future<Void> future : scanFutures) {
                        try {
                            future.get(scanOverallTimeoutMinutes, TimeUnit.MINUTES); // Wait for scan to complete
                        } catch (CancellationException ce) {
                            log.warn("[ScanManagerService] Scan task was cancelled.");
                        } catch (InterruptedException ie) {
                            log.warn("[ScanManagerService] Scan task was interrupted.");
                            Thread.currentThread().interrupt();
                        } catch (TimeoutException te) {
                            log.error("[ScanManagerService] Scan task exceeded {} min for repo {}; abandoning it.",
                                    scanOverallTimeoutMinutes, codeRepo.getName());
                            future.cancel(true);
                        } catch (ExecutionException ee) {
                            log.error("[ScanManagerService] Exception during scan task: {}", ee.getMessage(), ee);
                        }
                    }

                    // If scans completed before timeout, cancel the timeout task
                    if (timeoutFuture != null && !timeoutFuture.isDone()) {
                        timeoutFuture.cancel(false);
                    }

                } catch (Exception e) {
                    log.error("[ScanManagerService] Exception during scan, failed to fetch repository: {} - {}", codeRepo.getRepourl(), e.getMessage(), e);
                } finally {
                    // Update status
                    try {
//                        updateCodeRepoService.updateCodeRepoStatus(codeRepo, codeRepoBranch, scaScanPerformed.get(), commit); Dependency Track version
                         updateCodeRepoService.updateCodeRepoStatus(codeRepo, codeRepoBranch, commit);
                    } catch (Exception updateEx) {
                        log.error("[ScanManagerService] Failed to update CodeRepo status for {}: {}", codeRepo.getName(), updateEx.getMessage(), updateEx);
                    }

                    // Clean up
                    try {
                        cleanUp(repoDir);
                    } catch (IOException cleanupEx) {
                        log.error("[ScanManagerService] Failed to clean up repository directory {}: {}", repoDir, cleanupEx.getMessage());
                    }

                    if (CodeRepo.RepoType.BITBUCKET.equals(codeRepo.getType())) {
                        try {
                            bitbucketScanReportService.publishAfterScan(codeRepo, codeRepoBranch, commit, iid);
                        } catch (Exception e) {
                            log.error("[Scan Service] Bitbucket publish after scan failed for {}: {}", codeRepo.getName(), e.getMessage(), e);
                        }
                    } else if (iid != null && iid > 0) {
                        try {
                            gitCommentService.processMergeComment(codeRepo, codeRepoBranch, iid);
                        } catch (MalformedURLException e) {
                            log.error("[Scan Service] Unable to process Merge request - {}", e.getLocalizedMessage());
                        }
                    }
                }
            } finally {
                // Remove the repository from the locks map
                repoLocks.remove(codeRepo.getId());
            }
        });
        if (!ran) {
            log.warn("[ScanManagerService] Interrupted while waiting for the running job of repo {}; scan skipped", codeRepo.getName());
        }
    }

    private Future<Void> runSecretScan(String repoDir, CodeRepo codeRepo, CodeRepoBranch codeRepoBranch) {
        Callable<Void> task = () -> {
            int currentSecretScans = secretScansRunning.incrementAndGet();
            log.info("[ScanManagerService] Starting new Secret scan, parallel Secret scans running {}", currentSecretScans);

            try {
                log.info("[ScanManagerService] Starting Secret scan... [for: {}]", repoDir);
                secretsService.runGitleaks(repoDir, codeRepo, codeRepoBranch);
            } catch (IOException | InterruptedException e) {
                if (Thread.currentThread().isInterrupted()) {
                    log.warn("[ScanManagerService] Secret scan interrupted for {}.", codeRepo.getRepourl());
                    Thread.currentThread().interrupt();
                } else {
                    log.error("[ScanManagerService] An error occurred during Secret scan for {}.", codeRepo.getRepourl());
                }
            } finally {
                int remainingSecretScans = secretScansRunning.decrementAndGet();
                log.debug("[ScanManagerService] Secret scan completed, parallel Secret scans running {}", remainingSecretScans);
            }
            return null;
        };
        return scanExecutorService.submit(task);
    }

// Dependency Track version
//    private Future<Void> runSCAScan(String repoDir, CodeRepo codeRepo, CodeRepoBranch codeRepoBranch, AtomicBoolean scaScanPerformed) {
//        Callable<Void> task = () -> {
//            int currentScaScans = scaScansRunning.incrementAndGet();
//            log.info("[ScanManagerService] Starting new SCA scan, parallel SCA scans running {}", currentScaScans);
//
//            try {
//                log.info("[ScanManagerService] Starting SCA scan... [for: {}]", repoDir);
//                scaScanPerformed.set(scaService.runScan(repoDir, codeRepo, codeRepoBranch));
//            } catch (Exception e) {
//                if (Thread.currentThread().isInterrupted()) {
//                    log.warn("[ScanManagerService] SCA scan interrupted for {}.", codeRepo.getRepourl());
//                    Thread.currentThread().interrupt();
//                } else {
//                    log.error("[ScanManagerService] An error occurred during SCA scan for {} - {}.", codeRepo.getRepourl(), e.getLocalizedMessage());
//                    e.printStackTrace();
//                }
//            } finally {
//                int remainingScaScans = scaScansRunning.decrementAndGet();
//                log.debug("[ScanManagerService] SCA scan completed, parallel SCA scans running {}", remainingScaScans);
//            }
//            return null;
//        };
//        return scanExecutorService.submit(task);
//    }

    private Future<Void> runSCAScan(String repoDir, CodeRepo codeRepo, CodeRepoBranch codeRepoBranch) {
        Callable<Void> task = () -> {
            int currentScaScans = scaScansRunning.incrementAndGet();
            log.info("[ScanManagerService] Starting new SCA scan, parallel SCA scans running {}", currentScaScans);

            try {
                log.info("[ScanManagerService] Starting SCA scan... [for: {}]", repoDir);
                sCAGrypeService.runGrype(repoDir, codeRepo, codeRepoBranch);
            } catch (Exception e) {
                if (Thread.currentThread().isInterrupted()) {
                    log.warn("[ScanManagerService] SCA scan interrupted for {}.", codeRepo.getRepourl());
                    Thread.currentThread().interrupt();
                } else {
                    log.error("[ScanManagerService] SCA scan failed for {}: {}", codeRepo.getRepourl(), e.getMessage());
                }
            } finally {
                int remainingScaScans = scaScansRunning.decrementAndGet();
                log.debug("[ScanManagerService] SCA scan completed, parallel SCA scans running {}", remainingScaScans);
            }
            return null;
        };
        return scanExecutorService.submit(task);
    }

    private Future<Void> runSASTScan(String repoDir, CodeRepo codeRepo, CodeRepoBranch codeRepoBranch) {
        Callable<Void> task = () -> {
            int currentSastScans = sastScansRunning.incrementAndGet();
            log.info("[ScanManagerService] Starting new SAST scan, parallel SAST scans running {}", currentSastScans);

            try {
                log.info("[ScanManagerService] Starting SAST scan... [for: {}]", repoDir);
                sastService.runBearerScan(repoDir, codeRepo, codeRepoBranch);
            } catch (Exception e) {
                if (Thread.currentThread().isInterrupted()) {
                    log.warn("[ScanManagerService] SAST scan interrupted for {}.", codeRepo.getRepourl());
                    Thread.currentThread().interrupt();
                } else {
                    log.error("[ScanManagerService] SAST scan failed for {}: {} - {}",
                            codeRepo.getRepourl(),
                            e.getClass().getSimpleName(),
                            e.getMessage());
                }
            } finally {
                int remainingSastScans = sastScansRunning.decrementAndGet();
                log.debug("[ScanManagerService] SAST scan completed, parallel SAST scans running {}", remainingSastScans);
            }
            return null;
        };
        return scanExecutorService.submit(task);
    }

    private Future<Void> runIACScan(String repoDir, CodeRepo codeRepo, CodeRepoBranch codeRepoBranch) {
        Callable<Void> task = () -> {
            int currentIacScans = iacScansRunning.incrementAndGet();
            log.info("[ScanManagerService] Starting new IAC scan, parallel IAC scans running {}", currentIacScans);

            try {
                log.info("[ScanManagerService] Starting IAC scan... [for: {}]", repoDir);
                iaCService.runKics(repoDir, codeRepo, codeRepoBranch);
            } catch (Exception e) {
                if (Thread.currentThread().isInterrupted()) {
                    log.warn("[ScanManagerService] IAC scan interrupted for {}.", codeRepo.getRepourl());
                    Thread.currentThread().interrupt();
                } else {
                    log.error("[ScanManagerService] An error occurred during IAC scan for {}.", codeRepo.getRepourl());
                }
            } finally {
                int remainingIacScans = iacScansRunning.decrementAndGet();
                log.debug("[ScanManagerService] IAC scan completed, parallel IAC scans running {}", remainingIacScans);
            }
            return null;
        };
        return scanExecutorService.submit(task);
    }

    private Future<Void> runGitLabScan(CodeRepo codeRepo) {
        Callable<Void> task = () -> {
            int currentGitLabScans = gitlabScansRunning.incrementAndGet();
            log.info("[ScanManagerService] Starting new GitLab scan, parallel GitLab scans running {}", currentGitLabScans);

            try {
                log.info("[ScanManagerService] Starting GitLab scan... [for: {}]", codeRepo.getName());
                gitLabScannerService.runGitLabScan(codeRepo);
            } catch (Exception e) {
                if (Thread.currentThread().isInterrupted()) {
                    log.warn("[ScanManagerService] GitLab scan interrupted for {}.", codeRepo.getRepourl());
                    Thread.currentThread().interrupt();
                } else {
                    log.error("[ScanManagerService] An error occurred during GitLab scan for {}.", codeRepo.getRepourl());
                }
            } finally {
                int remainingGitLabScans = gitlabScansRunning.decrementAndGet();
                log.debug("[ScanManagerService] GitLab scan completed, parallel GitLab scans running {}", remainingGitLabScans);
            }
            return null;
        };
        return scanExecutorService.submit(task);
    }

    /**
     * Validates the provided inputs for the scan.
     *
     * @param codeRepo The code repository.
     * @param codeRepoBranch The branch of the code repository.
     */
    private void validateInputs(CodeRepo codeRepo, CodeRepoBranch codeRepoBranch) {
        if (codeRepo == null || codeRepoBranch == null) {
            throw new IllegalArgumentException("CodeRepo and CodeRepoBranch must be provided");
        }
    }

    /**
     * Clones the repo and runs LLM-based false positive verification on existing findings
     * for the requested source (SAST or SECRETS).
     * SAST and Secrets each have their own queue, and each queue runs one analysis at a time.
     * The analysis also waits for any scan or other AI analysis already running for the same repository.
     *
     * @return {@code true} when the evaluation has to wait behind other LLM evaluations of the same source
     *         or behind another job of the same repository
     */
    public boolean runLlmEvaluation(CodeRepo codeRepo, CodeRepoBranch codeRepoBranch, Finding.Source source) {
        ThreadPoolExecutor queue = llmExecutor(source);
        int waiting = queue.getQueue().size();
        int running = queue.getActiveCount();
        boolean llmQueued = running >= queue.getMaximumPoolSize() || waiting > 0;
        boolean trackSastProgress = source == Finding.Source.SAST;
        if (trackSastProgress) {
            sastLlmProgress.queue(codeRepo.getId());
        }
        boolean repoQueued;
        try {
            repoQueued = submitLlmEvaluation(codeRepo, codeRepoBranch, source, queue, trackSastProgress);
        } catch (RuntimeException e) {
            if (trackSastProgress) {
                sastLlmProgress.clear(codeRepo.getId());
            }
            throw e;
        }
        boolean queued = llmQueued || repoQueued;
        if (queued) {
            log.info("[ScanManagerService] {} AI scan for [{} / {}] added to queue (AI running={}, AI waiting={}, waiting for repo job={})",
                    source, codeRepo.getRepourl(), codeRepoBranch.getName(), running, waiting, repoQueued);
        } else {
            log.info("[ScanManagerService] {} AI scan for [{} / {}] accepted, starting immediately",
                    source, codeRepo.getRepourl(), codeRepoBranch.getName());
        }
        return queued;
    }

    private boolean submitLlmEvaluation(CodeRepo codeRepo, CodeRepoBranch codeRepoBranch, Finding.Source source,
                                        ThreadPoolExecutor queue, boolean trackSastProgress) {
        return repoScanQueue.submit(codeRepo.getId(), queue, () -> {
            String repoDir = llmRepoDir(codeRepo, source);
            String repoUrl = codeRepo.getRepourl();
            String accessToken = codeRepo.getAccessToken();
            CodeRepo.RepoType repoType = codeRepo.getType();

            try {
                if (trackSastProgress) {
                    sastLlmProgress.prepare(codeRepo.getId());
                }
                log.info("[ScanManagerService] LLM analysis for {} and {} started", source, repoUrl);
                log.debug("[ScanManagerService] Starting {} LLM evaluation for [{} / {}], waiting in queue {}",
                        source, codeRepo.getRepourl(), codeRepoBranch.getName(), queue.getQueue().size());
                fetchRepository(null, repoUrl, accessToken, codeRepoBranch, repoDir, repoType);
                if (source == Finding.Source.SECRETS) {
                    secretsService.runGitleaksWithLlmEvaluation(repoDir, codeRepo, codeRepoBranch);
                } else {
                    sastService.runBearerScanWithLlmEvaluation(repoDir, codeRepo, codeRepoBranch);
                }
                log.info("[ScanManagerService] LLM analysis for {} and {} finished", source, repoUrl);
            } catch (Throwable t) {
                Thread.interrupted(); // clear interrupt flag so log.error can write
                log.error("[ScanManagerService] {} LLM evaluation failed for [{} / {}]: {}",
                        source, codeRepo.getRepourl(), codeRepoBranch.getName(), t.getMessage(), t);
            } finally {
                if (trackSastProgress) {
                    sastLlmProgress.clear(codeRepo.getId());
                }
                try {
                    cleanUp(repoDir);
                } catch (IOException cleanupEx) {
                    log.error("[ScanManagerService] Failed to clean up after LLM evaluation {}: {}", repoDir, cleanupEx.getMessage());
                }
            }
        });
    }

    private ThreadPoolExecutor llmExecutor(Finding.Source source) {
        return switch (source) {
            case SECRETS -> secretsLlmExecutor;
            case SAST -> sastLlmExecutor;
            default -> throw new IllegalArgumentException("LLM evaluation does not support " + source);
        };
    }

    /**
     * Checkout path isolated from regular scans and from the other LLM queue,
     * so a SAST analysis and a Secrets analysis can run at the same time.
     */
    private String llmRepoDir(CodeRepo codeRepo, Finding.Source source) {
        String suffix = source == Finding.Source.SECRETS ? "secrets" : "sast";
        return "/tmp/" + codeRepo.getName() + "-llm-" + suffix;
    }

    private static ThreadPoolExecutor singleAnalysisExecutor(String threadName) {
        return new ThreadPoolExecutor(
                1,
                1,
                0L,
                TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>(),
                runnable -> {
                    Thread thread = new Thread(runnable, threadName);
                    thread.setDaemon(false);
                    return thread;
                });
    }

    private String fetchRepository(String commitId, String repoUrl, String accessToken,
                                   CodeRepoBranch codeRepoBranch, String repoDir,
                                   io.mixeway.mixewayflowapi.db.entity.CodeRepo.RepoType repoType)
            throws IOException, InterruptedException {

        if (commitId == null || "0000000000000000000000000000000000000000".equals(commitId)) {
            log.info("[ScanManagerService] Zero commit ID detected. Getting latest commit from branch: {}",
                    codeRepoBranch.getName());
            return gitService.fetchBranch(repoUrl, accessToken, codeRepoBranch, repoDir, repoType);
        } else {
            try {
                gitService.fetchCommit(repoUrl, accessToken, commitId, repoDir, repoType);
                gitService.checkoutCommit(repoDir, commitId);
                return commitId;
            } catch (GitException e) {
                log.warn("[ScanManagerService] Failed to fetch commit {}: {}. Getting latest commit from branch: {}",
                        commitId, e.getMessage(), codeRepoBranch.getName());
                cleanUp(repoDir);
                new File(repoDir).mkdirs();
                return gitService.fetchBranch(repoUrl, accessToken, codeRepoBranch, repoDir, repoType);
            }
        }
    }

    /**
     * Cleans up the repository directory after scanning.
     *
     * @param repoDir The repository directory to clean up.
     * @throws IOException If an I/O error occurs during cleanup.
     */
    private void cleanUp(String repoDir) throws IOException {
        File dir = new File(repoDir);
        if (dir.exists()) {
            int attempts = 0;
            IOException lastException = null;

            while (attempts < 3 && dir.exists()) {
                attempts++;
                try {
                    deleteDirectory(dir);
                    lastException = null;
                    break;
                } catch (IOException e) {
                    lastException = e;
                    log.warn("[ScanManagerService] Cleanup attempt {} failed for {}: {}", attempts, repoDir, e.getMessage());
                    try {
                        Thread.sleep(500L * attempts);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }

            // Last resort on Linux containers: force remove with rm -rf.
            if (dir.exists()) {
                try {
                    Process rmProcess = new ProcessBuilder("rm", "-rf", repoDir).start();
                    boolean finished = rmProcess.waitFor(30, TimeUnit.SECONDS);
                    if (!finished) {
                        rmProcess.destroyForcibly();
                    }
                } catch (Exception e) {
                    log.warn("[ScanManagerService] Force cleanup command failed for {}: {}", repoDir, e.getMessage());
                }
            }

            if (dir.exists()) {
                String reason = lastException != null ? lastException.getMessage() : "unknown reason";
                throw new IOException("Repository directory still exists after cleanup attempts: " + repoDir + " (" + reason + ")");
            }

            log.info("[ScanManagerService] Successfully cleaned up directory: {}", repoDir);
        } else {
            log.warn("[ScanManagerService] Directory does not exist: {}", repoDir);
        }
    }

    /**
     * Recursively deletes a directory and its contents.
     *
     * @param dir The directory to delete.
     * @throws IOException If an I/O error occurs during deletion.
     */
    private void deleteDirectory(File dir) throws IOException {
        Path rootPath = dir.toPath();
        if (!Files.exists(rootPath)) {
            return;
        }

        List<Path> failedDeletes = new ArrayList<>();

        // Delete children before parents.
        try (var paths = Files.walk(rootPath)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    File file = path.toFile();
                    if (!file.canWrite()) {
                        // Best-effort: some repos contain read-only files.
                        file.setWritable(true);
                    }
                    Files.deleteIfExists(path);
                } catch (Exception ex) {
                    failedDeletes.add(path);
                }
            });
        }

        if (!failedDeletes.isEmpty()) {
            String firstFailedPath = failedDeletes.get(0).toString();
            throw new IOException("Failed to delete " + failedDeletes.size() + " path(s). First: " + firstFailedPath);
        }
    }

    public void runCloudScansForAllSubscriptions() {
        Settings settings = findSettingsService.get();
        String wizClientID = settings.getWizClientId();
        String wizSecret = settings.getWizSecret();
        String wizAuthToken = generateWizAuthToken(wizClientID, wizSecret);

        if (wizClientID == null || wizClientID.isEmpty()) {
            throw new IllegalStateException("Wiz clientID is not configured in settings.");
        }

        if (wizSecret == null || wizSecret.isEmpty()) {
            throw new IllegalStateException("Wiz secret is not configured in settings.");
        }

        List<CloudSubscription> cloudSubscriptions = cloudSubscriptionRepository.findAll();
        for (CloudSubscription cloudSubscription : cloudSubscriptions) {
            try {
                log.info("[CloudScannerService] Scanning {}", cloudSubscription.getExternal_project_name());
                cloudSubscription.updateCloudSubscriptionScanStatus(CloudSubscription.ScanStatus.RUNNING);
                cloudSubscriptionRepository.save(cloudSubscription);
                CloudScannerReport cloudScannerReport = cloudScannerService.runCloudScanner(cloudSubscription.getName(), wizAuthToken);
                CloudIssueReport cloudIssueReport = cloudIssueService.runCloudIssueScanner(cloudSubscription.getName(), wizAuthToken);
                List<Finding> findings = createFindingService.mapCloudScannerReportToFindings(cloudScannerReport, cloudSubscription);
                List<Finding> issues = createFindingService.mapCloudIssueReportToFindings(cloudIssueReport, cloudSubscription);

                if (findings.isEmpty() && issues.isEmpty()) {
                    log.info("[CloudScannerService] No findings for subscription: {}", cloudSubscription.getExternal_project_name());
                    updateCloudSubscriptionService.updateCloudSubscriptionScanStatus(cloudSubscription);
                    findings = new ArrayList<>();
                    issues = new ArrayList<>();
                }

                createFindingService.saveFindings(findings, null, null, Finding.Source.CLOUD_SCANNER, cloudSubscription);
                createFindingService.saveFindings(issues, null, null, Finding.Source.CLOUD_ISSUE, cloudSubscription);
                updateCloudSubscriptionService.updateCloudSubscriptionScanStatus(cloudSubscription);
            } catch (Exception e) {
                log.error("Error running cloud scan for project ID {}: {}", cloudSubscription.getName(), e.getMessage(), e);
            }
        }
    }

    public void runCloudScan(CloudSubscription cloudSubscription) {
        Settings settings = findSettingsService.get();
        String wizClientID = settings.getWizClientId();
        String wizSecret = settings.getWizSecret();
        String wizAuthToken = generateWizAuthToken(wizClientID, wizSecret);

        if (wizClientID == null || wizClientID.isEmpty()) {
            throw new IllegalStateException("Wiz clientID is not configured in settings.");
        }

        if (wizSecret == null || wizSecret.isEmpty()) {
            throw new IllegalStateException("Wiz secret is not configured in settings.");
        }

        try {
            log.info("[CloudScannerService] Scanning {}", cloudSubscription.getExternal_project_name());
            cloudSubscription.updateCloudSubscriptionScanStatus(CloudSubscription.ScanStatus.RUNNING);
            cloudSubscriptionRepository.save(cloudSubscription);
            CloudScannerReport cloudScannerReport = cloudScannerService.runCloudScanner(cloudSubscription.getName(), wizAuthToken);
            CloudIssueReport cloudIssueReport = cloudIssueService.runCloudIssueScanner(cloudSubscription.getName(), wizAuthToken);
            List<Finding> findings = createFindingService.mapCloudScannerReportToFindings(cloudScannerReport, cloudSubscription);
            List<Finding> issues = createFindingService.mapCloudIssueReportToFindings(cloudIssueReport, cloudSubscription);

            if (findings.isEmpty() && issues.isEmpty()) {
                log.info("[CloudScannerService] No findings for subscription: {}", cloudSubscription.getExternal_project_name());
                updateCloudSubscriptionService.updateCloudSubscriptionScanStatus(cloudSubscription);
                findings = new ArrayList<>();
                issues = new ArrayList<>();
            }


            createFindingService.saveFindings(findings, null, null, Finding.Source.CLOUD_SCANNER, cloudSubscription);
            createFindingService.saveFindings(issues, null, null, Finding.Source.CLOUD_ISSUE, cloudSubscription);
            updateCloudSubscriptionService.updateCloudSubscriptionScanStatus(cloudSubscription);
        } catch (Exception e) {
            log.error("Error running cloud scan for project ID {}: {}", cloudSubscription.getName(), e.getMessage(), e);
        }
    }

    public String generateWizAuthToken(String clientId, String clientSecret) {
        String body = "grant_type=client_credentials&client_id=" + clientId + "&client_secret=" + clientSecret + "&audience=wiz-api";

        String responseContent = webClient.post()
                .uri("https://auth.app.wiz.io/oauth/token")
                .header("Content-Type", "application/x-www-form-urlencoded")
                .body(BodyInserters.fromValue(body))
                .retrieve()
                .bodyToMono(String.class)
                .block();

        JsonObject jsonResponse = JsonParser.parseString(responseContent).getAsJsonObject();
        if (!jsonResponse.has("access_token")) {
            throw new IllegalStateException("Failed to fetch Wiz auth token.");
        }
        return jsonResponse.get("access_token").getAsString();
    }

    public void processKEV(){
        CatalogDto catalogDto = kevApiClient.loadKev().block();
        log.info("[KEV] Processing KEV...");
        // Extract all cveIDs from the vulnerabilities in the DTO
        List<String> cveIds = catalogDto.getVulnerabilities().stream()
                .map(VulnerabilityDto::getCveID)
                .filter(Objects::nonNull)
                .collect(Collectors.toList());

        if (cveIds.isEmpty()) {
            return;
        }

        // Fetch existing vulnerabilities from the database matching the cveIDs
        List<Vulnerability> existingVulnerabilities = findVulnerabilityService.getByNameIn(cveIds);

        // Map cveID to Vulnerability entity for quick lookup
        Map<String, Vulnerability> vulnerabilityMap = existingVulnerabilities.stream()
                .collect(Collectors.toMap(Vulnerability::getName, Function.identity()));

        // Iterate over vulnerabilities in the DTO
        for (VulnerabilityDto vulnerabilityDto : catalogDto.getVulnerabilities()) {
            String cveID = vulnerabilityDto.getCveID();

            if (cveID == null) {
                continue; // Ignore vulnerabilities without cveID
            }

            Vulnerability vulnerability = vulnerabilityMap.get(cveID);

            if (vulnerability != null) {
                // Vulnerability found in database, execute addExploit
                updateVulnerabilityService.addExploit(vulnerability,String.join(",", vulnerabilityDto.getCwes()));
            } else {
                // Vulnerability not found, ignore
                log.debug("Vulnerability with cveID {} not found in database.", cveID);
            }
        }
        log.info("[KEV] Done processing KEV...");

    }
    /**
     * Runs an SCA (Grype) scan using a CycloneDX JSON SBOM already stored as {@code sbom.json} under {@code workDir}.
     * Does not clone the repository. Uses the same per-repo throttle as full scans.
     *
     * @param workDir directory containing {@code sbom.json}; deleted after the scan attempt
     */
    public void scanRepositoryFromUploadedSbom(CodeRepo codeRepo, CodeRepoBranch codeRepoBranch, Path workDir) {
        Object repoLock = repoLocks.computeIfAbsent(codeRepo.getId(), k -> new Object());

        synchronized (repoLock) {
            if (scanThrottler.getIfPresent(codeRepo.getId()) != null) {
                throw new ScanThrottledException(
                        "A scan for this repository was started recently. Please wait before uploading again.");
            }
            scanThrottler.put(codeRepo.getId(), Boolean.TRUE);
        }

        String workDirPath = workDir.toAbsolutePath().toString();

        repoScanQueue.submit(codeRepo.getId(), executorService, () -> {
            try {
                scanSbom(codeRepo, codeRepoBranch, workDirPath, "");
            } finally {
                repoLocks.remove(codeRepo.getId());
            }
        });
    }

    /**
     * Scans the dependencies from an SBOM built and uploaded by the repository's own pipeline, then
     * reports the verdict for the commit: Bitbucket build status, merge request comment.
     *
     * <p>Unlike a manual upload this is not throttled - it is the other half of a scan the pipeline has
     * just requested - and waits its turn behind that scan instead.</p>
     *
     * @param workDir  directory containing {@code sbom.json}; deleted after the scan attempt
     * @param commitId the commit the SBOM was built from; when missing, the commit of the scan waiting
     *                 for this SBOM is used
     * @param iid      merge request to comment on; when missing, the one of the scan waiting for this SBOM
     * @return completes once the SBOM has been scanned and reported, exceptionally when the scan failed
     */
    public CompletableFuture<Void> scanRepositoryFromPipelineSbom(CodeRepo codeRepo, CodeRepoBranch codeRepoBranch,
                                                                  Path workDir, String commitId, Long iid) {
        String workDirPath = workDir.toAbsolutePath().toString();
        CompletableFuture<Void> done = new CompletableFuture<>();
        Long repoId = codeRepo.getId();
        pipelineSbomScans.merge(repoId, 1, Integer::sum);

        repoScanQueue.submit(codeRepo.getId(), executorService, () -> {
            Exception failure;
            try {
                // Read only now: the scan this SBOM belongs to has finished by the time it is our turn.
                AwaitedSbom awaited = awaitedSboms.asMap().remove(codeRepoBranch.getId());
                String commit = commitId != null && !commitId.isBlank() ? commitId.trim()
                        : awaited != null && awaited.commit() != null ? awaited.commit() : "";
                Long pullRequestId = iid != null ? iid : awaited != null ? awaited.pullRequestId() : null;

                failure = scanSbom(codeRepo, codeRepoBranch, workDirPath, commit);
                reportPipelineSbomScan(codeRepo, codeRepoBranch, commit, pullRequestId, failure == null);
            } catch (RuntimeException e) {
                // Logged here: a pipeline that does not wait for the result never reads the future.
                log.error("[ScanManagerService] Pipeline SBOM scan for repo {} / {} failed unexpectedly",
                        codeRepo.getName(), codeRepoBranch.getName(), e);
                failure = e;
            } finally {
                // Before the future completes: whoever waits on it must not find the scan still pending.
                pipelineSbomScans.computeIfPresent(repoId, (id, count) -> count > 1 ? count - 1 : null);
            }
            if (failure == null) {
                done.complete(null);
            } else {
                done.completeExceptionally(failure);
            }
        });
        return done;
    }

    /**
     * Scans {@code sbom.json} in {@code workDirPath}, records the result for the commit and removes the
     * directory.
     *
     * @return what made the scan fail, or null when the SBOM was scanned
     */
    private Exception scanSbom(CodeRepo codeRepo, CodeRepoBranch codeRepoBranch, String workDirPath, String commit) {
        Exception failure = null;
        try {
            updateCodeRepoService.setScaScanRunning(codeRepo);
            validateInputs(codeRepo, codeRepoBranch);
            sCAGrypeService.runGrype(workDirPath, codeRepo, codeRepoBranch);
        } catch (Exception e) {
            failure = e;
            if (Thread.currentThread().isInterrupted() || e instanceof InterruptedException) {
                log.warn("[ScanManagerService] Uploaded SBOM SCA scan interrupted for {}.", codeRepo.getRepourl());
                Thread.currentThread().interrupt();
            } else {
                log.error("[ScanManagerService] Uploaded SBOM SCA scan failed for {}: {}",
                        codeRepo.getRepourl(), e.getMessage(), e);
            }
        } finally {
            try {
                updateCodeRepoService.updateCodeRepoStatus(codeRepo, codeRepoBranch, commit);
            } catch (Exception updateEx) {
                log.error("[ScanManagerService] Failed to update CodeRepo status after SBOM upload for {}: {}",
                        codeRepo.getName(), updateEx.getMessage(), updateEx);
            }
            try {
                cleanUp(workDirPath);
            } catch (IOException cleanupEx) {
                log.error("[ScanManagerService] Failed to clean up SBOM work directory {}: {}",
                        workDirPath, cleanupEx.getMessage());
            }
        }
        return failure;
    }

    private void reportPipelineSbomScan(CodeRepo codeRepo, CodeRepoBranch codeRepoBranch, String commit,
                                        Long pullRequestId, boolean scanned) {
        try {
            if (CodeRepo.RepoType.BITBUCKET.equals(codeRepo.getType())) {
                if (!scanned) {
                    bitbucketScanReportService.publishSbomScanFailed(codeRepo, codeRepoBranch, commit);
                } else if (commit.isBlank()) {
                    // The pipeline did not say which commit: report on the one last scanned on the branch.
                    bitbucketScanReportService.refreshBuildStatus(codeRepo.getId(), codeRepoBranch.getId());
                } else {
                    bitbucketScanReportService.publishAfterScan(codeRepo, codeRepoBranch, commit, pullRequestId);
                }
            } else if (scanned && pullRequestId != null && pullRequestId > 0) {
                gitCommentService.processMergeComment(codeRepo, codeRepoBranch, pullRequestId);
            }
        } catch (Exception e) {
            log.error("[ScanManagerService] Failed to report the pipeline SBOM scan of {}: {}",
                    codeRepo.getName(), e.getMessage(), e);
        }
    }

    private Future<Void> runZAPScan(String repoDir, CodeRepo codeRepo, CodeRepoBranch codeRepoBranch) {
        Callable<Void> task = () -> {
            int currentZapScans = zapScansRunning.incrementAndGet();
            log.info("[ScanManagerService] Starting new ZAP scan, parallel ZAP scans running {}", currentZapScans);

            try {
                log.info("[ScanManagerService] Starting ZAP scan... [for: {}]", repoDir);
                // ZAPService.runZapScan returns a CompletableFuture for the background scan.
                // We must wait for this future to complete before proceeding.
                CompletableFuture<ZAPService.ScanResult> zapScanFuture = zapService.runZapScan(repoDir, codeRepo, codeRepoBranch);

                // Block and wait for the entire ZAP scan to finish.
                // This call will throw an exception if the future completes exceptionally.
                zapScanFuture.get();
            } catch (Exception e) {
                if (Thread.currentThread().isInterrupted()) {
                    log.warn("[ScanManagerService] ZAP scan interrupted for {}.", codeRepo.getRepourl());
                    Thread.currentThread().interrupt();
                } else {
                    log.error("[ScanManagerService] An error occurred during ZAP scan for {}.", codeRepo.getRepourl(), e);
                }
            } finally {
                int remainingZapScans = zapScansRunning.decrementAndGet();
                log.debug("[ScanManagerService] ZAP scan completed, parallel ZAP scans running {}", remainingZapScans);
            }
            return null;
        };
        return scanExecutorService.submit(task);
    }
    @PreDestroy
    public void shutdownExecutors() {
        try {
            log.info("[ScanManagerService] Shutting down executor services...");
        } catch (Exception ignored) {}
        try { scheduler.shutdownNow(); } catch (Exception ignored) {}
        try { executorService.shutdown(); } catch (Exception ignored) {}
        try { scanExecutorService.shutdown(); } catch (Exception ignored) {}
        try { sastLlmExecutor.shutdown(); } catch (Exception ignored) {}
        try { secretsLlmExecutor.shutdown(); } catch (Exception ignored) {}
    }
}