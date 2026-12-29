package io.mixeway.mixewayflowapi.integrations.scanner.secrets.service;

import io.mixeway.mixewayflowapi.integrations.scanner.secrets.service.SecretTriagePolicy.Citation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class SecretCitationsTest {

    private static final String FILE = "src/test/java/AppTest.java";

    private static final List<String> ODD_NAMES = List.of(
            "{{cookiecutter.project_slug}}/tests/test_app.py", "[slug].test.ts", "(app)/page.test.tsx",
            "@acme/x.test.ts", "+page.test.ts", "$lib/a.test.ts", "-x/a.test.js", "#t/a.test.ts");

    @TempDir
    Path temp;

    private Path checkout;

    @BeforeEach
    void createCheckout() throws IOException {
        checkout = temp.resolve("checkout");
        write(checkout.resolve(FILE), 40);
        for (String name : ODD_NAMES) {
            write(checkout.resolve(name), 40);
        }
        write(temp.resolve("outside.txt"), 3);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "src/test/java/AppTest.java:12",
            "{checkout}/src/test/java/AppTest.java:12",
            "**src/test/java/AppTest.java:12**",
            "**src/test/java/AppTest.java**:12",
            "`src/test/java/AppTest.java:12`",
            "`src/test/java/AppTest.java`:12",
            "``src/test/java/AppTest.java:12``",
            "\"src/test/java/AppTest.java:12\"",
            "'src/test/java/AppTest.java:12'",
            "[src/test/java/AppTest.java:12]",
            "(src/test/java/AppTest.java:12)",
            "[`src/test/java/AppTest.java`]:12",
            "- src/test/java/AppTest.java:12",
            "././src/test/java/AppTest.java:12",
            ".//src/test/java/AppTest.java:12",
            "src/./test/java/AppTest.java:12",
            "src/test/../test/java/AppTest.java:12",
            "src\\test\\java\\AppTest.java:12",
            "\u200Bsrc/test/java/AppTest.java:12",
            "\u00A0src/test/java/AppTest.java:12",
            "src/test/java/AppTest.java\u200B:12",
            "see src/test/java/AppTest.java:12 — sets the key",
            "Note: at 10:45 src/test/java/AppTest.java:12",
            "src/test/java/AppTest.java: 12",
            "src/test/java/AppTest.java:L12",
            "src/test/java/AppTest.java:#L12"})
    void ownFileInAnySpellingResolvesToOnePath(String entry) {
        List<Citation> citations = resolve(entry.replace("{checkout}", checkout.toString()));

        assertEquals(1, citations.size(), () -> "citations: " + citations);
        Citation citation = citations.get(0);
        assertEquals(FILE, citation.file());
        assertTrue(citation.firstLine() <= 12 && citation.lastLine() >= 12, citation::toString);
    }

    @Test
    void aPathInAnotherCaseResolvesToTheNameOnDisk() {
        assumeTrue(Files.exists(checkout.resolve("SRC/test/java/apptest.java")), "case-sensitive file system");

        assertEquals(List.of(new Citation(FILE, 12, 12)), resolve("SRC/test/java/apptest.java:12"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{{cookiecutter.project_slug}}/tests/test_app.py", "[slug].test.ts", "(app)/page.test.tsx",
            "@acme/x.test.ts", "+page.test.ts", "$lib/a.test.ts", "-x/a.test.js", "#t/a.test.ts"})
    void fileNamesWithOddFirstCharactersResolveLiterally(String name) {
        for (String entry : List.of(name + ":12", "`" + name + ":12`", "see " + name + ":12")) {
            assertEquals(List.of(new Citation(name, 12, 12)), resolve(entry), entry);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "AppTest.java:12",
            "localhost:8080",
            "127.0.0.1:8080",
            "example.com:443",
            "10:45 build",
            "sha256:9f86d0",
            "password:123456",
            "../outside.txt:1",
            "{temp}/outside.txt:1",
            "src/test/java/AppTest.java:0",
            "src/test/java/AppTest.java:41",
            "src/test/java/AppTest.java:99999999999999999999",
            "src/test/java:3",
            "src/test/java/AppTest.java",
            "src/test/java/AppTest.java:first",
            "bad\u0000name:3",
            ":3",
            "   "})
    void whatIsNotAFileInTheCheckoutIsDropped(String entry) {
        assertEquals(List.of(), resolve(entry.replace("{temp}", temp.toString())));
    }

    @Test
    void symbolicLinksAreNotFollowed() throws IOException {
        try {
            Files.createSymbolicLink(checkout.resolve("link.java"), checkout.resolve(FILE));
            Files.createSymbolicLink(checkout.resolve("linked"), checkout.resolve("src"));
        } catch (IOException | UnsupportedOperationException e) {
            assumeTrue(false, "no symbolic links");
        }

        assertEquals(List.of(), SecretCitations.resolve(
                List.of("link.java:12", "linked/test/java/AppTest.java:12"), checkout.toString()));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            ":10-14            | 10 | 14",
            ":10–14            | 10 | 14",
            ":10 & 14          | 10 | 14",
            ":10/12            | 10 | 12",
            ":10 or 12         | 10 | 12",
            ":10…14            | 10 | 14",
            ":10 TO 14         | 10 | 14",
            ":10, 12           | 10 | 12",
            ":L10-L14          | 10 | 14",
            ":10:1-14:2        | 1  | 14",
            ":1２              | 12 | 12",
            ":30 — returns 200 | 30 | 200",
            ":12, not 0        | 12 | 12",
            ":12 id 12345678901 | 12 | 2147483647"})
    void everyNumberAfterThePathWidensTheRange(String location, int first, int last) {
        assertEquals(List.of(new Citation(FILE, first, last)), resolve(FILE + location));
    }

    @Test
    void theCitedLineIsCheckedOnlyInFilesOfAtMostOneMebibyte() throws IOException {
        Files.writeString(checkout.resolve("big.txt"), "x".repeat((1 << 20) + 1));
        Files.writeString(checkout.resolve("open.txt"), "one\ntwo");

        assertEquals(List.of(new Citation("big.txt", 500, 500)), resolve("big.txt:500"));
        assertEquals(List.of(new Citation("open.txt", 2, 2)), resolve("open.txt:2"));
        assertEquals(List.of(), resolve("open.txt:3"));
    }

    @Test
    void atMostTwentyEntriesAreRead() {
        List<String> entries = new ArrayList<>(Collections.nCopies(19, "nothing"));
        entries.add(FILE + ":1");
        entries.add(FILE + ":2");

        assertEquals(List.of(new Citation(FILE, 1, 1)),
                SecretCitations.resolve(entries, checkout.toString()));
    }

    @Test
    void longEntryDoesNotStallResolution() {
        String entry = "./".repeat(50_000) + "x:1";

        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> assertEquals(List.of(), resolve(entry)));
        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> SecretCitations.resolve(
                Collections.nCopies(20, "a:1 ".repeat(200)), checkout.toString()));
    }

    @Test
    void nothingToReadGivesNoCitations() {
        assertEquals(List.of(), SecretCitations.resolve(null, checkout.toString()));
        assertEquals(List.of(new Citation(FILE, 3, 3)),
                SecretCitations.resolve(Arrays.asList(null, "", FILE + ":3"), checkout.toString()));
        for (String repoDir : Arrays.asList(null, " ", temp.resolve("missing").toString())) {
            assertEquals(List.of(), SecretCitations.resolve(List.of(FILE + ":3"), repoDir));
        }
    }

    private List<Citation> resolve(String entry) {
        return SecretCitations.resolve(List.of(entry), checkout.toString());
    }

    private static void write(Path file, int lines) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, "line\n".repeat(lines));
    }
}
