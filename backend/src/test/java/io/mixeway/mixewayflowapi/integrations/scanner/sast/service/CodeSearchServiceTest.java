package io.mixeway.mixewayflowapi.integrations.scanner.sast.service;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CodeSearchServiceTest {

    private static final String REFUSED = "Access denied: path is outside the repository.";
    private static final String STOPPED = "Search stopped: the pattern took too long to match.";
    /** Backtracks for longer than anyone waits on a line of 43 letters a. */
    private static final String ENDLESS_PATTERN = "(.*a){12}b";

    @TempDir
    Path repo;

    private final CodeSearchService service = new CodeSearchService();

    @BeforeEach
    void setUp() throws IOException {
        write("src/main/java/app/Runner.java", "@Value(\"${script.path}\") String scriptPath;");
        write("src/main/resources/application.yml", "script:\n  path: /opt/app/run.sh\n");
        write("src/main/resources/application-prod.properties", "script.path=/opt/prod/run.sh\n");
        write("config/settings.py", "PRE_CONSUME_SCRIPT = os.getenv('PRE_CONSUME_SCRIPT')\n");
        write(".env", "PRE_CONSUME_SCRIPT=/usr/local/bin/consume.sh\n");
        write("web/appsettings.json", "{\"Script\": {\"Path\": \"/srv/run.sh\"}}\n");
        write("package-lock.json", "{\"script.path\": \"lockfile noise\"}\n");
        write("node_modules/lib/application.yml", "script:\n  path: vendored\n");
    }

    @Test
    void searchRepoReadsConfigFiles() {
        String yml = service.searchRepo(repo.toString(), "path: /opt/app", "");
        assertTrue(yml.contains("src/main/resources/application.yml:2"));

        String properties = service.searchRepo(repo.toString(), "script\\.path=", "");
        assertTrue(properties.contains("application-prod.properties:1"));

        String env = service.searchRepo(repo.toString(), "PRE_CONSUME_SCRIPT=", "");
        assertTrue(env.contains(".env:1"));

        String json = service.searchRepo(repo.toString(), "\"Path\"", "*.json");
        assertTrue(json.contains("web/appsettings.json:1"));
    }

    @Test
    void searchRepoSkipsLockfilesAndVendoredDirectories() {
        String result = service.searchRepo(repo.toString(), "script", "");
        assertFalse(result.contains("package-lock.json"));
        assertFalse(result.contains("node_modules"));
    }

    @Test
    void findFilesMatchesNamesAnywhereInTheTree() {
        String result = service.findFiles(repo.toString(), "application*");
        assertTrue(result.contains("src/main/resources/application.yml"));
        assertTrue(result.contains("src/main/resources/application-prod.properties"));
        assertFalse(result.contains("node_modules"));

        assertTrue(service.findFiles(repo.toString(), "settings*.py").contains("config/settings.py"));
        assertTrue(service.findFiles(repo.toString(), ".env*").contains(".env"));
        assertTrue(service.findFiles(repo.toString(), "web/*.json").contains("web/appsettings.json"));
    }

    @Test
    void findFilesReportsEmptyAndInvalidInput() {
        assertTrue(service.findFiles(repo.toString(), "*.gradle").startsWith("No matches found for glob"));
        assertTrue(service.findFiles(repo.toString(), "").startsWith("No results"));
        assertTrue(service.findFiles(repo.toString(), "[").startsWith("No results (invalid glob"));
    }

    @Test
    void gitMetadataIsNotRead() throws IOException {
        write(".git/config", "url = https://oauth2:clone-token@example.com/app.git\n");
        write("sub/.git/config", "url = https://oauth2:clone-token@example.com/sub.git\n");

        for (String path : List.of(".git/config", "src/../.git/config", "./.git/config", ".GIT/config", "sub/.git/config")) {
            assertEquals(REFUSED, service.readFile(repo.toString(), path, 1, 10), path);
        }
        assertTrue(service.readFile(repo.toString(), "config/settings.py", 1, 10).contains("PRE_CONSUME_SCRIPT"));
    }

    @Test
    void linkLeavingTheCheckoutIsNotRead(@TempDir Path outside) throws IOException {
        Files.writeString(outside.resolve("private.txt"), "outside content\n");
        write(".git/config", "url = https://oauth2:clone-token@example.com/app.git\n");
        link("leaving.txt", outside.resolve("private.txt"));
        link("leaving-dir", outside);
        link("metadata.txt", repo.resolve(".git/config"));
        link("settings-link.py", repo.resolve("config/settings.py"));

        assertEquals(REFUSED, service.readFile(repo.toString(), "leaving.txt", 1, 10));
        assertEquals(REFUSED, service.readFile(repo.toString(), "leaving-dir/private.txt", 1, 10));
        assertEquals(REFUSED, service.readFile(repo.toString(), "metadata.txt", 1, 10));
        assertTrue(service.readFile(repo.toString(), "settings-link.py", 1, 10).contains("PRE_CONSUME_SCRIPT"));
    }

    @Test
    void searchSkipsSymbolicLinks(@TempDir Path outside) throws IOException {
        Files.writeString(outside.resolve("private.py"), "OUTSIDE_MARKER = 1\n");
        write("inside.py", "OUTSIDE_MARKER = 2\n");
        link("leaving.py", outside.resolve("private.py"));

        String result = service.searchRepo(repo.toString(), "OUTSIDE_MARKER", "");

        assertTrue(result.contains("inside.py:1"));
        assertFalse(result.contains("leaving.py"));
    }

    @Test
    void interruptStopsASearchThatDoesNotEnd() throws IOException {
        write("long.py", "a".repeat(43) + "\n");

        assertTimeoutPreemptively(Duration.ofSeconds(20), () -> {
            Thread searching = Thread.currentThread();
            CompletableFuture.runAsync(searching::interrupt, CompletableFuture.delayedExecutor(300, TimeUnit.MILLISECONDS));

            String result = service.searchRepo(repo.toString(), ENDLESS_PATTERN, "");

            assertEquals(STOPPED, result);
            assertTrue(Thread.interrupted(), "the interrupt flag stays set");
        });
    }

    @Test
    void searchEndsAtItsTimeLimit() throws IOException {
        write("long.py", "a".repeat(43) + "\n");
        service.searchTimeLimit = Duration.ofMillis(200);

        String result = assertTimeoutPreemptively(Duration.ofSeconds(20),
                () -> service.searchRepo(repo.toString(), ENDLESS_PATTERN, ""));

        assertEquals(STOPPED, result);
    }

    private void link(String relative, Path target) {
        try {
            Files.createSymbolicLink(repo.resolve(relative), target);
        } catch (IOException | UnsupportedOperationException e) {
            Assumptions.assumeTrue(false, "symbolic links cannot be created here");
        }
    }

    private void write(String relative, String content) throws IOException {
        Path file = repo.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
