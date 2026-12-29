package io.mixeway.mixewayflowapi.integrations.scanner.secrets.service;

import io.mixeway.mixewayflowapi.integrations.scanner.secrets.dto.SecretCandidate;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.service.SecretEvidence.PathClass;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.service.SecretEvidence.PemType;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.service.SecretEvidence.Variant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Values that look like secrets are built from pieces, so that no scanner flags this file. */
class SecretEvidenceBuilderTest {

    private static final String RANDOM = "q7Lp2vX9sT4kWm1Z";
    private static final String LETTERS_24 = "q7Lp2vX9sT4kWm1Zr8Nd3HbY";

    private final SecretEvidenceBuilder builder = new SecretEvidenceBuilder(new SecretTokenFormats());

    @TempDir
    Path repo;

    @Test
    void awsAccessKeyIsALiveFormat() {
        SecretEvidence evidence = evidenceOf("AKIA" + "Q7LP2VX9ST4KWM1Z");

        assertEquals(Variant.LIVE, evidence.variant());
        assertEquals("AWS", evidence.provider());
    }

    @Test
    void stripeTestKeyIsATestFormat() {
        assertEquals(Variant.TEST, evidenceOf("sk_test_" + LETTERS_24).variant());
    }

    @Test
    void publishableKeyIsPublic() {
        assertEquals(Variant.PUBLIC, evidenceOf("pk_live_" + LETTERS_24).variant());
    }

    @Test
    void googleApiKeyIsLive() {
        assertEquals(Variant.LIVE, evidenceOf("AIza" + LETTERS_24 + "q7Lp2vX9sT4").variant());
    }

    @Test
    void documentedExampleIsKnown() {
        assertTrue(evidenceOf("AKIA" + "IOSFODNN7EXAMPLE").knownExample());
        assertFalse(evidenceOf(RANDOM).knownExample());
    }

    @Test
    void placeholdersAreRecognised() {
        for (String value : List.of("changeme", "<your-api-key>", "${API_KEY}", "xxxxxxxxxxxx",
                "abcdefghijkl", "123456789012", "your-example-token", "CHANGEME", "ChangeMe")) {
            assertTrue(evidenceOf(value).placeholder(), value);
        }
    }

    @Test
    void placeholderWordInsideALiveFormatIsNotAPlaceholder() {
        for (String rest : List.of("q7Lp2" + "xXx" + "9sT4kWm1Zr8Nd3Hb", "q7Lp2" + "FakE" + "9sT4kWm1Zr8Nd3Hb")) {
            SecretEvidence evidence = evidenceOf("sk_live_" + rest);

            assertEquals(Variant.LIVE, evidence.variant());
            assertFalse(evidence.placeholder(), rest);
        }
    }

    @Test
    void liveFormatWhoseWholeRestIsAPlaceholderIsOne() {
        for (String rest : List.of("x".repeat(16), "example", "EXAMPLE", "0".repeat(24), "abcdefghijkl", "<your-key>", "${KEY}")) {
            assertTrue(evidenceOf("sk_live_" + rest).placeholder(), rest);
        }
        assertFalse(evidenceOf("sk_live_").placeholder());
    }

    @Test
    void placeholderWordInsideAnyOtherValueStillCounts() {
        assertTrue(evidenceOf("q7Lp2" + "dummy" + "9sT4").placeholder());
        assertTrue(evidenceOf("sk_test_" + "q7Lp2" + "dummy" + "9sT4").placeholder());
    }

    @Test
    void randomValueIsNotAPlaceholder() {
        SecretEvidence evidence = evidenceOf(RANDOM);

        assertFalse(evidence.placeholder());
        assertFalse(evidence.looksLikeAPlaceholder());
        assertEquals(16, evidence.length());
        assertEquals(4.0, evidence.entropy(), 0.001);
    }

