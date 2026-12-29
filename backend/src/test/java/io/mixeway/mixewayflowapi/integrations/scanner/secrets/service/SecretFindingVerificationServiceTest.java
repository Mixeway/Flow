package io.mixeway.mixewayflowapi.integrations.scanner.secrets.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.mixeway.mixewayflowapi.db.entity.CodeRepo;
import io.mixeway.mixewayflowapi.db.entity.CodeRepoBranch;
import io.mixeway.mixewayflowapi.db.entity.Finding;
import io.mixeway.mixewayflowapi.db.entity.Vulnerability;
import io.mixeway.mixewayflowapi.domain.finding.CreateFindingService;
import io.mixeway.mixewayflowapi.domain.finding.SecretAssessment;
import io.mixeway.mixewayflowapi.domain.finding.SecretClassification;
import io.mixeway.mixewayflowapi.integrations.llm.service.LlmApiClient;
import io.mixeway.mixewayflowapi.integrations.llm.service.LlmApiClient.LlmResponse;
import io.mixeway.mixewayflowapi.integrations.llm.service.LlmConversationRecorder;
import io.mixeway.mixewayflowapi.integrations.scanner.sast.service.CodeSearchService;
import io.mixeway.mixewayflowapi.integrations.scanner.sast.service.SastLlmProgress;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.dto.SecretCandidate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.stubbing.OngoingStubbing;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class SecretFindingVerificationServiceTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String APP_LOGGER = "io.mixeway.mixewayflowapi";

    /** Two values no rule takes for a placeholder or for a provider's format. */
    private static final String VALUE = "q9Zt7" + "LmX2vB8" + "nR4kW";
    private static final String OTHER_VALUE = "Hc3Yw" + "P6sJd1" + "GfT5uE0";

    @TempDir
    Path repo;
    @TempDir
    Path recordings;

    private final LlmApiClient llm = mock(LlmApiClient.class);
    private final CreateFindingService createFindingService = mock(CreateFindingService.class);
    private final SastLlmProgress progress = mock(SastLlmProgress.class);
    private final CodeSearchService codeSearch = spy(new CodeSearchService());
    private final SecretContextReader contextReader = new SecretContextReader();
    private final CodeRepo codeRepo = new CodeRepo("group/app", "https://example.com/group/app", "token", null, 1,
            CodeRepo.RepoType.GITHUB);
    private final CodeRepoBranch branch = new CodeRepoBranch("main", codeRepo);

    private final SecretFindingVerificationService service = new SecretFindingVerificationService(llm,
            createFindingService, progress, codeSearch, new SecretEvidenceBuilder(new SecretTokenFormats()), contextReader);

    private final Logger appLogger = (Logger) LoggerFactory.getLogger(APP_LOGGER);
    private final ListAppender<ILoggingEvent> logged = new ListAppender<>();
    private final Path recorderDirectory = LlmConversationRecorder.directory();

    @BeforeEach
    void setUp() {
        when(llm.analysisSeverities(Finding.Source.SECRETS))
                .thenReturn(Set.of(Finding.Severity.CRITICAL, Finding.Severity.HIGH));
        when(llm.scanConcurrency(Finding.Source.SECRETS)).thenReturn(1);
        when(llm.batchTimeoutMinutes(Finding.Source.SECRETS)).thenReturn(1);
        appLogger.setLevel(Level.DEBUG);
        LlmConversationRecorder.configure(recordings);
        logged.start();
        appLogger.addAppender(logged);
    }

    @AfterEach
    void nothingConfidentialWasLogged() {
        appLogger.detachAppender(logged);
        appLogger.setLevel(null);
        LlmConversationRecorder.configure(recorderDirectory);
        for (ILoggingEvent event : logged.list) {
            assertFalse(event.getFormattedMessage().contains(VALUE), "a value was logged");
            assertFalse(event.getFormattedMessage().contains(OTHER_VALUE), "a value was logged");
        }
    }

    // The verdict and what is saved

    @Test
    void testCredentialIsSavedOnEveryRowOfTheValue() throws IOException {
        write("src/test/a.env", "PASSWORD=" + VALUE + "\n");
        write("src/test/b.env", "PASSWORD=" + VALUE + "\n");
        script(verdict("TEST_CREDENTIAL", 0.85), agree(true));

        assess(candidate(VALUE, "src/test/a.env", 1), candidate(VALUE, "src/test/b.env", 1));

        ArgumentCaptor<List<CreateFindingService.SecretRow>> rows = ArgumentCaptor.captor();
        ArgumentCaptor<SecretAssessment> assessment = ArgumentCaptor.captor();
        verify(createFindingService, times(1)).saveSecretAssessment(eq(branch), rows.capture(), assessment.capture());
        assertEquals(List.of("src/test/a.env:1", "src/test/b.env:1"),
                rows.getValue().stream().map(CreateFindingService.SecretRow::location).toList());
        assertEquals(SecretClassification.TEST_CREDENTIAL, assessment.getValue().classification());
        assertEquals("Because.", assessment.getValue().reasoning());
        assertEquals("Do it.", assessment.getValue().recommendation());
    }

    @Test
    void peerDisagreementMakesItUncertain() throws IOException {
        write("app.env", "ID=" + VALUE + "\n");
        script(verdict("NOT_A_SECRET", 0.9), agree(false));

        assess(candidate(VALUE, "app.env", 1));

        assertEquals(SecretClassification.UNCERTAIN, saved().classification());
    }

    @Test
    void silentPeerDoesNotConfirm() throws IOException {
        write("app.env", "ID=" + VALUE + "\n");
        for (String answer : List.of("", "I agree", "{\"reason\":\"fine\"}")) {
            clearInvocations(createFindingService);
            script(verdict("NOT_A_SECRET", 0.9), answer);

            assess(candidate(VALUE, "app.env", 1));

            assertEquals(SecretClassification.UNCERTAIN, saved().classification(), answer);
        }
    }

    @Test
    void peerSeesTheEvidenceTheConversationAndTheProposedVerdict() throws IOException {
        write("app.env", "ID=" + VALUE + "\nNEIGHBOUR=1\n");
        script(readFile("app.env", 1, 10), verdict("NOT_A_SECRET", 0.9), agree(true));

        assess(candidate(VALUE, "app.env", 1));

        List<Map<String, Object>> review = conversations().get(2);
        assertEquals(List.of("system", "user"), review.stream().map(message -> message.get("role")).toList());
        assertNotEquals(conversations().get(0).get(0).get("content"), review.get(0).get("content"));
        String text = content(review.get(1));
        assertTrue(text.contains("generic-api-key"));
        assertTrue(text.contains("read_file"));
        assertTrue(text.contains("2| NEIGHBOUR=1"));
        assertTrue(text.contains("NOT_A_SECRET"));
        assertFalse(text.contains(VALUE));
        assertEquals(SecretClassification.NOT_A_SECRET, saved().classification());
    }

    @Test
    void realSecretIsNotPeerReviewed() throws IOException {
        write("app.env", "PASSWORD=" + VALUE + "\n");
        script(verdict("REAL_SECRET", 0.9));

        assess(candidate(VALUE, "app.env", 1));

        verifyChatCalls(1);
        assertEquals(SecretClassification.REAL_SECRET, saved().classification());
    }

    @Test
    void unknownClassIsUncertainWithoutARepair() throws IOException {
        write("app.env", "PASSWORD=" + VALUE + "\n");
        script(verdict("HARMLESS", 0.9), agree(true));

        assess(candidate(VALUE, "app.env", 1));

        assertEquals(SecretClassification.UNCERTAIN, saved().classification());
    }

    @Test
    void knownExampleIsDecidedWithoutCallingTheLlm() throws IOException {
        String example = "AKIA" + "IOSFODNN7EXAMPLE";
        write("app.env", "KEY=" + example + "\n");

        assess(candidate(example, "app.env", 1));

        verifyChatCalls(0);
        assertEquals(SecretClassification.MOCK_OR_PLACEHOLDER, saved().classification());
    }

    @Test
    void confidenceGivenAsPercentOrTextIsRead() throws IOException {
        write("src/test/app.env", "PASSWORD=" + VALUE + "\n");
        for (Object confidence : List.of(85, "0.85", "85%", "0,85")) {
            clearInvocations(createFindingService);
            script(verdict("TEST_CREDENTIAL", confidence), agree(true));

            assess(candidate(VALUE, "src/test/app.env", 1));

            assertEquals(0.85, saved().confidence(), 1e-9, String.valueOf(confidence));
            assertEquals(SecretClassification.TEST_CREDENTIAL, saved().classification());
        }
        for (Map.Entry<String, Double> confidence : Map.of("85%", 0.85, "1%", 0.01, "0.9%", 0.009, "100%", 1.0).entrySet()) {
            assertEquals(confidence.getValue(), SecretTriageAnswer.of(verdict("TEST_CREDENTIAL", confidence.getKey()))
                    .verdict().confidence(), 1e-9, confidence.getKey());
        }
    }

    @Test
    void liveKeyWithAPlaceholderWordInsideStaysARealSecret() throws IOException {
        String key = "sk_live_" + "q9Zt7" + "xXx" + "LmX2vB8nR4kWc3Hd";
        write("app.env", "KEY=" + key + "\n");
        script(verdict("NOT_A_SECRET", 0.95), agree(true));

        assess(candidate(key, "app.env", 1));

        assertEquals(SecretClassification.REAL_SECRET, saved().classification());
    }

    @Test
    void evidenceThatOnlyCitesTheSecretsOwnLineDoesNotKeepAMock() throws IOException {
        write("src/test/resources/app.env", "# local\nPASSWORD=" + VALUE + "\n");
        script(verdict("MOCK_OR_PLACEHOLDER", 0.9, "src/test/resources/app.env:2 — the value is assigned"), agree(true));

        assess(candidate(VALUE, "src/test/resources/app.env", 2));

        assertEquals(SecretClassification.TEST_CREDENTIAL, saved().classification());
    }

    @Test
    void aCitedOtherPlaceKeepsAMock() throws IOException {
        write("src/test/resources/app.env", "# local\nPASSWORD=" + VALUE + "\n");
        write("src/test/java/AppTest.java", "class AppTest {\n    // the server is a stub\n}\n");
        script(verdict("MOCK_OR_PLACEHOLDER", 0.9, "src/test/java/AppTest.java:2 — the server is a stub"), agree(true));

        assess(candidate(VALUE, "src/test/resources/app.env", 2));

        assertEquals(SecretClassification.MOCK_OR_PLACEHOLDER, saved().classification());
    }

    // The conversation

    @Test
    void emptyAnswerSavesNothing() throws IOException {
        write("app.env", "PASSWORD=" + VALUE + "\n");
        script("");

        assess(candidate(VALUE, "app.env", 1));

        verifyChatCalls(1);
        verifyNothingSaved();
    }

    @Test
    void brokenJsonGetsOneRepairThenNothing() throws IOException {
        write("app.env", "PASSWORD=" + VALUE + "\n");
        script("not json", "still not json");

        assess(candidate(VALUE, "app.env", 1));

        verifyChatCalls(2);
        verifyNothingSaved();
    }

    @Test
    void repairedAnswerIsUsed() throws IOException {
        write("app.env", "PASSWORD=" + VALUE + "\n");
        script("not json", verdict("REAL_SECRET", 0.9));

        assess(candidate(VALUE, "app.env", 1));

        assertEquals(SecretClassification.REAL_SECRET, saved().classification());
    }

    @Test
    void toolBudgetIsThreeThenAVerdictIsRequired() throws IOException {
        write("app.env", "PASSWORD=" + VALUE + "\n");
        script(readFile("app.env", 1, 10), readFile("app.env", 1, 11), readFile("app.env", 1, 12), readFile("app.env", 1, 13));

        assess(candidate(VALUE, "app.env", 1));

        verify(codeSearch, times(3)).readFile(any(), any(), anyInt(), anyInt());
        verifyNothingSaved();
        List<Map<String, Object>> afterTheBudget = conversations().get(3);
        assertTrue(lastContent(afterTheBudget).contains(SecretTriagePrompts.VERDICT_REQUIRED));
        assertFalse(lastContent(conversations().get(2)).contains(SecretTriagePrompts.VERDICT_REQUIRED));
    }

    @Test
    void valueGoneFromHeadIsStillAssessed() {
        script(verdict("UNCERTAIN", 0.5));

        assess(candidate(VALUE, "gone.env", 3));

        verifyChatCalls(1);
        assertTrue(firstUserMessage().contains("context unavailable"));
        assertEquals(SecretClassification.UNCERTAIN, saved().classification());
    }

    @Test
    void contextStartsWithProductionPlacesAndIsLimited() throws IOException {
        List<SecretCandidate> candidates = new ArrayList<>();
        for (int i = 1; i <= 6; i++) {
            write("src/test/t" + i + ".env", "TEST_MARK_" + i + "=" + VALUE + "\n");
            candidates.add(candidate(VALUE, "src/test/t" + i + ".env", 1));
        }
        write("deploy/prod.yml", "PROD_MARK: " + VALUE + "\n");
        candidates.add(candidate(VALUE, "deploy/prod.yml", 1));
        script(verdict("REAL_SECRET", 0.9));

        assess(candidates.toArray(SecretCandidate[]::new));

        String message = firstUserMessage();
        assertTrue(message.contains("1| PROD_MARK"));
        assertTrue(message.indexOf("1| PROD_MARK") < message.indexOf("1| TEST_MARK_1"));
        assertTrue(message.contains("1| TEST_MARK_4"));
        assertFalse(message.contains("1| TEST_MARK_5"));
    }

    @Test
    void contextComesFromTheCommitWhenTheValueLeftHead() throws Exception {
        git("init", "-q");
        write("config/app.env", "# mail relay\nPASSWORD=" + VALUE + "\nRELAY_PORT=25\n");
        git("add", "config/app.env");
        git("commit", "-q", "-m", "add");
        String commit = git("rev-parse", "HEAD").strip();
        git("rm", "-q", "config/app.env");
        git("commit", "-q", "-m", "remove");
        script(verdict("UNCERTAIN", 0.5));

        assess(candidate(VALUE, "PASSWORD=" + VALUE, "config/app.env", 2, commit));

        String message = firstUserMessage();
        assertTrue(message.contains("1| # mail relay\n2| PASSWORD=" + SecretRedactor.SECRET + "\n3| RELAY_PORT=25"));
        assertTrue(message.contains("as of commit " + commit));
        assertFalse(message.contains(VALUE));
    }

    // Masking

    @Test
    void messagesNeverContainSecretValues() throws IOException {
        write(".env", "DB_PASSWORD=" + VALUE + "\nAPI_KEY=" + OTHER_VALUE + "\n");
        script(readFile(".env", 1, 10), verdict("REAL_SECRET", 0.9), verdict("REAL_SECRET", 0.9));

        assess(candidate(VALUE, ".env", 1), candidate(OTHER_VALUE, ".env", 2));

        assertNoMessageContains(VALUE);
        assertNoMessageContains(OTHER_VALUE);
        String toolResult = lastContent(conversations().get(1));
        assertTrue(toolResult.contains("1| DB_PASSWORD=" + SecretRedactor.SECRET));
        assertTrue(toolResult.contains("2| API_KEY=" + SecretRedactor.OTHER_SECRET));
    }

    @Test
    void everyOtherValueOfTheScanIsMasked() throws IOException {
        write("first.env", "A=" + VALUE + "\n");
        write("second.env", "B=" + OTHER_VALUE + "\n");
        script(readFile("second.env", 1, 10), verdict("REAL_SECRET", 0.9), verdict("REAL_SECRET", 0.9));

        assess(candidate(VALUE, "first.env", 1), candidate(OTHER_VALUE, "second.env", 1));

        assertTrue(lastContent(conversations().get(1)).contains("1| B=" + SecretRedactor.OTHER_SECRET));
        assertNoMessageContains(OTHER_VALUE);
    }

    @Test
    void anotherValueInAHostIsNotSentInAnyLetterCase() throws IOException {
        write("app.env", "A=" + VALUE + "\nURL=https://" + OTHER_VALUE + ".example.com\nB=" + OTHER_VALUE
                + "\nLOWER=https://" + OTHER_VALUE.toLowerCase(Locale.ROOT) + ".example.org\nDB=https://db.example.net\n");
        script(verdict("REAL_SECRET", 0.9));

        assess(candidate(VALUE, "app.env", 1), candidate(OTHER_VALUE, "app.env", 3));

        String evidence = firstUserMessage().substring(0, firstUserMessage().indexOf("CONTEXT"));
        assertTrue(evidence.contains("hosts written near it: db.example.net\n"), evidence);
        assertFalse(evidence.toLowerCase(Locale.ROOT).contains(OTHER_VALUE.toLowerCase(Locale.ROOT)), evidence);
    }

    @Test
    void noMessageHoldsAnotherValueTakenForAHost() throws IOException {
        write("app.env", "A=" + VALUE + "\nURL=https://" + OTHER_VALUE + ".example.com\nB=" + OTHER_VALUE + "\n");
        script(verdict("REAL_SECRET", 0.9));

        assess(candidate(VALUE, "app.env", 1), candidate(OTHER_VALUE, "app.env", 3));

        assertNoMessageContainsInAnyCase(OTHER_VALUE);
    }

    @Test
    void hostOnAWithheldLineIsNotSent() throws IOException {
        String hidden = "vu8" + "kq2zr";
        write("app.env", "A=" + VALUE + "\nURL=https://" + hidden + ".example.com\n");
        script(verdict("UNCERTAIN", 0.5));

        assess(candidate(VALUE, "app.env", 1), candidate(null, "app.env", 2));

        assertNoMessageContainsInAnyCase(hidden);
    }

    @Test
    void anotherValueInThePathIsNotSentAsTheEnvironment() throws IOException {
        for (String file : List.of("application-" + OTHER_VALUE + ".yml", "application-" + VALUE + ".yml")) {
            clearInvocations(llm);
            write(file, "a: " + VALUE + "\n");
            script(verdict("REAL_SECRET", 0.9));

            assess(candidate(VALUE, file, 1), candidate(OTHER_VALUE, "gone.env", 1));

            assertNoMessageContainsInAnyCase(OTHER_VALUE);
            assertNoMessageContainsInAnyCase(VALUE);
        }
    }

    @Test
    void controlCharacterInAPathDoesNotUncoverAValue() {
        String other = "Hc3Yw" + "\u0001" + "P6sJd1Gf";
        script(verdict("REAL_SECRET", 0.9));

        assess(candidate(VALUE, "conf/" + other + ".env", 1), candidate(other, "gone.env", 1));

        assertNoMessageContains("P6sJd1Gf");
    }

    @Test
    void variableNameCutOutOfAnotherValueIsNotSent() throws IOException {
        // A name cannot start with a digit or hold a slash, so the rest of the value would pass for one.
        String other = "9/" + "Hc3Yw" + "P6sJd1" + "GfT5uE0";
        String line = other + ":" + VALUE;
        write("app.env", line + "\n");
        script(verdict("REAL_SECRET", 0.9));

        assess(candidate(VALUE, line, "app.env", 1, null), candidate(other, "app.env", 1));

        assertNoMessageContains("Hc3Yw" + "P6sJd1");
    }

    @Test
    void anotherValueCutShortInATokenIsNotSent() {
        String claim = "i".repeat(90) + OTHER_VALUE;
        String token = base64Url("{\"alg\":\"HS256\"}") + "." + base64Url("{\"iss\":\"" + claim + "\"}") + ".sig";
        script(verdict("REAL_SECRET", 0.9));

        assess(candidate(token, "gone.env", 1), candidate(OTHER_VALUE, "gone.env", 2));

        assertTrue(firstUserMessage().contains("alg=HS256"));
        assertNoMessageContains("Hc3Yw");
    }

    @Test
    void searchForTheSecretFindsItsOtherUses() throws IOException {
        write("first.env", "A=" + VALUE + "\n");
        write("deploy/second.yml", "password: " + VALUE + "\n");
        script(search(SecretRedactor.SECRET), verdict("REAL_SECRET", 0.9));

        assess(candidate(VALUE, "first.env", 1));

        assertTrue(lastContent(conversations().get(1)).contains("deploy/second.yml:1: password: " + SecretRedactor.SECRET));
        assertNoMessageContains(VALUE);
    }

    @Test
    void searchThatFindsNothingDoesNotEchoTheValue() throws IOException {
        // Quoting splits a value at \E, so the pattern does not hold it as one piece.
        String value = "q9Zt7" + "LmX2vB8\\E" + "nR4kWc3";
        write("first.env", "A=1\n");
        script(search("x" + SecretRedactor.SECRET), verdict("UNCERTAIN", 0.5));

        assess(candidate(value, "first.env", 1));

        assertNoMessageContains("q9Zt7" + "LmX2vB8");
        assertNoMessageContains("nR4kW" + "c3");
        assertTrue(lastContent(conversations().get(1)).contains("No matches found"));
    }

    @Test
    void lineOfACandidateWithoutAValueIsWithheld() throws IOException {
        String hidden = "webhook_token = " + "Vu8" + "Kq2Zr";
        write("conf/app.env", "A=" + VALUE + "\n" + hidden + "\nTAIL=1\n");
        script(readFile("conf/../conf/app.env", 1, 10), search("webhook_token"), verdict("REAL_SECRET", 0.9),
                verdict("UNCERTAIN", 0.5));

        assess(candidate(VALUE, "conf/app.env", 1), candidate(null, "./conf/app.env", 2));

        String withheld = SecretMask.WITHHELD;
        assertTrue(firstUserMessage().contains("2| " + withheld + "\n3| TAIL=1"));
        assertTrue(lastContent(conversations().get(1)).contains("2| " + withheld + "\n3| TAIL=1"));
        assertTrue(lastContent(conversations().get(2)).contains("conf/app.env:2: " + withheld));
        assertNoMessageContains(hidden);
        assertNoMessageContains("Vu8" + "Kq2Zr");
    }

    @Test
    void withheldLineIsAlsoLeftOutOfTheCommitVersion() throws Exception {
        String hidden = "Vu8" + "Kq2Zr";
        git("init", "-q");
        write("app.env", "A=" + VALUE + "\ntoken=" + hidden + "\nTAIL=1\n");
        git("add", "app.env");
        git("commit", "-q", "-m", "add");
        String commit = git("rev-parse", "HEAD").strip();
        git("rm", "-q", "app.env");
        script(verdict("UNCERTAIN", 0.5));

        assess(candidate(VALUE, null, "app.env", 1, commit), candidate(null, null, "app.env", 2, commit));

        assertTrue(firstUserMessage().contains("2| " + SecretMask.WITHHELD + "\n3| TAIL=1"));
        assertNoMessageContains(hidden);
    }

    @Test
    void movedLineOfACandidateWithoutAValueIsStillHidden() throws Exception {
        String hidden = "webhook_token = " + "Vu8" + "Kq2Zr";
        String commit = commitWithALineThatThenMoves(hidden);
        script(readFile("app.env", 1, 10), search("webhook_token"), verdict("UNCERTAIN", 0.5));

        assess(candidate(null, null, "app.env", 2, commit));

        assertNoMessageContains(hidden);
        assertNoMessageContains("Vu8" + "Kq2Zr");
        assertTrue(lastContent(conversations().get(1)).contains("6| TAIL=1"));
        assertTrue(lastContent(conversations().get(2)).contains("app.env:5: "));
    }

    @Test
    void savedReasoningNeverContainsAHiddenLine() throws Exception {
        when(llm.sendsRawSecretValues()).thenReturn(true);
        String hidden = "webhook_token = " + "Vu8" + "Kq2Zr";
        String commit = commitWithALineThatThenMoves(hidden);
        script(json(Map.of("action", "final", "classification", "REAL_SECRET", "confidence", 0.9,
                "reasoning", "The line " + hidden + " is live.", "recommendation", "Remove " + hidden + ".")));

        assess(candidate(null, null, "app.env", 2, commit));

        assertFalse(saved().reasoning().contains(hidden));
        assertFalse(saved().recommendation().contains(hidden));
    }

    @Test
    void shortLineOfACandidateWithoutAValueIsOnlyWithheldByNumber() throws IOException {
        write("app.env", "first\npin=123\nthird\npin=123\n");
        script(readFile("app.env", 1, 10), verdict("UNCERTAIN", 0.5));

        assess(candidate(null, "app.env", 2));

        assertTrue(lastContent(conversations().get(1)).contains(
                "1| first\n2| " + SecretMask.WITHHELD + "\n3| third\n4| pin=123"));
    }

    @Test
    void controlCharactersInThePathDoNotUncoverAWithheldLine() throws IOException {
        // Too short to be hidden by its text, so only the line number protects it.
        String hidden = "p=Zq81";
        write("app.env", "first\n" + hidden + "\nthird\n");
        script(readFile("\u0001app.env", 1, 10), readFile("app.env\u0008", 1, 10), readFile(" \u0001 app.env \u0002 ", 1, 10),
                verdict("UNCERTAIN", 0.5));

        assess(candidate(null, "app.env", 2));

        for (int call = 1; call <= 3; call++) {
            assertTrue(lastContent(conversations().get(call)).contains("2| " + SecretMask.WITHHELD + "\n3| third"));
        }
        assertNoMessageContains(hidden);
    }

    @Test
    void fileIsWithheldWhenTheLineOfACandidateWithoutAValueCannotBeRead() throws Exception {
        List<String> lines = List.of("alpha=11", "bravo=22", "webhook_token = " + "Vu8" + "Kq2Zr", "delta=44");
        commitWithALineThatThenMoves("unrelated=1");
        write("lost-commit.env", String.join("\n", lines) + "\n");
        write("big.env", String.join("\n", lines) + "\n" + "#".repeat(1 << 20) + "\n");
        write("other.env", "webhook_token_name=visible\n");
        script(readFile("lost-commit.env", 1, 10), search("webhook_token"), verdict("UNCERTAIN", 0.5),
                readFile("big.env", 1, 10), search("webhook_token"), verdict("UNCERTAIN", 0.5));

        assess(candidate(null, null, "lost-commit.env", 2, "0123456789abcdef0123456789abcdef01234567"),
                candidate(null, "big.env", 2));

        verifyChatCalls(6);
        for (String line : lines) {
            assertNoMessageContains(line);
        }
        assertNoMessageContains("#####");
        assertTrue(firstUserMessage().contains("1| " + SecretMask.WITHHELD + "\n2| " + SecretMask.WITHHELD));
        assertTrue(lastContent(conversations().get(1)).contains("3| " + SecretMask.WITHHELD + "\n4| " + SecretMask.WITHHELD));
        assertTrue(lastContent(conversations().get(2)).contains("lost-commit.env:3: " + SecretMask.WITHHELD));
        assertTrue(lastContent(conversations().get(2)).contains("other.env:1: webhook_token_name=visible"));
        assertTrue(lastContent(conversations().get(4)).contains("5| " + SecretMask.WITHHELD));
    }

    @Test
    void malformedCommitDoesNotFallBackToTheWorkingTree() throws Exception {
        String hidden = "webhook_token = " + "Vu8" + "Kq2Zr";
        write("app.env", "first=1\nsecond=22222\n" + hidden + "\n");
        script(readFile("app.env", 1, 10), verdict("UNCERTAIN", 0.5));

        // The commit id of a SHA-256 repository; its line 2 is not the one that stands there now.
        assess(candidate(null, null, "app.env", 2, "0123456789abcdef".repeat(4)));

        assertNoMessageContains(hidden);
        assertTrue(lastContent(conversations().get(1)).contains("3| " + SecretMask.WITHHELD));
        for (String blank : Arrays.asList(null, "", " ")) {
            assertEquals(Map.of(2, "second=22222"), contextReader.linesAt(repo.toString(), "app.env", blank, List.of(2)));
        }
    }

    @Test
    void withheldLineNextToAPemHeaderLeavesNeitherItsTextNorTheKey() throws IOException {
        String keyLine = "MIIEow" + "IBAAKCAQEA7bq2";
        String begin = "-----BEGIN RSA PRIVATE" + " KEY-----";
        String end = "-----END RSA PRIVATE" + " KEY-----";
        write("start.env", begin + "\n" + keyLine + "\n" + keyLine + "\n");
        write("end.env", begin + "\n" + keyLine + "\n" + end + " tail-of-the-line\n");
        write("middle.env", begin + "\n" + "not base64!\n" + keyLine + "\n");
        script(readFile("start.env", 1, 10), readFile("end.env", 1, 10), readFile("middle.env", 1, 10),
                verdict("UNCERTAIN", 0.5));

        assess(candidate(null, "start.env", 1), candidate(null, "end.env", 3), candidate(null, "middle.env", 2));

        assertNoMessageContains(keyLine);
        assertNoMessageContains("tail-of-the-line");
        assertNoMessageContains("not base64!");
    }

    @Test
    void matchOfACandidateWithoutAValueIsMasked() throws IOException {
        String match = "token " + "Vu8Kq2" + "ZrPz";
        write("a.env", "first\nuse " + match + "\n");
        write("b.env", "copy " + match + "\nB=" + VALUE + "\n");
        script(readFile("b.env", 1, 10), search(SecretRedactor.SECRET), verdict("UNCERTAIN", 0.5),
                readFile("b.env", 1, 10), verdict("UNCERTAIN", 0.5));

        assess(candidate(null, match, "a.env", 2, null), candidate(VALUE, "b.env", 2));

        assertNoMessageContains(match);
        assertTrue(lastContent(conversations().get(1)).contains("1| copy " + SecretRedactor.SECRET));
        assertTrue(lastContent(conversations().get(2)).contains("b.env:1: copy " + SecretRedactor.SECRET));
        assertTrue(lastContent(conversations().get(4)).contains("1| copy " + SecretRedactor.OTHER_SECRET));
    }

    @Test
    void candidateWithoutAValueIsAssessedFromContext() throws IOException {
        write("app.env", "# relay\ntoken=x\n");
        script(verdict("UNCERTAIN", 0.5));

        assess(candidate(null, "app.env", 2));

        ArgumentCaptor<List<CreateFindingService.SecretRow>> rows = ArgumentCaptor.captor();
        verify(createFindingService, times(1)).saveSecretAssessment(eq(branch), rows.capture(), any());
        assertEquals(1, rows.getValue().size());
        assertTrue(firstUserMessage().contains("1| # relay"));
    }

    @Test
    void savedReasoningNeverContainsTheValue() throws IOException {
        when(llm.sendsRawSecretValues()).thenReturn(true);
        write("app.env", "A=" + VALUE + "\nB=" + OTHER_VALUE + "\n");
        script(json(Map.of("action", "final", "classification", "REAL_SECRET", "confidence", 0.9,
                "reasoning", "The value " + VALUE + " stands next to " + OTHER_VALUE + ".",
                "recommendation", "Rotate " + VALUE + ".")), "");

        assess(candidate(VALUE, "app.env", 1), candidate(OTHER_VALUE, "app.env", 2));

        assertEquals("The value " + SecretRedactor.SECRET + " stands next to " + SecretRedactor.OTHER_SECRET + ".",
                saved().reasoning());
        assertEquals("Rotate " + SecretRedactor.SECRET + ".", saved().recommendation());
    }

    @Test
    void rawModeSendsTheValueAndRecordsNothing() throws IOException {
        when(llm.sendsRawSecretValues()).thenReturn(true);
        write("app.env", "PASSWORD=" + VALUE + "\n");
        recordingScript(verdict("REAL_SECRET", 0.9));

        assess(candidate(VALUE, "app.env", 1));

        assertTrue(firstUserMessage().contains("1| PASSWORD=" + VALUE));
        assertEquals(List.of(), recordedFiles());
    }

    @Test
    void maskedConversationIsRecorded() throws IOException {
        write("app.env", "PASSWORD=" + VALUE + "\n");
        recordingScript(verdict("REAL_SECRET", 0.9));

        assess(candidate(VALUE, "app.env", 1));

        assertEquals(1, recordedFiles().size());
        String recorded = Files.readString(recordedFiles().get(0));
        assertFalse(recorded.contains(VALUE));
        assertTrue(recorded.contains("1| PASSWORD=" + SecretRedactor.SECRET));
        assertEquals("secret-1", JSON.readTree(recorded).path("itemRef").asText());
        assertEquals("REAL_SECRET", JSON.readTree(recorded).path("verdict").asText());
    }

    // The context reader

    @Test
    void contextReaderRejectsABadCommitOrPath() throws Exception {
        git("init", "-q");
        write("app.env", "PASSWORD=x\n");
        git("add", "app.env");
        git("commit", "-q", "-m", "add");
        String commit = git("rev-parse", "HEAD").strip();

        assertTrue(around("app.env", commit).contains("1| PASSWORD=x"));
        for (String bad : Arrays.asList("--output=x", "HEAD", "abc", "", null, commit + "\n", commit + "^")) {
            assertTrue(around("app.env", bad).contains("context unavailable"), String.valueOf(bad));
        }
        for (String bad : Arrays.asList("../x", "a/../../x", repo.resolve("app.env").toString(), "", null, ".git/config")) {
            assertTrue(around(bad, commit).contains("context unavailable"), String.valueOf(bad));
            assertTrue(contextReader.around(repo.toString(), place(bad, 1, commit), true, 15,
                    new SecretRedactor(VALUE, List.of(), false)).contains("context unavailable"), String.valueOf(bad));
        }
        assertFalse(Files.exists(repo.resolve("x")));
    }

    @Test
    void contextKeepsTheLinesAroundThePlace() throws IOException {
        StringBuilder content = new StringBuilder();
        for (int i = 1; i <= 60; i++) {
            content.append("line-").append(i).append(i == 30 ? "=" + VALUE : "").append('\n');
        }
        write("long.env", content.toString());

        String context = contextReader.around(repo.toString(), place("long.env", 30, null), true, 15,
                new SecretRedactor(VALUE, List.of(), false));

        assertTrue(context.contains("\n15| line-15\n"));
        assertTrue(context.contains("\n30| line-30=" + SecretRedactor.SECRET + "\n"));
        assertTrue(context.endsWith("\n45| line-45"));
        assertFalse(context.contains("14| line-14"));
    }

    @Test
    void keyLongerThanTheWindowIsMaskedInTheContext() throws IOException {
        StringBuilder content = new StringBuilder("first\n-----BEGIN RSA PRIVATE" + " KEY-----\n");
        String keyLine = "MIIEow" + "IBAAKCAQEA7bq2";
        content.append((keyLine + "\n").repeat(40)).append("-----END RSA PRIVATE" + " KEY-----\nlast\n");
        write("key.pem", content.toString());

        String context = contextReader.around(repo.toString(), place("key.pem", 20, null), true, 5,
                new SecretRedactor(null, List.of(), false));

        assertFalse(context.contains(keyLine));
        assertTrue(context.contains(SecretRedactor.OTHER_SECRET));
        assertFalse(context.contains("first"));
        assertFalse(context.contains("last"));
    }

    @Test
    void oversizedFileGivesNoContext() throws IOException {
        write("big.env", "PASSWORD=x\n" + "#".repeat(1 << 20));

        assertTrue(contextReader.around(repo.toString(), place("big.env", 1, null), true, 15,
                new SecretRedactor(VALUE, List.of(), false)).contains("context unavailable"));
    }

    // The batch

    @Test
    void oneFailingGroupDoesNotStopTheOthers() throws IOException {
        write("app.env", "A=" + VALUE + "\nB=" + OTHER_VALUE + "\n");
        when(llm.chatCompletion(anyList(), anyBoolean(), any()))
                .thenThrow(new IllegalStateException("answer about " + VALUE))
                .thenReturn(new LlmResponse(verdict("REAL_SECRET", 0.9), 0, 0));

        assess(candidate(VALUE, "app.env", 1), candidate(OTHER_VALUE, "app.env", 2));

        ArgumentCaptor<List<CreateFindingService.SecretRow>> rows = ArgumentCaptor.captor();
        verify(createFindingService, times(1)).saveSecretAssessment(eq(branch), rows.capture(), any());
        assertEquals("app.env:2", rows.getValue().get(0).location());
        List<String> warnings = logged.list.stream()
                .filter(event -> event.getLevel() == Level.WARN).map(ILoggingEvent::getFormattedMessage).toList();
        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0).contains("group/app") && warnings.get(0).contains("IllegalStateException"));
        verify(progress, times(2)).advance(codeRepo.getId(), Finding.Source.SECRETS);
    }

    @Test
    void groupsOutsideTheConfiguredSeveritiesAreSkipped() throws IOException {
        when(llm.analysisSeverities(Finding.Source.SECRETS)).thenReturn(Set.of(Finding.Severity.HIGH));
        write("app.env", "A=" + VALUE + "\n");

        assess(candidate(VALUE, "app.env", 1));

        verifyChatCalls(0);
        verifyNothingSaved();
    }

    @Test
    void loweredFindingIsStillAssessedByItsScannerSeverity() throws IOException {
        when(llm.analysisSeverities(Finding.Source.SECRETS)).thenReturn(Set.of(Finding.Severity.CRITICAL));
        write("app.env", "A=" + VALUE + "\n");
        SecretCandidate candidate = candidate(VALUE, "app.env", 1);
        assertTrue(candidate.finding().adjustSeverity(Finding.Severity.HIGH));
        script(verdict("REAL_SECRET", 0.9));

        assess(candidate);

        verifyChatCalls(1);
    }

    @Test
    void progressCountsGroups() throws IOException {
        write("app.env", "A=" + VALUE + "\nB=" + OTHER_VALUE + "\n");
        script(verdict("REAL_SECRET", 0.9));

        assess(candidate(VALUE, "app.env", 1), candidate(OTHER_VALUE, "app.env", 2));

        verify(progress).begin(codeRepo.getId(), Finding.Source.SECRETS, 2);
        verify(progress, times(2)).advance(codeRepo.getId(), Finding.Source.SECRETS);
        verify(progress, never()).begin(anyLong(), anyInt());
        verify(progress, never()).advance(anyLong());
        verify(progress, never()).clear(anyLong(), any());
    }

    @Test
    void interruptedBatchSavesNothingAndKeepsTheFlag() throws Exception {
        write("app.env", "A=" + VALUE + "\n");
        CountDownLatch asked = new CountDownLatch(1);
        CountDownLatch answered = new CountDownLatch(1);
        when(llm.chatCompletion(anyList(), anyBoolean(), any())).thenAnswer(call -> {
            asked.countDown();
            try {
                Thread.sleep(TimeUnit.SECONDS.toMillis(30));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            answered.countDown();
            return new LlmResponse(verdict("REAL_SECRET", 0.9), 0, 0);
        });
        AtomicBoolean flag = new AtomicBoolean();
        Thread batch = new Thread(() -> {
            assess(candidate(VALUE, "app.env", 1));
            flag.set(Thread.currentThread().isInterrupted());
        });

        batch.start();
        assertTrue(asked.await(10, TimeUnit.SECONDS));
        batch.interrupt();
        batch.join(TimeUnit.SECONDS.toMillis(10));

        assertFalse(batch.isAlive());
        assertTrue(flag.get());
        assertTrue(answered.await(10, TimeUnit.SECONDS));
        verify(createFindingService, after(200).never()).saveSecretAssessment(any(), any(), any());
    }

    @Test
    void workersDoNotKeepTheApplicationAlive() throws IOException {
        write("app.env", "A=" + VALUE + "\n");
        AtomicBoolean daemon = new AtomicBoolean();
        when(llm.chatCompletion(anyList(), anyBoolean(), any())).thenAnswer(call -> {
            daemon.set(Thread.currentThread().isDaemon());
            return new LlmResponse(verdict("REAL_SECRET", 0.9), 0, 0);
        });

        assess(candidate(VALUE, "app.env", 1));

        assertTrue(daemon.get());
    }

    // Helpers

    private void assess(SecretCandidate... candidates) {
        service.verify(List.of(candidates), repo.toString(), codeRepo, branch);
    }

    /** The model's answers in order; the last one repeats. */
    private void script(String... answers) {
        OngoingStubbing<LlmResponse> stubbing = when(llm.chatCompletion(anyList(), anyBoolean(), any()));
        for (String answer : answers) {
            stubbing = stubbing.thenReturn(new LlmResponse(answer, 0, 0));
        }
    }

    /** Answers like the real client, which hands every exchange to the recorder. */
    private void recordingScript(String answer) {
        when(llm.chatCompletion(anyList(), anyBoolean(), any())).thenAnswer(call -> {
            LlmConversationRecorder.record(call.getArgument(0), "model", 1L, 1, "ok", answer);
            return new LlmResponse(answer, 0, 0);
        });
    }

    private List<Path> recordedFiles() throws IOException {
        try (Stream<Path> files = Files.walk(recordings)) {
            return files.filter(Files::isRegularFile).toList();
        }
    }

    private void verifyChatCalls(int calls) {
        verify(llm, times(calls)).chatCompletion(anyList(), eq(true), eq(Finding.Source.SECRETS));
        verify(llm, times(calls)).chatCompletion(anyList(), anyBoolean(), any());
    }

    private void verifyNothingSaved() {
        verify(createFindingService, never()).saveSecretAssessment(any(), any(), any());
    }

    private SecretAssessment saved() {
        ArgumentCaptor<SecretAssessment> assessment = ArgumentCaptor.captor();
        verify(createFindingService, times(1)).saveSecretAssessment(eq(branch), any(), assessment.capture());
        return assessment.getValue();
    }

    private List<List<Map<String, Object>>> conversations() {
        ArgumentCaptor<List<Map<String, Object>>> messages = ArgumentCaptor.captor();
        verify(llm, atLeastOnce()).chatCompletion(messages.capture(), anyBoolean(), any());
        return messages.getAllValues();
    }

    private String firstUserMessage() {
        Map<String, Object> message = conversations().get(0).get(1);
        assertEquals("user", message.get("role"));
        return content(message);
    }

    private static String lastContent(List<Map<String, Object>> conversation) {
        return content(conversation.get(conversation.size() - 1));
    }

    private static String content(Map<String, Object> message) {
        return String.valueOf(message.get("content"));
    }

    private void assertNoMessageContains(String text) {
        conversations().stream().flatMap(List::stream).forEach(message ->
                assertFalse(content(message).contains(text), () -> "sent to the model: " + content(message)));
    }

    private void assertNoMessageContainsInAnyCase(String text) {
        conversations().stream().flatMap(List::stream).forEach(message ->
                assertFalse(content(message).toLowerCase(Locale.ROOT).contains(text.toLowerCase(Locale.ROOT)),
                        () -> "sent to the model: " + content(message)));
    }

    private static String base64Url(String text) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String verdict(String classification, Object confidence, String... evidence) {
        return json(Map.of("action", "final", "classification", classification, "environment", "unknown",
                "confidence", confidence, "evidence", List.of(evidence),
                "reasoning", "Because.", "recommendation", "Do it."));
    }

    private static String agree(boolean agree) {
        return json(Map.of("agree", agree, "reason", "Checked."));
    }

    private static String readFile(String path, int start, int end) {
        return json(Map.of("action", "read_file", "path", path, "start_line", start, "end_line", end));
    }

    private static String search(String pattern) {
        return json(Map.of("action", "search_repo", "pattern", pattern, "path_glob", ""));
    }

    private static String json(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private String around(String file, String commit) {
        return contextReader.around(repo.toString(), place(file, 1, commit), false, 15,
                new SecretRedactor(VALUE, List.of(), false));
    }

    /** The line is the second one in the returned commit and the fifth one in the checkout. */
    private String commitWithALineThatThenMoves(String line) throws Exception {
        git("init", "-q");
        write("app.env", "HEAD=1\n  " + line + "\nTAIL=1\n");
        git("add", "app.env");
        git("commit", "-q", "-m", "add");
        String commit = git("rev-parse", "HEAD").strip();
        write("app.env", "HEAD=1\nONE=1\nTWO=2\nTHREE=3\n  " + line + "\nTAIL=1\n");
        git("add", "app.env");
        git("commit", "-q", "-m", "insert");
        return commit;
    }

    private static SecretEvidence.Place place(String file, int line, String commit) {
        return new SecretEvidence.Place(file, line, commit, null, SecretEvidence.PathClass.CONFIG, null, null, false);
    }

    private static SecretCandidate candidate(String value, String file, int line) {
        return candidate(value, null, file, line, null);
    }

    private static SecretCandidate candidate(String value, String match, String file, int line, String commit) {
        Vulnerability vulnerability = new Vulnerability("Generic API Key", null, null, null, Finding.Severity.CRITICAL,
                null, null, null);
        Finding finding = new Finding(vulnerability, null, null, null, null, "Found Secret", file + ":" + line,
                Finding.Severity.CRITICAL, Finding.Source.SECRETS);
        return new SecretCandidate(finding, value, match, file, line, commit, null, "generic-api-key", null,
                SecretCandidate.Origin.GITLEAKS);
    }

    private void write(String relative, String content) throws IOException {
        Path file = repo.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private String git(String... arguments) throws Exception {
        List<String> command = new ArrayList<>(List.of("git", "-c", "user.name=Test", "-c", "user.email=test@example.com",
                "-c", "commit.gpgsign=false"));
        command.addAll(List.of(arguments));
        Process process = new ProcessBuilder(command).directory(repo.toFile()).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), output);
        return output;
    }
}
