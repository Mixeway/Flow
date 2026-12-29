package io.mixeway.mixewayflowapi.integrations.repo.apiclient;

import com.sun.net.httpserver.HttpServer;
import io.mixeway.mixewayflowapi.integrations.repo.dto.ImportCodeRepoResponseDto;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.reactive.function.client.WebClient;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A project is asked for by its path where its id is not known yet, against a local stand-in for GitLab. */
class GitLabApiClientServiceProjectByPathTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final String TOKEN = "test-token";

    private HttpServer server;
    private final List<String> requestedPaths = new CopyOnWriteArrayList<>();
    private final List<String> sentTokens = new CopyOnWriteArrayList<>();
    private volatile int status = 200;
    private volatile String body = "{}";

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requestedPaths.add(exchange.getRequestURI().getRawPath());
            sentTokens.add(String.valueOf(exchange.getRequestHeaders().getFirst("PRIVATE-TOKEN")));
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    void asksForTheProjectWithTheSlashesOfItsPathEncoded() {
        body = """
                {"id": 4207, "description": null, "path_with_namespace": "group/sub/app", "visibility": "public",
                 "web_url": "https://gitlab.example.com/group/sub/app", "default_branch": "main", "archived": true}
                """;

        ImportCodeRepoResponseDto project = client().getProjectInfoByPath("group/sub/app", instanceUrl() + "/", TOKEN).block(TIMEOUT);

        assertEquals(List.of("/api/v4/projects/group%2Fsub%2Fapp"), requestedPaths);
        assertEquals(List.of(TOKEN), sentTokens);
        assertEquals(4207, project.getId());
        assertEquals("group/sub/app", project.getPathWithNamespace());
        assertEquals("https://gitlab.example.com/group/sub/app", project.getWebUrl());
        assertEquals("main", project.getDefaultBranch());
        assertTrue(project.isArchived());
    }

    @Test
    void aProjectTheTokenCannotReadIsAnErrorThatNamesTheStatusAndNotTheToken() {
        status = 404;
        body = "{\"message\":\"404 Project Not Found\"}";

        RuntimeException refused = assertThrows(RuntimeException.class,
                () -> client().getProjectInfoByPath("group/secret", instanceUrl(), TOKEN).block(TIMEOUT));

        assertTrue(refused.getMessage().contains("HTTP 404"), refused.getMessage());
        assertFalse(refused.getMessage().contains(TOKEN), refused.getMessage());
    }

    private GitLabApiClientService client() {
        return new GitLabApiClientService(WebClient.create());
    }

    private String instanceUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }
}