    @Test
    void pemHeadersGiveTheKeyType() {
        assertEquals(PemType.PUBLIC_KEY, evidenceOf(pem("PUBLIC " + "KEY")).pemType());
        assertEquals(PemType.CERTIFICATE, evidenceOf(pem("CERTIFICATE")).pemType());
        assertEquals(PemType.PRIVATE_KEY, evidenceOf(pem("RSA " + "PRIVATE KEY")).pemType());
        assertEquals(PemType.ENCRYPTED_PRIVATE_KEY, evidenceOf(pem("ENCRYPTED " + "PRIVATE KEY")).pemType());
        assertEquals(PemType.ENCRYPTED_PRIVATE_KEY, evidenceOf("-----BEGIN RSA " + "PRIVATE KEY-----\n"
                + "Proc-Type: 4,ENCRYPTED\n" + RANDOM).pemType());
        assertEquals(PemType.PRIVATE_KEY, evidenceOf(pem("CERTIFICATE") + "\n" + pem("PRIVATE " + "KEY")).pemType());
        assertEquals("pem", evidenceOf(pem("CERTIFICATE")).shape());
        assertEquals(PemType.NONE, evidenceOf(RANDOM).pemType());
    }

    @Test
    void sshPublicKeyIsRecognised() {
        assertTrue(evidenceOf("ssh-ed25519 " + "AAAAC3NzaC1lZDI1NTE5AAAAIOq7 user@host").sshPublicKey());
        assertFalse(evidenceOf(RANDOM).sshPublicKey());
    }

    @Test
    void jwtIsDecodedToFieldNamesOnly() {
        String token = base64Url("{\"alg\":\"HS256\",\"typ\":\"JWT\"}") + "."
                + base64Url("{\"sub\":\"1\",\"iss\":\"https://issuer.test\",\"exp\":1700000000,\"email\":\"a@b.test\"}")
                + "." + base64Url("signature");

        SecretEvidence evidence = evidenceOf(token);

        assertEquals("jwt", evidence.shape());
        String summary = evidence.jwtSummary();
        assertTrue(summary.contains("alg=HS256"), summary);
        assertTrue(summary.contains("typ=JWT"), summary);
        assertTrue(summary.contains("iss=https://issuer.test"), summary);
        assertTrue(summary.contains("exp=1700000000"), summary);
        assertTrue(summary.contains("email"), summary);
        assertFalse(summary.contains("a@b.test"), summary);
        assertNull(evidenceOf(RANDOM).jwtSummary());
    }

    @Test
    void shapesAreRecognised() {
        assertEquals("uuid", evidenceOf("3f2b8c1a-9d4e-4f6a-" + "b7c2-1e5a8d9f0c3b").shape());
        assertEquals("hex32", evidenceOf("9f86d081884c7d65".repeat(2)).shape());
        assertEquals("hex40", evidenceOf("9f86d081884c7d659f86".repeat(2)).shape());
        assertEquals("hex64", evidenceOf("9f86d081884c7d65".repeat(4)).shape());
        assertEquals("base64", evidenceOf("cTdMcDJ2WDlzVDRrV20xWg==").shape());
        assertEquals("other", evidenceOf("q7Lp!2vX9").shape());
    }

    @Test
    void pathsAreClassified() {
        assertClass(PathClass.TEST, "src/test/java/A.java");
        assertClass(PathClass.FIXTURE, "src/test/resources/fixtures/k.json");
        assertClass(PathClass.MOCK, "src/main/java/MockGateway.java");
        assertClass(PathClass.EXAMPLE, ".env.example");
        assertClass(PathClass.DOCS, "docs/setup.md");
        assertClass(PathClass.CI, ".github/workflows/ci.yml");
        assertClass(PathClass.CONFIG, "src/main/resources/application-dev.yml");
        assertClass(PathClass.CODE, "src/main/java/Pay.java");
        assertClass(PathClass.CONFIG, "src/main/resources/latest.json");
        assertClass(PathClass.CODE, "src/main/java/Resample.java");
        assertClass(PathClass.TEST, "src/main/java/FooTest.java");
        assertClass(PathClass.TEST, "src/__tests__/a.js");
        assertClass(PathClass.CODE, "src/main/java/contest/Entry.java");
        assertClass(PathClass.CONFIG, "chart/templates/secret.yaml");
        assertClass(PathClass.CODE, "src/main/resources/templates/mail.html");
        assertClass(PathClass.EXAMPLE, ".env.template");
        assertClass(PathClass.EXAMPLE, "config.template.yml");
        assertClass(PathClass.EXAMPLE, "examples/main.go");
        assertClass(PathClass.CODE, "src/main/java/EmailTemplate.java");
        assertClass(PathClass.CODE, "src/main/java/SampleRateConverter.java");
        assertClass(PathClass.CODE, "src/main/java/ExampleMatcherConfig.java");
        assertClass(PathClass.CODE, "src/main/java/KeySpec.java");
        assertClass(PathClass.CONFIG, "openapi-spec/api.yml");
        assertClass(PathClass.TEST, "spec/models/user.rb");
        assertClass(PathClass.TEST, "web/app.spec.ts");
        assertClass(PathClass.EXAMPLE, "config.sample.yml");
        assertClass(PathClass.EXAMPLE, "examples/app/config.yml");
        assertClass(PathClass.EXAMPLE, "demo/Main.java");
        assertClass(PathClass.CODE, "demo-service/src/main/java/Main.java");
    }

