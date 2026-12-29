package io.mixeway.mixewayflowapi.integrations.scanner;

import com.sun.net.httpserver.HttpServer;
import io.mixeway.mixewayflowapi.db.entity.CodeRepo;
import io.mixeway.mixewayflowapi.db.entity.CodeRepoBranch;
import io.mixeway.mixewayflowapi.db.entity.Settings;
import io.mixeway.mixewayflowapi.domain.finding.CreateFindingService;
import io.mixeway.mixewayflowapi.domain.settings.FindSettingsService;
import io.mixeway.mixewayflowapi.integrations.repo.apiclient.GitHubApiClientService;
import io.mixeway.mixewayflowapi.integrations.scanner.sast.service.CodeScanningAlertService;
import io.mixeway.mixewayflowapi.integrations.scanner.sca.service.DependabotAlertService;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.service.SecretScanningAlertService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.reactive.function.client.WebClient;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * A repository added with a token that reads it without administering it, such as a public repository of another
 * owner: GitHub refuses that token the Dependabot, code scanning and secret scanning alerts with 403 or 404. Each scan
 * then goes on with Flow's own findings. The alerts are asked of a local stand-in for GitHub that refuses them.
 */
class GitHubAlertsRefusedTest {

    private static final String ALERTS_OF_THE_REPOSITORY = "/api/v3/repos/OWASP/wrongsecrets/";

    private HttpServer server;
    private final List<String> requestedPaths = new CopyOnWriteArrayList<>();
    private volatile int refusal;

    private final FindSettingsService findSettingsService = mock(FindSettingsService.class);
    private final CreateFindingService createFindingService = mock(CreateFindingService.class);
    private final CodeRepo repo = mock(CodeRepo.class);
    private final CodeRepoBranch branch = mock(CodeRepoBranch.class);
    private GitHubApiClientService gitHub;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requestedPaths.add(exchange.getRequestURI().getRawPath());
            byte[] bytes = "{\"message\":\"Resource not accessible by personal access token\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(refusal, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();

        Settings settings = mock(Settings.class);
        when(settings.isEnableGithubAdvancedSecurity()).thenReturn(true);
        when(findSettingsService.get()).thenReturn(settings);
        when(branch.getId()).thenReturn(7L);
        when(branch.getName()).thenReturn("master");
        when(repo.getType()).thenReturn(CodeRepo.RepoType.GITHUB);
        when(repo.getName()).thenReturn("OWASP/wrongsecrets");
        when(repo.getRepourl()).thenReturn("http://127.0.0.1:" + server.getAddress().getPort() + "/OWASP/wrongsecrets");
        when(repo.getAccessToken()).thenReturn("test-token");
        when(repo.getDefaultBranch()).thenReturn(branch);
        gitHub = new GitHubApiClientService(WebClient.create());
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @ParameterizedTest
    @ValueSource(ints = {403, 404})
    void refusedDependabotAlertsLeaveTheDependencyScanWithFlowsFindings(int status) {
        refusal = status;

        assertEquals(List.of(), new DependabotAlertService(findSettingsService, gitHub, createFindingService)
                .findingsMissedByFlow(repo, branch, List.of()));

        assertEquals(List.of(ALERTS_OF_THE_REPOSITORY + "dependabot/alerts"), requestedPaths);
        verifyNoInteractions(createFindingService);
    }

    @ParameterizedTest
    @ValueSource(ints = {403, 404})
    void refusedCodeScanningAlertsLeaveTheCodeScanWithFlowsFindings(int status) {
        refusal = status;

        assertEquals(List.of(), new CodeScanningAlertService(findSettingsService, gitHub, createFindingService)
                .findingsMissedByFlow(repo, branch, List.of()));

        assertEquals(List.of(ALERTS_OF_THE_REPOSITORY + "code-scanning/alerts"), requestedPaths);
        verifyNoInteractions(createFindingService);
    }

    @ParameterizedTest
    @ValueSource(ints = {403, 404})
    void refusedSecretScanningAlertsLeaveTheSecretScanWithFlowsFindings(int status) {
        refusal = status;

        assertEquals(List.of(), new SecretScanningAlertService(findSettingsService, gitHub, createFindingService)
                .candidatesMissedByFlow(repo, branch, List.of()));

        assertTrue(requestedPaths.size() > 1, "the provider patterns and each generic secret type are asked for");
        assertEquals(List.of(ALERTS_OF_THE_REPOSITORY + "secret-scanning/alerts"), requestedPaths.stream().distinct().toList());
        verifyNoInteractions(createFindingService);
    }
}
