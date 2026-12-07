package io.mixeway.mixewayflowapi.integrations.scanner.sca.service;

import ch.qos.logback.core.spi.ScanException;
import io.mixeway.mixewayflowapi.db.entity.CodeRepo;
import io.mixeway.mixewayflowapi.db.entity.CodeRepoBranch;
import io.mixeway.mixewayflowapi.utils.ScannerProcesses;
import lombok.extern.log4j.Log4j2;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Service for generating Software Bill of Materials (SBOM) using the cdxgen tool.
 *
 * <p>This service provides methods to generate SBOM files for code repositories
 * by executing the cdxgen command-line tool. It handles process execution,
 * output redirection, timeout management, environment variable configuration,
 * and validation of the generated SBOM file.</p>
 */
@Service
@Log4j2
public class CdxGenService {

    /**
     * Prepended to {@code PATH} for cdxgen and related subprocesses so the same JVM
     * can resolve {@code mvn}, {@code npm}, {@code gradle}, etc. as in an interactive shell
     * (e.g. {@code /opt/tools/bin:/usr/local/bin} in Docker).
     */
    @Value("${scan.subprocess.path-extra:}")
    private String pathExtra;

    /**
     * If set, exported as {@code JAVA_HOME} for subprocesses when the environment
     * does not already define it. Otherwise {@code java.home} of the running JVM is used
     * when {@code JAVA_HOME} is missing (helps Maven/Gradle invoked by cdxgen).
     */
    @Value("${scan.subprocess.java-home:}")
    private String javaHomeOverride;

    /**
     * When true (default), runs {@code pipreqs .} before cdxgen if {@code pipreqs} is on {@code PATH}.
     * Set to false to match a manual {@code cdxgen} run and avoid overwriting {@code requirements.txt}.
     */
    @Value("${scan.cdxgen.run-pipreqs:true}")
    private boolean runPipreqs;

    /**
     * When true (default), installs the checkout's own parent/aggregator POMs into the local Maven
     * repository before cdxgen, so modules whose parent was never deployed can still be resolved.
     */
    @Value("${scan.cdxgen.install-local-parent-poms:true}")
    private boolean installLocalParentPoms;

    @Value("${proxy.host:#{null}}")
    private String proxyHost;

    @Value("${proxy.port:#{null}}")
    private Integer proxyPort;

    /** Hard timeout (minutes) for the cdxgen SBOM generation; overridable via SCAN_TIMEOUT_MINUTES. */
    @Value("${scan.timeout-minutes:30}")
    private int scanTimeoutMinutes;

    /** Timeout (minutes) for installing local parent POMs via mvn. */
    @Value("${scan.cdxgen.mvn-timeout-minutes:5}")
    private int mvnTimeoutMinutes;

    /** Timeout (minutes) for the pipreqs run. */
    @Value("${scan.cdxgen.pipreqs-timeout-minutes:10}")
    private int pipreqsTimeoutMinutes;