    @Test
    void profileComesFromTheFileName() {
        assertEquals("dev", placeOf("src/main/resources/application-dev.yml").profile());
        assertEquals("production", placeOf(".env.production").profile());
        assertEquals("staging", placeOf("deploy/staging/values.yml").profile());
        assertNull(placeOf("src/main/java/Pay.java").profile());
    }

    @Test
    void placeCarriesTheVariableNameAndTheCommentFlag() throws IOException {
        write("src/Pay.java", "class Pay {\n    // apiKey = \"" + RANDOM + "\"\n}\n");
        SecretCandidate candidate = candidate(RANDOM, "apiKey = \"" + RANDOM + "\"", "src/Pay.java", 2);

        SecretEvidence.Place place = build(RANDOM, candidate).places().get(0);

        assertEquals("apiKey", place.variableName());
        assertTrue(place.comment());
        assertEquals("abc123", place.commit());
        assertEquals("2026-01-02", place.commitDate());
        assertEquals(2, place.line());
    }

    @Test
    void privateKeyHeaderIsNotAComment() throws IOException {
        String key = pem("PRIVATE " + "KEY");
        write("server.pem", key);

        assertFalse(build(key, candidate(key, key, "server.pem", 1)).places().get(0).comment());
    }

    @Test
    void occurrencesAreCountedByPathClass() throws IOException {
        write("src/test/A.java", "a = \"" + RANDOM + "\"");
        write("src/main/B.java", "b = \"" + RANDOM + "\"");
        write(".git/config", RANDOM);

        SecretEvidence evidence = evidenceOf(RANDOM);

        assertEquals(1, evidence.occurrencesInTests());
        assertEquals(1, evidence.occurrencesElsewhere());
        assertTrue(evidence.inHead());
    }

    @Test
    void valueGoneFromHeadIsNotInHead() throws IOException {
        write("src/main/B.java", "nothing here");

        SecretEvidence evidence = evidenceOf(RANDOM);

        assertFalse(evidence.inHead());
        assertEquals(0, evidence.occurrencesInTests());
        assertEquals(0, evidence.occurrencesElsewhere());
    }

    @Test
    void missingCheckoutIsNotInHead() {
        SecretEvidence evidence = builder.build(
                new SecretGroup(RANDOM, List.of(candidate(RANDOM, null, "a.yml", 1))),
                repo.resolve("gone").toString());

        assertFalse(evidence.inHead());
    }

    @Test
    void symbolicLinksAreNotFollowed(@TempDir Path outside) throws IOException {
        Files.writeString(outside.resolve("leak.txt"), RANDOM);
        Files.createSymbolicLink(repo.resolve("linked-dir"), outside);
        Files.createSymbolicLink(repo.resolve("linked.txt"), outside.resolve("leak.txt"));

        assertFalse(evidenceOf(RANDOM).inHead());
        assertFalse(build(null, candidate(null, null, "linked-dir/leak.txt", 1)).inHead());
    }

