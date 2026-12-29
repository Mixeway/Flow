package io.mixeway.mixewayflowapi.integrations.scanner.secrets.service;

import io.mixeway.mixewayflowapi.domain.finding.SecretAssessment;
import io.mixeway.mixewayflowapi.domain.finding.SecretClassification;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.service.SecretEvidence.PathClass;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.service.SecretEvidence.PemType;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.service.SecretEvidence.Place;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.service.SecretEvidence.Variant;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.service.SecretTriagePolicy.Citation;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.service.SecretTriagePolicy.Verdict;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import static io.mixeway.mixewayflowapi.domain.finding.SecretClassification.MOCK_OR_PLACEHOLDER;
import static io.mixeway.mixewayflowapi.domain.finding.SecretClassification.NOT_A_SECRET;
import static io.mixeway.mixewayflowapi.domain.finding.SecretClassification.PUBLIC_IDENTIFIER;
import static io.mixeway.mixewayflowapi.domain.finding.SecretClassification.PUBLIC_KEY_MATERIAL;
import static io.mixeway.mixewayflowapi.domain.finding.SecretClassification.REAL_SECRET;
import static io.mixeway.mixewayflowapi.domain.finding.SecretClassification.TEST_CREDENTIAL;
import static io.mixeway.mixewayflowapi.domain.finding.SecretClassification.UNCERTAIN;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class SecretTriagePolicyTest {

    private static final String LIVE_SENTENCE = "Kept as a real secret: the value has a live provider format.";
    private static final String PEER_SENTENCE = "A second review did not confirm the assessment.";
    private static final String CONFIDENCE_SENTENCE = "Confidence is below 0.70.";
    private static final String PUBLIC_SENTENCE = "Nothing in the value's format shows it is public.";
    private static final String PRIVATE_KEY_SENTENCE = "A private key cannot be assessed as not a secret.";
    private static final String OUTSIDE_SENTENCE = "The value also appears outside tests, examples and documentation.";
    private static final String PATH_SENTENCE = "Only the path suggests a mock; treated as a test credential.";

    private static final String UNKNOWN_VALUE_SENTENCE =
            "The value itself is not known, so it is not dismissed automatically.";

    private static final String SECRET_FILE = "src/test/java/AppTest.java";
    private static final String OTHER_LINE = "src/test/java/FakeServer.java:3 starts a stub";

    // Decisions without the model

    @Test
    void knownExampleIsDecidedWithoutLlm() {
        SecretAssessment assessment = SecretTriagePolicy
                .decideWithoutLlm(evidence().knownExample().pem(PemType.PUBLIC_KEY).variant(Variant.LIVE).build())
                .orElseThrow();

        assertEquals(new SecretAssessment(MOCK_OR_PLACEHOLDER, 1.0,
                "The value is a published documentation example.", null), assessment);
    }

    @ParameterizedTest
    @EnumSource(value = PemType.class, names = {"PUBLIC_KEY", "CERTIFICATE"})
    void publicKeyIsDecidedWithoutLlm(PemType pemType) {
        SecretAssessment assessment = SecretTriagePolicy.decideWithoutLlm(evidence().pem(pemType).build())
                .orElseThrow();

        assertEquals(new SecretAssessment(PUBLIC_KEY_MATERIAL, 1.0,
                "The value is public key material and is meant to be shared.", null), assessment);
    }

    @Test
    void sshPublicKeyIsDecidedWithoutLlm() {
        assertEquals(PUBLIC_KEY_MATERIAL, SecretTriagePolicy.decideWithoutLlm(evidence().sshPublicKey().build())
                .orElseThrow().classification());
    }

    @ParameterizedTest
    @EnumSource(value = PemType.class, names = {"PRIVATE_KEY", "ENCRYPTED_PRIVATE_KEY", "NONE"})
    void privateKeyIsNotDecidedWithoutLlm(PemType pemType) {
        assertEquals(Optional.empty(), SecretTriagePolicy.decideWithoutLlm(evidence().pem(pemType).build()));
    }

    @Test
    void sshPublicKeyNextToAPrivateKeyIsNotDecidedWithoutLlm() {
        assertEquals(Optional.empty(), SecretTriagePolicy
                .decideWithoutLlm(evidence().pem(PemType.PRIVATE_KEY).sshPublicKey().build()));
    }

    @Test
    void publicKeyHeaderNextToALiveFormatValueIsNotDecidedWithoutLlm() {
        assertEquals(Optional.empty(), SecretTriagePolicy
                .decideWithoutLlm(evidence().pem(PemType.PUBLIC_KEY).variant(Variant.LIVE).build()));
    }

    // Rule 1: a live provider format

    @ParameterizedTest
    @ValueSource(strings = {"TEST_CREDENTIAL", "MOCK_OR_PLACEHOLDER", "NOT_A_SECRET", "PUBLIC_VALUE", "UNCERTAIN"})
    void liveFormatOverridesTheModel(String classification) {
        SecretAssessment assessment = SecretTriagePolicy.conclude(verdict(classification, 0.95), true,
                evidence().variant(Variant.LIVE).build());

        assertEquals(new SecretAssessment(REAL_SECRET, 0.95, "Because. " + LIVE_SENTENCE, "Rotate it."),
                assessment);
    }

    @Test
    void liveValueWithoutPeerAgreementIsStillARealSecret() {
        SecretAssessment assessment = SecretTriagePolicy.conclude(verdict("NOT_A_SECRET", 0.1), false,
                evidence().variant(Variant.LIVE).build());

        assertEquals(REAL_SECRET, assessment.classification());
        assertEquals("Because. " + LIVE_SENTENCE, assessment.reasoning());
    }

    @Test
    void documentedExampleInLiveFormatStaysAMock() {
        SecretAssessment assessment = SecretTriagePolicy.conclude(verdict("MOCK_OR_PLACEHOLDER", 0.95, OTHER_LINE),
                true, evidence().variant(Variant.LIVE).knownExample().build());

        assertEquals(MOCK_OR_PLACEHOLDER, assessment.classification());
        assertEquals("Because.", assessment.reasoning());
    }

    @Test
    void placeholderInLiveFormatStaysAMock() {
        assertEquals(MOCK_OR_PLACEHOLDER, SecretTriagePolicy.conclude(verdict("MOCK_OR_PLACEHOLDER", 0.95), true,
                evidence().variant(Variant.LIVE).placeholder().build()).classification());
    }

    // Rule 2: the second reviewer

    @ParameterizedTest
    @ValueSource(strings = {"TEST_CREDENTIAL", "MOCK_OR_PLACEHOLDER", "NOT_A_SECRET", "PUBLIC_VALUE"})
    void unconfirmedVerdictIsUncertain(String classification) {
        SecretAssessment assessment = SecretTriagePolicy.conclude(verdict(classification, 0.5), false,
                evidence().build());

        assertEquals(new SecretAssessment(UNCERTAIN, 0.5, "Because. " + PEER_SENTENCE, "Rotate it."), assessment);
    }

    @Test
    void confirmedVerdictStands() {
        assertEquals(new SecretAssessment(TEST_CREDENTIAL, 0.8, "Because.", "Rotate it."),
                SecretTriagePolicy.conclude(verdict("TEST_CREDENTIAL", 0.8), true, evidence().build()));
    }

    @Test
    void uncertainVerdictNeedsNoPeerAndNoConfidence() {
        assertEquals("Because.", SecretTriagePolicy.conclude(verdict("UNCERTAIN", 0.1), false, evidence().build())
                .reasoning());
    }

    // Rule 3: confidence

    @ParameterizedTest
    @ValueSource(strings = {"TEST_CREDENTIAL", "MOCK_OR_PLACEHOLDER", "NOT_A_SECRET", "PUBLIC_VALUE"})
    void lowConfidenceIsUncertain(String classification) {
        SecretAssessment assessment = SecretTriagePolicy.conclude(verdict(classification, 0.69), true,
                evidence().build());

        assertEquals(UNCERTAIN, assessment.classification());
        assertEquals("Because. " + CONFIDENCE_SENTENCE, assessment.reasoning());
        assertEquals(0.69, assessment.confidence());
    }

    @Test
    void confidenceAtTheThresholdIsEnough() {
        assertEquals(TEST_CREDENTIAL, SecretTriagePolicy
                .conclude(verdict("TEST_CREDENTIAL", SecretTriagePolicy.MIN_CONFIDENCE), true, evidence().build())
                .classification());
    }

    @Test
    void realSecretNeedsNoPeerAndNoConfidence() {
        assertEquals(new SecretAssessment(REAL_SECRET, 0.3, "Because.", "Rotate it."),
                SecretTriagePolicy.conclude(verdict("REAL_SECRET", 0.3), false, evidence().build()));
    }

    @ParameterizedTest
    @ValueSource(doubles = {85, 1.01, -0.5, Double.NaN, Double.POSITIVE_INFINITY})
    void confidenceOutsideTheScaleCountsAsZero(double confidence) {
        SecretAssessment assessment = SecretTriagePolicy.conclude(verdict("TEST_CREDENTIAL", confidence), true,
                evidence().build());

        assertEquals(UNCERTAIN, assessment.classification());
        assertEquals(0.0, assessment.confidence());
    }

    // Rule 4: public values

    @ParameterizedTest
    @EnumSource(value = PemType.class, names = {"PUBLIC_KEY", "CERTIFICATE"})
    void publicValueWithAPublicPemHeaderIsPublicKeyMaterial(PemType pemType) {
        assertEquals(new SecretAssessment(PUBLIC_KEY_MATERIAL, 0.95, "Because.", "Rotate it."),
                SecretTriagePolicy.conclude(verdict("PUBLIC_VALUE", 0.95), true, evidence().pem(pemType).build()));
    }

    @Test
    void publicValueThatIsAnSshKeyIsPublicKeyMaterial() {
        assertEquals(PUBLIC_KEY_MATERIAL, SecretTriagePolicy
                .conclude(verdict("PUBLIC_VALUE", 0.95), true, evidence().sshPublicKey().build())
                .classification());
    }

    @Test
    void publicValueInAPublicProviderFormatIsAPublicIdentifier() {
        assertEquals(new SecretAssessment(PUBLIC_IDENTIFIER, 0.95, "Because.", "Rotate it."),
                SecretTriagePolicy.conclude(verdict("PUBLIC_VALUE", 0.95), true,
                        evidence().variant(Variant.PUBLIC).build()));
    }

    @Test
    void publicValueWithoutAPublicFormatIsUncertain() {
        SecretAssessment assessment = SecretTriagePolicy.conclude(verdict("PUBLIC_VALUE", 0.95), true,
                evidence().build());

        assertEquals(UNCERTAIN, assessment.classification());
        assertEquals("Because. " + PUBLIC_SENTENCE, assessment.reasoning());
    }

    @ParameterizedTest
    @EnumSource(value = PemType.class, names = {"PRIVATE_KEY", "ENCRYPTED_PRIVATE_KEY"})
    void privateKeyIsNeverPublic(PemType pemType) {
        SecretAssessment assessment = SecretTriagePolicy.conclude(verdict("PUBLIC_VALUE", 0.95), true,
                evidence().pem(pemType).sshPublicKey().variant(Variant.PUBLIC).build());

        assertEquals(UNCERTAIN, assessment.classification());
        assertEquals("Because. " + PUBLIC_SENTENCE, assessment.reasoning());
    }

    @ParameterizedTest
    @ValueSource(strings = {"PUBLIC_KEY_MATERIAL", "PUBLIC_IDENTIFIER"})
    void theModelsOwnPublicClassIsDecidedByTheFormat(String classification) {
        assertEquals(UNCERTAIN, SecretTriagePolicy
                .conclude(verdict(classification, 0.95), true, evidence().build()).classification());
        assertEquals(PUBLIC_IDENTIFIER, SecretTriagePolicy
                .conclude(verdict(classification, 0.95), true, evidence().variant(Variant.PUBLIC).build())
                .classification());
    }

    @ParameterizedTest
    @EnumSource(value = Variant.class, names = {"TEST", "LIVE"})
    void testFormatValueNextToAPublicKeyHeaderIsNotPublic(Variant variant) {
        for (Evidence evidence : List.of(evidence().pem(PemType.PUBLIC_KEY), evidence().sshPublicKey())) {
            // A placeholder keeps rule 1 out of the way of the live format.
            SecretEvidence facts = evidence.variant(variant).placeholder().build();

            assertEquals(Optional.empty(), SecretTriagePolicy.decideWithoutLlm(facts));
            SecretAssessment assessment = SecretTriagePolicy.conclude(verdict("PUBLIC_VALUE", 0.95), true, facts);
            assertEquals(UNCERTAIN, assessment.classification());
            assertEquals("Because. " + PUBLIC_SENTENCE, assessment.reasoning());
        }
    }

    // Rule 4b: a private key is a secret

    @Test
    void privateKeyIsNeverNotASecret() {
        SecretAssessment assessment = SecretTriagePolicy.conclude(verdict("NOT_A_SECRET", 0.95), true,
                evidence().pem(PemType.PRIVATE_KEY).build());

        assertEquals(UNCERTAIN, assessment.classification());
        assertEquals("Because. " + PRIVATE_KEY_SENTENCE, assessment.reasoning());
    }

    @Test
    void encryptedPrivateKeyIsNeverNotASecret() {
        SecretAssessment assessment = SecretTriagePolicy.conclude(verdict("NOT_A_SECRET", 0.95), true,
                evidence().pem(PemType.ENCRYPTED_PRIVATE_KEY).build());

        assertEquals(UNCERTAIN, assessment.classification());
        assertEquals("Because. " + PRIVATE_KEY_SENTENCE, assessment.reasoning());
    }

    @Test
    void otherValuesMayBeNotASecret() {
        assertEquals(NOT_A_SECRET, SecretTriagePolicy
                .conclude(verdict("NOT_A_SECRET", 0.95), true, evidence().pem(PemType.NONE).build())
                .classification());
    }

    // Rule 4c: an unknown value is not dismissed

    @Test
    void mockForAnUnknownValueIsUncertain() {
        assertDismissalRefused("MOCK_OR_PLACEHOLDER");
    }

    @Test
    void notASecretForAnUnknownValueIsUncertain() {
        assertDismissalRefused("NOT_A_SECRET");
    }

    @Test
    void testCredentialForAnUnknownValueIsKept() {
        assertEquals(TEST_CREDENTIAL, SecretTriagePolicy
                .conclude(verdict("TEST_CREDENTIAL", 0.95), true, evidence().unknownValue().build())
                .classification());
    }

    // Rule 5: a mock stays among tests

    @Test
    void mockInConfigWithoutACitationIsUncertainNotATestCredential() {
        assertEquals(UNCERTAIN, SecretTriagePolicy.conclude(verdict("MOCK_OR_PLACEHOLDER", 0.95), true,
                evidence().places(place("app.yml", 4, PathClass.CONFIG)).build()).classification());
    }

    @Test
    void lowConfidenceMockWithoutACitationIsUncertain() {
        assertEquals(UNCERTAIN, SecretTriagePolicy
                .conclude(verdict("MOCK_OR_PLACEHOLDER", 0.5), true, evidence().build()).classification());
    }

    @Test
    void placeWithoutAPathClassCountsAsOutsideTests() {
        assertEquals(UNCERTAIN, SecretTriagePolicy.conclude(verdict("MOCK_OR_PLACEHOLDER", 0.95, OTHER_LINE),
                true, evidence().places(place(SECRET_FILE, 12, null)).build()).classification());
    }

    @Test
    void missingPlacesAndFilesDoNotBreakTheRules() {
        SecretEvidence noPlaces = evidence().noPlaces().build();
        SecretEvidence noFile = evidence().places(place(null, 12, PathClass.TEST)).build();

        for (SecretEvidence facts : List.of(noPlaces, noFile)) {
            assertEquals(MOCK_OR_PLACEHOLDER, SecretTriagePolicy
                    .conclude(verdict("MOCK_OR_PLACEHOLDER", 0.95, SECRET_FILE + ":12"), true, facts)
                    .classification());
        }
    }

    @ParameterizedTest
    @EnumSource(value = PathClass.class, names = {"CI", "CONFIG", "CODE"})
    void mockReportedOutsideTestsIsUncertain(PathClass pathClass) {
        SecretAssessment assessment = SecretTriagePolicy.conclude(verdict("MOCK_OR_PLACEHOLDER", 0.95, OTHER_LINE),
                true, evidence().places(place(SECRET_FILE, 12, PathClass.TEST), place("app.yml", 4, pathClass))
                        .build());

        assertEquals(UNCERTAIN, assessment.classification());
        assertEquals("Because. " + OUTSIDE_SENTENCE, assessment.reasoning());
    }

    @ParameterizedTest
    @EnumSource(value = PathClass.class, names = {"FIXTURE", "MOCK", "TEST", "EXAMPLE", "DOCS"})
    void mockReportedOnlyInTestsExamplesAndDocsStaysAMock(PathClass pathClass) {
        assertEquals(MOCK_OR_PLACEHOLDER, SecretTriagePolicy
                .conclude(verdict("MOCK_OR_PLACEHOLDER", 0.95, OTHER_LINE), true,
                        evidence().places(place(SECRET_FILE, 12, pathClass)).build())
                .classification());
    }

    @Test
    void mockWithAnOccurrenceElsewhereInTheCheckoutIsUncertain() {
        SecretAssessment assessment = SecretTriagePolicy.conclude(verdict("MOCK_OR_PLACEHOLDER", 0.95, OTHER_LINE),
                true, evidence().occurrencesElsewhere(1).build());

        assertEquals(UNCERTAIN, assessment.classification());
        assertEquals("Because. " + OUTSIDE_SENTENCE, assessment.reasoning());
    }

    // Rule 6: a mock needs more than its path

    @Test
    void mockSupportedOnlyByItsPathIsATestCredential() {
        SecretAssessment assessment = SecretTriagePolicy.conclude(verdict("MOCK_OR_PLACEHOLDER", 0.95), true,
                evidence().build());

        assertEquals(new SecretAssessment(TEST_CREDENTIAL, 0.95, "Because. " + PATH_SENTENCE, "Rotate it."),
                assessment);
    }

    @Test
    void valueThatLooksLikeAPlaceholderStaysAMock() {
        assertEquals(MOCK_OR_PLACEHOLDER, SecretTriagePolicy
                .conclude(verdict("MOCK_OR_PLACEHOLDER", 0.95), true, evidence().placeholder().build())
                .classification());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            OTHER_LINE,
            "  `src/test/java/FakeServer.java:3` starts a stub",
            "\"src/test/java/FakeServer.java:3\"",
            "'./src/test/java/FakeServer.java:3'"})
    void citingAnotherPlaceKeepsTheMock(String citation) {
        assertEquals(MOCK_OR_PLACEHOLDER, SecretTriagePolicy
                .conclude(verdict("MOCK_OR_PLACEHOLDER", 0.95, citation), true, evidence().build())
                .classification());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "src/test/java/AppTest.java:12 assigns it",
            "`./src/test/java/AppTest.java:12`",
            "src/test/java/AppTest.java:012"})
    void citingOnlyTheSecretsOwnLineIsNotEnough(String citation) {
        assertEquals(TEST_CREDENTIAL, SecretTriagePolicy
                .conclude(verdict("MOCK_OR_PLACEHOLDER", 0.95, citation), true,
                        evidence().places(place("./" + SECRET_FILE, 12, PathClass.TEST)).build())
                .classification());
    }

    @Test
    void citingAnotherLineOfTheSameFileIsEnough() {
        assertEquals(MOCK_OR_PLACEHOLDER, SecretTriagePolicy
                .conclude(verdict("MOCK_OR_PLACEHOLDER", 0.95, SECRET_FILE + ":13 mocks the client"), true,
                        evidence().build())
                .classification());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "the file is a test",
            "see src/test/java/FakeServer.java:3",
            "src/test/java/FakeServer.java",
            "src/test/java/FakeServer.java:first",
            "src/test/java/FakeServer.java:99999999999999999999",
            "Note: 3 tests use it"})
    void textThatPointsAtNoLineIsNotEnough(String citation) {
        assertEquals(TEST_CREDENTIAL, SecretTriagePolicy
                .conclude(verdict("MOCK_OR_PLACEHOLDER", 0.95, citation), true, evidence().build())
                .classification());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "AppTest.java:12",
            "/tmp/checkout/src/test/java/AppTest.java:12",
            "/src/test/java/AppTest.java:12",
            "**src/test/java/AppTest.java:12**",
            "``src/test/java/AppTest.java:12``",
            "[src/test/java/AppTest.java:12]",
            "(src/test/java/AppTest.java:12)",
            "- src/test/java/AppTest.java:12",
            "././src/test/java/AppTest.java:12",
            ".//src/test/java/AppTest.java:12",
            "src//test/java/AppTest.java:12",
            "\u200Bsrc/test/java/AppTest.java:12",
            "\u00A0src/test/java/AppTest.java:12",
            "`src/test/java/AppTest.java`:12",
            "**AppTest.java**:12",
            "src/test/java/AppTest.java\u200B:12",
            "src/test/java/AppTest.java:10-14",
            "src/test/java/AppTest.java:12-12",
            "src/test/java/AppTest.java:10\u201014",
            "src/test/java/AppTest.java:10\u201114",
            "src/test/java/AppTest.java:10\u201214",
            "src/test/java/AppTest.java:10\u201314",
            "src/test/java/AppTest.java:10\u201414",
            "src/test/java/AppTest.java:10\u221214",
            "src/test/java/AppTest.java:10 \u2013 14",
            "src/test/java/AppTest.java:10 - 14",
            "src/test/java/AppTest.java:10..14",
            "src/test/java/AppTest.java:10 to 14",
            "src\\test\\java\\AppTest.java:12",
            "src/test/java/AppTest.java:12:5",
            "src/test/java/AppTest.java:10, 12",
            "src/test/java/AppTest.java:10; 12",
            "src/test/java/AppTest.java:10 and 14",
            "src/test/java/AppTest.java:10-L14",
            "src/test/java/AppTest.java:L10-L14",
            "src/test/java/AppTest.java:10#L14",
            "src/test/java/AppTest.java:10:1-14:2",
            "src/test/java/AppTest.java:14-10",
            "src/test/java/AppTest.java:20:5"})
    void ownLineInAnotherSpellingIsNotEnough(String citation) {
        assertEquals(TEST_CREDENTIAL, SecretTriagePolicy
                .conclude(verdict("MOCK_OR_PLACEHOLDER", 0.95, citation), true, evidence().build())
                .classification());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "src/test/java/AppTest.java:0",
            "localhost:8080",
            "10:45 build",
            "sha256:9f86d0",
            "password:123456",
            "src/test/java/:3",
            "src/test/java/FakeServer.java:3-99999999999999999999"})
    void textThatIsNotAFileLineIsNotACitation(String citation) {
        assertEquals(TEST_CREDENTIAL, SecretTriagePolicy
                .conclude(verdict("MOCK_OR_PLACEHOLDER", 0.95, citation), true, evidence().build())
                .classification());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "src/test/java/AppTest.java:20-30",
            "src/test/java/AppTest.java:13",
            "src/test/java/AppTest.java:30, 40"})
    void linesAwayFromTheSecretAreAnotherPlace(String citation) {
        assertEquals(MOCK_OR_PLACEHOLDER, SecretTriagePolicy
                .conclude(verdict("MOCK_OR_PLACEHOLDER", 0.95, citation), true, evidence().build())
                .classification());
    }

    @Test
    void rangeThatDoesNotCoverTheSecretsLineIsEnough() {
        assertEquals(MOCK_OR_PLACEHOLDER, SecretTriagePolicy
                .conclude(verdict("MOCK_OR_PLACEHOLDER", 0.95, "src/test/java/AppTest.java:20-30"), true,
                        evidence().build())
                .classification());
    }

    @Test
    void citationOfReadsPathAndLines() {
        assertEquals(Optional.of(new Citation("src/test/java/AppTest.java", 12, 12)),
                SecretTriagePolicy.citationOf("  `./src/test//java/AppTest.java:12` assigns it"));
        assertEquals(Optional.of(new Citation("AppTest.java", 10, 14)),
                SecretTriagePolicy.citationOf("**AppTest.java**:10-14"));
        assertEquals(Optional.of(new Citation("src/test/java/AppTest.java", 10, 14)),
                SecretTriagePolicy.citationOf("src\\test\\java\\AppTest.java:10\u201314"));
        assertEquals(Optional.of(new Citation("a/b.java", 10, 14)),
                SecretTriagePolicy.citationOf("a/b.java:10, 14 \u2014 note"));
        assertEquals(Optional.of(new Citation("a/b.java", 7, 7)),
                SecretTriagePolicy.citationOf("a/b.java:7 retries 3 times"));
        assertEquals(Optional.of(new Citation("a/b.java", 7, 7)),
                SecretTriagePolicy.citationOf("a/b.java:7 today, 3 times"));
        assertEquals(Optional.empty(), SecretTriagePolicy.citationOf("a/b.java:7, 0"));
        assertEquals(Optional.of(new Citation("a/b.java", 1, 2)),
                SecretTriagePolicy.citationOf("a/b.java:1" + " to 2 and 1".repeat(20_000)));
        assertEquals(Optional.of(new Citation("ci/Dockerfile", 3, 3)),
                SecretTriagePolicy.citationOf("ci/Dockerfile:3"));
        assertEquals(Optional.empty(), SecretTriagePolicy.citationOf("Dockerfile:3"));
        assertEquals(Optional.empty(), SecretTriagePolicy.citationOf("see AppTest.java:12"));
        assertEquals(Optional.empty(), SecretTriagePolicy.citationOf(""));
        assertEquals(Optional.empty(), SecretTriagePolicy.citationOf(null));
    }

    // Reading the verdict

    @Test
    void classificationIsReadCaseInsensitively() {
        assertEquals(TEST_CREDENTIAL, SecretTriagePolicy
                .conclude(verdict(" test_credential ", 0.8), true, evidence().build()).classification());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   ", "PROBABLY_FINE"})
    void unknownClassificationIsUncertain(String classification) {
        assertEquals(UNCERTAIN, SecretTriagePolicy
                .conclude(verdict(classification, 0.95), true, evidence().build()).classification());
    }

    @Test
    void missingPartsOfAVerdictAreTolerated() {
        SecretAssessment assessment = SecretTriagePolicy.conclude(
                new Verdict("MOCK_OR_PLACEHOLDER", 0.95, null, null, null), true, evidence().build());

        assertEquals(TEST_CREDENTIAL, assessment.classification());
        assertEquals(PATH_SENTENCE, assessment.reasoning());
        assertNull(assessment.recommendation());
    }

    @Test
    void nullEvidenceEntriesAreSkipped() {
        Verdict verdict = new Verdict("MOCK_OR_PLACEHOLDER", 0.95, Arrays.asList(null, OTHER_LINE),
                "Because.", null);

        assertEquals(MOCK_OR_PLACEHOLDER, SecretTriagePolicy.conclude(verdict, true, evidence().build())
                .classification());
    }

    private static void assertDismissalRefused(String classification) {
        SecretAssessment assessment = SecretTriagePolicy.conclude(verdict(classification, 0.95), true,
                evidence().unknownValue().build());

        assertEquals(UNCERTAIN, assessment.classification());
        assertEquals("Because. " + UNKNOWN_VALUE_SENTENCE, assessment.reasoning());
    }

    private static Verdict verdict(String classification, double confidence, String... citations) {
        return new Verdict(classification, confidence, List.of(citations), "Because.", "Rotate it.");
    }

    private static Place place(String file, int line, PathClass pathClass) {
        return new Place(file, line, "abc123", "2026-01-01", pathClass, null, "token", false);
    }

    private static Evidence evidence() {
        return new Evidence();
    }

    /** A random-looking value of no known format, reported once in a test. */
    private static final class Evidence {
        private boolean placeholder;
        private boolean knownExample;
        private Variant variant = Variant.NONE;
        private PemType pemType = PemType.NONE;
        private boolean sshPublicKey;
        private List<Place> places = List.of(place(SECRET_FILE, 12, PathClass.TEST));
        private int occurrencesElsewhere;
        private int length = 40;
        private double entropy = 4.5;

        /** What the builder of the evidence reports when the scanner gave no value. */
        Evidence unknownValue() {
            length = 0;
            entropy = 0;
            return this;
        }

        Evidence noPlaces() {
            places = null;
            return this;
        }

        Evidence placeholder() {
            placeholder = true;
            return this;
        }

        Evidence knownExample() {
            knownExample = true;
            return this;
        }

        Evidence variant(Variant value) {
            variant = value;
            return this;
        }

        Evidence pem(PemType value) {
            pemType = value;
            return this;
        }

        Evidence sshPublicKey() {
            sshPublicKey = true;
            return this;
        }

        Evidence places(Place... values) {
            places = List.of(values);
            return this;
        }

        Evidence occurrencesElsewhere(int value) {
            occurrencesElsewhere = value;
            return this;
        }

        SecretEvidence build() {
            return new SecretEvidence(length, entropy, "other", placeholder, knownExample, null, variant, pemType,
                    sshPublicKey, null, places, 1, occurrencesElsewhere, List.of(), true);
        }
    }
}
