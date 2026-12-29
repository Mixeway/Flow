package io.mixeway.mixewayflowapi.integrations.llm.service;

import com.sun.net.httpserver.HttpServer;
import io.mixeway.mixewayflowapi.db.entity.Finding;
import io.mixeway.mixewayflowapi.db.entity.Settings;
import io.mixeway.mixewayflowapi.domain.settings.FindSettingsService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.reactive.function.client.WebClient;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** A cancelled caller must not keep retrying: its interrupt flag makes every attempt fail at once. */
class LlmApiClientInterruptTest {

    private static final Duration LIMIT = Duration.ofSeconds(5);

    private HttpServer server;
    private final AtomicInteger requests = new AtomicInteger();
    private final CountDownLatch received = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);

    /** The server takes a request and does not answer it. */
    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            received.countDown();
            try {
                release.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        release.countDown();
        server.stop(0);
    }

    @Test
    void callOnAnInterruptedThreadEndsAtOnce() {
        LlmApiClient client = client();

        assertTimeoutPreemptively(LIMIT, () -> {
            Thread.currentThread().interrupt();

            LlmApiClient.LlmResponse response = client.chatCompletion(userMessage(), true);

            assertTrue(Thread.currentThread().isInterrupted());
            assertEquals(LlmApiClient.LlmResponse.empty(), response);
        });
        assertTrue(requests.get() <= 1);
    }

    @Test
    void interruptWhileWaitingForTheAnswerEndsTheCall() {
        LlmApiClient client = client();

        assertTimeoutPreemptively(LIMIT, () -> {
            Thread caller = Thread.currentThread();
            Thread canceller = new Thread(() -> {
                try {
                    received.await();
                    caller.interrupt();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            canceller.setDaemon(true);
            canceller.start();

            LlmApiClient.LlmResponse response = client.chatCompletion(userMessage(), true);

            assertTrue(Thread.currentThread().isInterrupted());
            assertEquals(LlmApiClient.LlmResponse.empty(), response);
        });
        assertEquals(1, requests.get());
    }

    private LlmApiClient client() {
        Settings settings = mock(Settings.class);
        when(settings.isSourceLlmConfigured(Finding.Source.SAST)).thenReturn(true);
        when(settings.sourceLlmApiUrl(Finding.Source.SAST))
                .thenReturn("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/chat/completions");
        when(settings.sourceLlmApiKey(Finding.Source.SAST)).thenReturn("key");
        when(settings.sourceLlmModel(Finding.Source.SAST)).thenReturn("model");
        when(settings.sourceLlmContextWindow(Finding.Source.SAST)).thenReturn(16000);
        FindSettingsService findSettingsService = mock(FindSettingsService.class);
        when(findSettingsService.get()).thenReturn(settings);
        return new LlmApiClient(findSettingsService, WebClient.create());
    }

    private static List<Map<String, Object>> userMessage() {
        return List.of(Map.of("role", "user", "content", "Return the final JSON."));
    }
}