    @Test
    void nearbyHostsAreCollected() throws IOException {
        write("app.properties", "url=https://api.staging.acme.test/v1\n"
                + "key=" + RANDOM + "\n"
                + "db=postgres://app:hunter2@10.1.2.3:5432/x\n"
                + "cache=localhost:6379\n"
                + "\n\n\n\n\n"
                + "far=https://far.acme.test\n");

        List<String> hosts = evidenceOf(RANDOM).nearbyHosts();

        assertEquals(List.of("api.staging.acme.test", "10.1.2.3", "localhost"), hosts);
    }

    @Test
    void hostOfAConnectionStringSecretIsKeptWithoutItsCredentials() throws IOException {
        String url = "postgres://app:" + "q7Lp2/vX9@sT4@db.acme.test:5432/x";
        write("app.properties", "url=" + url + "\n");

        assertEquals(List.of("db.acme.test"), evidenceOf(url).nearbyHosts());
    }

    @Test
    void hostOfAUrlSecretWithoutCredentialsIsKept() throws IOException {
        String url = "https://hooks.acme.test/services/" + RANDOM;
        write("app.properties", "url=" + url + "\n");

        assertEquals(List.of("hooks.acme.test"), evidenceOf(url).nearbyHosts());
    }

    @Test
    void unreadableFileIsSkipped() throws IOException {
        ByteArrayOutputStream blob = new ByteArrayOutputStream();
        blob.write(new byte[]{0x00, (byte) 0xFF, (byte) 0xFE});
        blob.write(RANDOM.getBytes(StandardCharsets.UTF_8));
        Files.write(repo.resolve("blob.bin"), blob.toByteArray());
        write("a.yml", "key: " + RANDOM);

        SecretEvidence evidence = assertDoesNotThrow(() -> evidenceOf(RANDOM));

        assertEquals(1, evidence.occurrencesElsewhere());
    }

    @Test
    void candidateWithoutAValueStillGetsItsPlaces() throws IOException {
        write("a.yml", "key: something");

        SecretEvidence evidence = build(null, candidate(null, null, "a.yml", 1));

        assertEquals(1, evidence.places().size());
        assertEquals(0, evidence.length());
        assertEquals(0, evidence.entropy());
        assertEquals("other", evidence.shape());
        assertTrue(evidence.inHead());
        assertFalse(build(null, candidate(null, null, "../a.yml", 1)).inHead());
    }

    @Test
    void evidenceDoesNotContainTheValue() throws IOException {
        String value = "Zr8Nd3HbYq7Lp2vX9sT4kWm1";
        String match = "api.token: " + value;
        write("config/application-prod.yml", "url: https://" + value + "@api.acme.test/v1\n" + match + "\n");

        SecretEvidence evidence = build(value, candidate(value, match, "config/application-prod.yml", 2));

        assertTrue(evidence.inHead());
        assertEquals("api.token", evidence.places().get(0).variableName());
        assertEquals(List.of("api.acme.test"), evidence.nearbyHosts());
        assertFalse(evidence.toString().contains(value), evidence.toString());
    }

    @Test
    void fileAboveOneMebibyteIsSkipped() throws IOException {
        write("big.txt", RANDOM + "\n" + "x".repeat(1024 * 1024));

        SecretEvidence evidence = evidenceOf(RANDOM);

        assertEquals(0, evidence.occurrencesInTests());
        assertEquals(0, evidence.occurrencesElsewhere());
        assertFalse(evidence.inHead());
    }

    @Test
    void veryLongLineNearTheSecretDoesNotStallTheBuild() throws IOException {
        String longLine = "a.".repeat(100_000);
        write("config/app.yml", "key: " + RANDOM + "\n" + longLine + "\n");
        SecretCandidate candidate = candidate(RANDOM, longLine + " = " + RANDOM, "config/app.yml", 2);

        SecretEvidence evidence = assertTimeoutPreemptively(Duration.ofSeconds(5), () -> build(RANDOM, candidate));

        assertTrue(evidence.inHead());
        assertNull(evidence.places().get(0).variableName());
    }

