package io.mixeway.mixewayflowapi.integrations.scanner.secrets.service;

import io.mixeway.mixewayflowapi.integrations.scanner.secrets.dto.SecretCandidate;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.service.SecretEvidence.PathClass;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.service.SecretEvidence.PemType;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.service.SecretEvidence.Variant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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
                "abcdefghijkl", "123456789012", "your-example-token")) {
            assertTrue(evidenceOf(value).placeholder(), value);
        }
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
    void unreadableFileIsSkipped() throws IOException {
        Files.write(repo.resolve("blob.bin"), new byte[]{0x00, (byte) 0xFF, (byte) 0xFE});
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