    /**
     * Generates the SBOM (Software Bill of Materials) file using the cdxgen tool.
     *
     * <p>This method executes cdxgen in the specified repository directory with
     * {@link ProcessBuilder#environment()} configured for CDXGEN/CDX_* variables and optional proxy.
     * Optional {@code scan.subprocess.path-extra} widens {@code PATH} so language toolchains
     * match non-interactive vs login-shell setups.</p>
     *
     * @param repoDir        the directory of the repository where cdxgen will run
     * @param codeRepo       the code repository entity
     * @param codeRepoBranch the branch of the code repository
     * @throws IOException          if an I/O error occurs when starting or communicating with the process
     * @throws InterruptedException if the current thread is interrupted while waiting for the process to finish
     * @throws ScanException        if a scanning error occurs (note: not currently thrown in this method)
     */
    public void generateBom(String repoDir, CodeRepo codeRepo, CodeRepoBranch codeRepoBranch)
            throws IOException, InterruptedException {
        log.info("[CdxGen] Starting SBOM generation for: {} branch: {}", codeRepo.getName(), codeRepoBranch.getName());

        if (runPipreqs) {
            runPipreqsIfAvailable(repoDir);
        }

        removeEmptyPomFiles(repoDir);

        if (installLocalParentPoms) {
            installLocalParentPoms(repoDir);
        }

        ProcessBuilder pb = new ProcessBuilder(
                "cdxgen",
                "--spec-version",
                "1.5",
                "--recurse",
                "--required-only",
                "--output",
                "sbom.json",
                "."
        );
        pb.directory(new File(repoDir));
        pb.redirectOutput(ProcessBuilder.Redirect.PIPE);
        pb.redirectError(ProcessBuilder.Redirect.PIPE);

        applyScannerEnvironment(pb);

        Map<String, String> env = pb.environment();
        env.put("CDXGEN_DEBUG_MODE", "debug");
        env.put("CDX_MAVEN_INCLUDE_TEST_SCOPE", "false");
        // Recent cdxgen versions run a startup "secure mode" environment audit that flags
        // running as root (UID 0) as a HIGH finding and aborts (process.exit(1)), leaving an
        // empty/partial sbom.json. The app process runs as root inside the container, so we
        // declare the container context to suppress the root finding and avoid the abort.
        env.put("CDXGEN_IN_CONTAINER", "true");

        if (StringUtils.hasText(proxyHost) && proxyPort != null) {
            String proxyUrl = "http://" + proxyHost + ":" + proxyPort;
            env.put("HTTP_PROXY", proxyUrl);
            env.put("HTTPS_PROXY", proxyUrl);
            log.info("[CdxGen] Proxy settings applied: {}:{}", proxyHost, proxyPort);
        }

        Process process = ScannerProcesses.start(pb);

        ExecutorService executorService = Executors.newFixedThreadPool(2);

        try {
            executorService.submit(() -> {
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
                    String line;
                    while (!Thread.currentThread().isInterrupted() && (line = reader.readLine()) != null) {
                        log.debug("[CdxGen] stdout: {}", line);
                    }
                } catch (IOException e) {
                    log.error("[CdxGen] Error reading standard output stream", e);
                }
            });

            executorService.submit(() -> {
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getErrorStream()))) {
                    String line;
                    while (!Thread.currentThread().isInterrupted() && (line = reader.readLine()) != null) {
                        log.debug("[CdxGen] stderr: {}", line);
                    }
                } catch (IOException e) {
                    log.error("[CdxGen] Error reading error output stream", e);
                }
            });

            boolean finished = process.waitFor(scanTimeoutMinutes, TimeUnit.MINUTES);
            if (!finished) {
                log.warn("[CdxGen] SBOM generation did not finish within {} minutes. Terminating process.", scanTimeoutMinutes);
            } else {
                int exitCode = process.exitValue();
                if (exitCode != 0) {
                    log.warn("[CdxGen] SBOM generation process exited with non-zero exit code: {}", exitCode);
                }
            }

        } finally {
            ScannerProcesses.killTree(process);
            executorService.shutdownNow();
        }

        File bomFile = new File(repoDir, "sbom.json");
        if (bomFile.exists()) {
            if (bomFile.length() > 0) {
                log.info("[CdxGen] SBOM generated successfully: {}", bomFile.getAbsolutePath());
            } else {
                log.warn("[CdxGen] SBOM file is empty: {}", bomFile.getAbsolutePath());
            }
        } else {
            log.warn("[CdxGen] SBOM file not found: {}", bomFile.getAbsolutePath());
        }
    }

    /**
     * Deletes blank {@code pom.xml} files from the (temporary) checkout. Maven aborts the whole
     * reactor on a "Non-readable POM", and cdxgen's pom.xml fallback parser then crashes with
     * {@code TypeError: Cannot read properties of undefined (reading 'parent')}, so no SBOM is produced.
     */
    private void removeEmptyPomFiles(String repoDir) {
        List<Path> emptyPoms;
        try {
            emptyPoms = findPomFiles(repoDir).stream()
                    .filter(CdxGenService::isBlankFile)
                    .toList();
        } catch (IOException e) {
            log.warn("[CdxGen] Could not scan {} for empty pom.xml files: {}", repoDir, e.getMessage());
            return;
        }
        for (Path pom : emptyPoms) {
            try {
                Files.delete(pom);
                log.warn("[CdxGen] Removed empty pom.xml before SBOM generation: {}", pom);
            } catch (IOException e) {
                log.warn("[CdxGen] Could not remove empty pom.xml {}: {}", pom, e.getMessage());
            }
        }
    }

    /**
     * Installs every {@code <packaging>pom</packaging>} module of the checkout (non-recursively,
     * shallowest first) into the local Maven repository. Projects often deploy their modules as
     * SNAPSHOTs but not the root parent POM; cdxgen then runs Maven per module, the parent cannot be
     * resolved remotely, and cdxgen falls back to direct dependencies only.
     * Failures are logged and ignored - cdxgen still runs afterwards.
     */
    private void installLocalParentPoms(String repoDir) {
        List<Path> parentPoms;
        try {
            parentPoms = findPomFiles(repoDir).stream()
                    .filter(CdxGenService::isPomPackaging)
                    .sorted(Comparator.comparingInt(Path::getNameCount))
                    .toList();
        } catch (IOException e) {
            log.warn("[CdxGen] Could not scan {} for parent pom.xml files: {}", repoDir, e.getMessage());
            return;
        }

        for (Path pom : parentPoms) {
            ProcessBuilder pb = new ProcessBuilder(
                    "mvn", "-B", "-q", "-N", "install",
                    "-DskipTests", "-Dmaven.test.skip=true",
                    "-Denforcer.skip=true", "-Dgpg.skip=true", "-Dmaven.javadoc.skip=true",
                    "-Dcheckstyle.skip=true", "-Dspotbugs.skip=true", "-Djacoco.skip=true"
            );
            pb.directory(pom.getParent().toFile());
            pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);
            pb.redirectError(ProcessBuilder.Redirect.DISCARD);
            applyScannerEnvironment(pb);

            Process process = null;
            try {
                process = ScannerProcesses.start(pb);
                if (!process.waitFor(mvnTimeoutMinutes, TimeUnit.MINUTES)) {
                    log.warn("[CdxGen] Installing parent POM {} timed out", pom);
                } else if (process.exitValue() != 0) {
                    log.warn("[CdxGen] Installing parent POM {} failed with exit code {}", pom, process.exitValue());
                } else {
                    log.info("[CdxGen] Installed parent POM into local Maven repository: {}", pom);
                }
            } catch (IOException e) {
                log.warn("[CdxGen] Could not install parent POM {}: {}", pom, e.getMessage());
                return;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } finally {
                if (process != null) {
                    ScannerProcesses.killTree(process);
                }
            }
        }
    }

    private static List<Path> findPomFiles(String repoDir) throws IOException {
        Path root = Path.of(repoDir);
        Set<String> skippedDirs = Set.of(".git", "node_modules", "target");
        try (var paths = Files.walk(root)) {
            return paths
                    .filter(p -> "pom.xml".equals(String.valueOf(p.getFileName())))
                    .filter(p -> {
                        for (Path part : root.relativize(p)) {
                            if (skippedDirs.contains(part.toString())) {
                                return false;
                            }
                        }
                        return true;
                    })
                    .filter(Files::isRegularFile)
                    .toList();
        }
    }

    private static boolean isPomPackaging(Path pom) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setExpandEntityReferences(false);
            Element project = factory.newDocumentBuilder().parse(pom.toFile()).getDocumentElement();
            NodeList children = project.getChildNodes();
            for (int i = 0; i < children.getLength(); i++) {
                Node child = children.item(i);
                if (child.getNodeType() == Node.ELEMENT_NODE && "packaging".equals(child.getNodeName())) {
                    return "pom".equals(child.getTextContent().trim());
                }
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean isBlankFile(Path file) {
        try {
            return Files.size(file) == 0 || Files.readString(file).isBlank();
        } catch (IOException e) {
            return false;
        }
    }

    private void runPipreqsIfAvailable(String repoDir) throws IOException, InterruptedException {
        boolean isPipreqsAvailable = false;
        try {
            ProcessBuilder pbCheckPipreqs = new ProcessBuilder("sh", "-c", "command -v pipreqs");
            applyScannerEnvironment(pbCheckPipreqs);
            pbCheckPipreqs.redirectErrorStream(true);
            Process pCheckPipreqs = pbCheckPipreqs.start();
            int exitCode = pCheckPipreqs.waitFor();
            if (exitCode == 0) {
                isPipreqsAvailable = true;
                log.debug("[CdxGen] 'pipreqs' is available.");
            } else {
                log.debug("[CdxGen] 'pipreqs' is not available.");
            }
        } catch (IOException e) {
            log.debug("[CdxGen] Exception while checking for 'pipreqs': {}", e.getMessage());
        }

        if (!isPipreqsAvailable) {
            return;
        }

        log.debug("[CdxGen] Executing 'pipreqs .' in {}", repoDir);
        ProcessBuilder pbPipreqs = new ProcessBuilder("pipreqs", ".");
        pbPipreqs.directory(new File(repoDir));
        applyScannerEnvironment(pbPipreqs);
        pbPipreqs.redirectOutput(ProcessBuilder.Redirect.INHERIT);
        pbPipreqs.redirectError(ProcessBuilder.Redirect.INHERIT);
        Process pPipreqs = pbPipreqs.start();

        boolean finished = pPipreqs.waitFor(pipreqsTimeoutMinutes, TimeUnit.MINUTES);
        if (!finished) {
            log.debug("[CdxGen] 'pipreqs' did not finish within {} minutes. Terminating process.", pipreqsTimeoutMinutes);
            pPipreqs.destroyForcibly();
        } else {
            int exitCode = pPipreqs.exitValue();
            if (exitCode != 0) {
                log.debug("[CdxGen] 'pipreqs' exited with non-zero exit code: {}", exitCode);
            } else {
                log.debug("[CdxGen] 'pipreqs' executed successfully.");
            }
        }
    }

    /**
     * Ensures subprocesses see the same toolchains as typical CLI usage: optional {@code PATH}
     * prefix, {@code JAVA_HOME}, and a defined {@code HOME} when missing.
     */
    private void applyScannerEnvironment(ProcessBuilder pb) {
        Map<String, String> env = pb.environment();

        if (StringUtils.hasText(pathExtra)) {
            String path = env.getOrDefault("PATH", "");
            env.put("PATH", pathExtra + File.pathSeparator + path);
            log.debug("[CdxGen] PATH prefix applied (scan.subprocess.path-extra)");
        }

        if (!StringUtils.hasText(env.get("JAVA_HOME"))) {
            if (StringUtils.hasText(javaHomeOverride)) {
                env.put("JAVA_HOME", javaHomeOverride.trim());
            } else {
                String jvmHome = System.getProperty("java.home");
                if (StringUtils.hasText(jvmHome)) {
                    env.put("JAVA_HOME", jvmHome);
                }
            }
        }

        if (!StringUtils.hasText(env.get("HOME"))) {
            String userHome = System.getProperty("user.home");
            if (StringUtils.hasText(userHome)) {
                env.put("HOME", userHome);
            }
        }
    }
}