    @Test
    void privateKeyHeaderInAnyCandidateWins() {
        SecretCandidate publicKey = candidate(RANDOM, pem("PUBLIC " + "KEY"), "a.pem", 1);
        SecretCandidate privateKey = candidate(RANDOM, pem("PRIVATE " + "KEY"), "b.pem", 1);

        SecretEvidence evidence = builder.build(
                new SecretGroup(RANDOM, List.of(publicKey, privateKey)), repo.toString());

        assertEquals(PemType.PRIVATE_KEY, evidence.pemType());
    }

    @Test
    void checkoutDirectoryNameDoesNotClassifyFiles() throws IOException {
        write("demo-tests/src/main/java/Pay.java", "// " + RANDOM);
        Path checkout = repo.resolve("demo-tests");
        String absolute = checkout.resolve("src/main/java/Pay.java").toString();

        SecretEvidence.Place place = builder.build(
                new SecretGroup(RANDOM, List.of(candidate(RANDOM, null, absolute, 1))), checkout.toString())
                .places().get(0);

        assertEquals(PathClass.CODE, place.pathClass());
        assertEquals("src/main/java/Pay.java", place.file());
        assertTrue(place.comment());
    }

    @Test
    void filesOutsideTheCheckoutAreNeitherClassifiedNorRead() throws IOException {
        write("outside/test/A.java", "// " + RANDOM);
        Path checkout = Files.createDirectories(repo.resolve("checkout"));

        for (String file : List.of(repo.resolve("outside/test/A.java").toString(), "../outside/test/A.java")) {
            SecretEvidence.Place place = builder.build(
                    new SecretGroup(RANDOM, List.of(candidate(RANDOM, null, file, 1))), checkout.toString())
                    .places().get(0);

            assertEquals(PathClass.CODE, place.pathClass(), file);
            assertNull(place.profile(), file);
            assertFalse(place.comment(), file);
        }
    }

    @Test
    void jwtSummaryIsBounded() {
        StringBuilder payload = new StringBuilder("{\"iss\":\"line\\nbreak\\u2028" + "i".repeat(500) + "\"");
        payload.append(",\"").append("n".repeat(500)).append("\":1");
        for (int i = 0; i < 40; i++) {
            payload.append(",\"field").append(i).append("\":1");
        }
        payload.append('}');
        String token = base64Url("{\"alg\":\"HS256\"}") + "." + base64Url(payload.toString()) + ".sig";

        String summary = evidenceOf(token).jwtSummary();

        assertTrue(summary.contains("field17"), summary);
        assertFalse(summary.contains("field18"), summary);
        assertFalse(summary.contains("n".repeat(101)), summary);
        assertFalse(summary.contains("i".repeat(101)), summary);
        assertTrue(summary.contains("iss=linebreak"), summary);
        assertFalse(summary.contains("\n"), summary);
        assertFalse(summary.contains(String.valueOf((char) 0x2028)), summary);
    }

    @Test
    void variableNameIsTheNearestAssignment() {
        String match = "{\"username\": \"admin\", \"password\": \"" + RANDOM + "\"}";

        SecretEvidence evidence = build(RANDOM, candidate(RANDOM, match, "a.json", 1));

        assertEquals("password", evidence.places().get(0).variableName());
    }

    private SecretEvidence evidenceOf(String value) {
        return build(value, candidate(value, null, "config/app.yml", 1));
    }

    private SecretEvidence build(String value, SecretCandidate candidate) {
        return builder.build(new SecretGroup(value, List.of(candidate)), repo.toString());
    }

    private SecretEvidence.Place placeOf(String file) {
        return build(RANDOM, candidate(RANDOM, null, file, 1)).places().get(0);
    }

    private void assertClass(PathClass expected, String file) {
        assertEquals(expected, placeOf(file).pathClass(), file);
    }

    private static SecretCandidate candidate(String secret, String match, String file, int line) {
        return new SecretCandidate(null, secret, match, file, line, "abc123", "2026-01-02", "rule", null,
                SecretCandidate.Origin.GITLEAKS);
    }

    private void write(String file, String content) throws IOException {
        Path path = repo.resolve(file);
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }

    private static String pem(String label) {
        return "-----BEGIN " + label + "-----\n" + RANDOM + "\n-----END " + label + "-----";
    }

    private static String base64Url(String text) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }
}
