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
    private static final String OTHER_FILE = "src/test/java/FakeServer.java";
    private static final Citation ELSEWHERE = new Citation(OTHER_FILE, 3, 3);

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
        SecretAssessment assessment = conclude(verdict(classification, 0.95), true,
                evidence().variant(Variant.LIVE).build());

        assertEquals(new SecretAssessment(REAL_SECRET, 0.95, "Because. " + LIVE_SENTENCE, "Rotate it."),
                assessment);
    }

    @Test
    void liveValueWithoutPeerAgreementIsStillARealSecret() {
        SecretAssessment assessment = conclude(verdict("NOT_A_SECRET", 0.1), false,
                evidence().variant(Variant.LIVE).build());

        assertEquals(REAL_SECRET, assessment.classification());
        assertEquals("Because. " + LIVE_SENTENCE, assessment.reasoning());
    }

    @Test
    void documentedExampleInLiveFormatStaysAMock() {
        SecretAssessment assessment = concludeCiting(verdict("MOCK_OR_PLACEHOLDER", 0.95), true,
                evidence().variant(Variant.LIVE).knownExample().build(), ELSEWHERE);

        assertEquals(MOCK_OR_PLACEHOLDER, assessment.classification());
        assertEquals("Because.", assessment.reasoning());
    }

    @Test
    void placeholderInLiveFormatStaysAMock() {
        assertEquals(MOCK_OR_PLACEHOLDER, conclude(verdict("MOCK_OR_PLACEHOLDER", 0.95), true,
                evidence().variant(Variant.LIVE).placeholder().build()).classification());
    }

    // Rule 2: the second reviewer

    @ParameterizedTest
    @ValueSource(strings = {"TEST_CREDENTIAL", "MOCK_OR_PLACEHOLDER", "NOT_A_SECRET", "PUBLIC_VALUE"})
    void unconfirmedVerdictIsUncertain(String classification) {
        SecretAssessment assessment = conclude(verdict(classification, 0.5), false,
                evidence().build());

        assertEquals(new SecretAssessment(UNCERTAIN, 0.5, "Because. " + PEER_SENTENCE, "Rotate it."), assessment);
    }

    @Test
    void confirmedVerdictStands() {
        assertEquals(new SecretAssessment(TEST_CREDENTIAL, 0.8, "Because.", "Rotate it."),
                conclude(verdict("TEST_CREDENTIAL", 0.8), true, evidence().build()));
    }

    @Test
    void uncertainVerdictNeedsNoPeerAndNoConfidence() {
        assertEquals("Because.", conclude(verdict("UNCERTAIN", 0.1), false, evidence().build())
                .reasoning());
    }

    // Rule 3: confidence

    @ParameterizedTest
    @ValueSource(strings = {"TEST_CREDENTIAL", "MOCK_OR_PLACEHOLDER", "NOT_A_SECRET", "PUBLIC_VALUE"})
    void lowConfidenceIsUncertain(String classification) {
        SecretAssessment assessment = conclude(verdict(classification, 0.69), true,
                evidence().build());

        assertEquals(UNCERTAIN, assessment.classification());
        assertEquals("Because. " + CONFIDENCE_SENTENCE, assessment.reasoning());
        assertEquals(0.69, assessment.confidence());
    }

    @Test
    void confidenceAtTheThresholdIsEnough() {
        assertEquals(TEST_CREDENTIAL, conclude(
                verdict("TEST_CREDENTIAL", SecretTriagePolicy.MIN_CONFIDENCE), true, evidence().build())
                .classification());
    }

    @Test
    void realSecretNeedsNoPeerAndNoConfidence() {
        assertEquals(new SecretAssessment(REAL_SECRET, 0.3, "Because.", "Rotate it."),
                conclude(verdict("REAL_SECRET", 0.3), false, evidence().build()));
    }

    @ParameterizedTest
    @ValueSource(doubles = {85, 1.01, -0.5, Double.NaN, Double.POSITIVE_INFINITY})
    void confidenceOutsideTheScaleCountsAsZero(double confidence) {
        SecretAssessment assessment = conclude(verdict("TEST_CREDENTIAL", confidence), true,
                evidence().build());

        assertEquals(UNCERTAIN, assessment.classification());
        assertEquals(0.0, assessment.confidence());
    }

    // Rule 4: public values

    @ParameterizedTest
    @EnumSource(value = PemType.class, names = {"PUBLIC_KEY", "CERTIFICATE"})
    void publicValueWithAPublicPemHeaderIsPublicKeyMaterial(PemType pemType) {
        assertEquals(new SecretAssessment(PUBLIC_KEY_MATERIAL, 0.95, "Because.", "Rotate it."),
                conclude(verdict("PUBLIC_VALUE", 0.95), true, evidence().pem(pemType).build()));
    }

    @Test
    void publicValueThatIsAnSshKeyIsPublicKeyMaterial() {
        assertEquals(PUBLIC_KEY_MATERIAL, conclude(
                verdict("PUBLIC_VALUE", 0.95), true, evidence().sshPublicKey().build())
                .classification());
    }

    @Test
    void publicValueInAPublicProviderFormatIsAPublicIdentifier() {
        assertEquals(new SecretAssessment(PUBLIC_IDENTIFIER, 0.95, "Because.", "Rotate it."),
                conclude(verdict("PUBLIC_VALUE", 0.95), true,
                        evidence().variant(Variant.PUBLIC).build()));
    }

    @Test
    void publicValueWithoutAPublicFormatIsUncertain() {
        SecretAssessment assessment = conclude(verdict("PUBLIC_VALUE", 0.95), true,
                evidence().build());

        assertEquals(UNCERTAIN, assessment.classification());
        assertEquals("Because. " + PUBLIC_SENTENCE, assessment.reasoning());
    }

    @ParameterizedTest
    @EnumSource(value = PemType.class, names = {"PRIVATE_KEY", "ENCRYPTED_PRIVATE_KEY"})
    void privateKeyIsNeverPublic(PemType pemType) {
        SecretAssessment assessment = conclude(verdict("PUBLIC_VALUE", 0.95), true,
                evidence().pem(pemType).sshPublicKey().variant(Variant.PUBLIC).build());

        assertEquals(UNCERTAIN, assessment.classification());
        assertEquals("Because. " + PUBLIC_SENTENCE, assessment.reasoning());
    }

    @ParameterizedTest
    @ValueSource(strings = {"PUBLIC_KEY_MATERIAL", "PUBLIC_IDENTIFIER"})
    void theModelsOwnPublicClassIsDecidedByTheFormat(String classification) {
        assertEquals(UNCERTAIN, conclude(verdict(classification, 0.95), true, evidence().build()).classification());
        assertEquals(PUBLIC_IDENTIFIER, conclude(
                verdict(classification, 0.95), true, evidence().variant(Variant.PUBLIC).build())
                .classification());
    }

    @ParameterizedTest
    @EnumSource(value = Variant.class, names = {"TEST", "LIVE"})
    void testFormatValueNextToAPublicKeyHeaderIsNotPublic(Variant variant) {
        for (Evidence evidence : List.of(evidence().pem(PemType.PUBLIC_KEY), evidence().sshPublicKey())) {
            // A placeholder keeps rule 1 out of the way of the live format.
            SecretEvidence facts = evidence.variant(variant).placeholder().build();

            assertEquals(Optional.empty(), SecretTriagePolicy.decideWithoutLlm(facts));
            SecretAssessment assessment = conclude(verdict("PUBLIC_VALUE", 0.95), true, facts);
            assertEquals(UNCERTAIN, assessment.classification());
            assertEquals("Because. " + PUBLIC_SENTENCE, assessment.reasoning());
        }
    }

    // Rule 4b: a private key is a secret

    @Test
    void privateKeyIsNeverNotASecret() {
        SecretAssessment assessment = conclude(verdict("NOT_A_SECRET", 0.95), true,
                evidence().pem(PemType.PRIVATE_KEY).build());

        assertEquals(UNCERTAIN, assessment.classification());
        assertEquals("Because. " + PRIVATE_KEY_SENTENCE, assessment.reasoning());
    }

    @Test
    void encryptedPrivateKeyIsNeverNotASecret() {
        SecretAssessment assessment = conclude(verdict("NOT_A_SECRET", 0.95), true,
                evidence().pem(PemType.ENCRYPTED_PRIVATE_KEY).build());

        assertEquals(UNCERTAIN, assessment.classification());
        assertEquals("Because. " + PRIVATE_KEY_SENTENCE, assessment.reasoning());
    }

    @Test
    void otherValuesMayBeNotASecret() {
        assertEquals(NOT_A_SECRET, conclude(verdict("NOT_A_SECRET", 0.95), true, evidence().pem(PemType.NONE).build())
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
        assertEquals(TEST_CREDENTIAL, conclude(
                verdict("TEST_CREDENTIAL", 0.95), true, evidence().unknownValue().build())
                .classification());
    }

    // Rule 5: a mock stays among tests

    @Test
    void mockInConfigWithoutACitationIsUncertainNotATestCredential() {
        assertEquals(UNCERTAIN, conclude(verdict("MOCK_OR_PLACEHOLDER", 0.95), true,
                evidence().places(place("app.yml", 4, PathClass.CONFIG)).build()).classification());
    }

    @Test
    void lowConfidenceMockWithoutACitationIsUncertain() {
        assertEquals(UNCERTAIN, conclude(verdict("MOCK_OR_PLACEHOLDER", 0.5), true, evidence().build())
                .classification());
    }

    @Test
    void placeWithoutAPathClassCountsAsOutsideTests() {
        assertEquals(UNCERTAIN, concludeCiting(verdict("MOCK_OR_PLACEHOLDER", 0.95), true,
                evidence().places(place(SECRET_FILE, 12, null)).build(), ELSEWHERE).classification());
    }

    @Test
    void missingPlacesAndFilesDoNotBreakTheRules() {
        SecretEvidence noPlaces = evidence().noPlaces().build();
        SecretEvidence noFile = evidence().places(place(null, 12, PathClass.TEST)).build();

        for (SecretEvidence facts : List.of(noPlaces, noFile)) {
            assertEquals(MOCK_OR_PLACEHOLDER, SecretTriagePolicy
                    .conclude(verdict("MOCK_OR_PLACEHOLDER", 0.95), true, facts,
                            List.of(new Citation(SECRET_FILE, 12, 12)))
                    .classification());
        }
    }

    @ParameterizedTest
    @EnumSource(value = PathClass.class, names = {"CI", "CONFIG", "CODE"})
    void mockReportedOutsideTestsIsUncertain(PathClass pathClass) {
        SecretAssessment assessment = concludeCiting(verdict("MOCK_OR_PLACEHOLDER", 0.95), true, 
                evidence().places(place(SECRET_FILE, 12, PathClass.TEST), place("app.yml", 4, pathClass))
                        .build(), ELSEWHERE);

        assertEquals(UNCERTAIN, assessment.classification());
        assertEquals("Because. " + OUTSIDE_SENTENCE, assessment.reasoning());
    }

    @ParameterizedTest
    @EnumSource(value = PathClass.class, names = {"FIXTURE", "MOCK", "TEST", "EXAMPLE", "DOCS"})
    void mockReportedOnlyInTestsExamplesAndDocsStaysAMock(PathClass pathClass) {
        assertEquals(MOCK_OR_PLACEHOLDER, concludeCiting(verdict("MOCK_OR_PLACEHOLDER", 0.95), true,
                        evidence().places(place(SECRET_FILE, 12, pathClass)).build(), ELSEWHERE)
                .classification());
    }

    @Test
    void mockWithAnOccurrenceElsewhereInTheCheckoutIsUncertain() {
        SecretAssessment assessment = concludeCiting(verdict("MOCK_OR_PLACEHOLDER", 0.95), true,
                evidence().occurrencesElsewhere(1).build(), ELSEWHERE);

        assertEquals(UNCERTAIN, assessment.classification());
        assertEquals("Because. " + OUTSIDE_SENTENCE, assessment.reasoning());
    }

    // Rule 6: a mock needs more than its path

    @Test
    void mockSupportedOnlyByItsPathIsATestCredential() {
        SecretAssessment assessment = conclude(verdict("MOCK_OR_PLACEHOLDER", 0.95), true,
                evidence().build());

        assertEquals(new SecretAssessment(TEST_CREDENTIAL, 0.95, "Because. " + PATH_SENTENCE, "Rotate it."),
                assessment);
    }

    @Test
    void valueThatLooksLikeAPlaceholderStaysAMock() {
        assertEquals(MOCK_OR_PLACEHOLDER, conclude(
                verdict("MOCK_OR_PLACEHOLDER", 0.95), true, evidence().placeholder().build())
                .classification());
    }

    @Test
    void citingOnlyTheSecretsOwnLineIsNotEnough() {
        SecretEvidence facts = evidence().places(place("./" + SECRET_FILE, 12, PathClass.TEST)).build();

        for (Citation own : List.of(new Citation(SECRET_FILE, 12, 12), new Citation(SECRET_FILE, 10, 14))) {
            assertEquals(TEST_CREDENTIAL, concludeCiting(verdict("MOCK_OR_PLACEHOLDER", 0.95), true, facts, own)
                    .classification());
        }
    }

    @Test
    void placeWrittenWithBackSlashesIsStillTheSecretsOwn() {
        SecretEvidence facts = evidence()
                .places(place(".\\src\\test\\java\\AppTest.java", 12, PathClass.TEST)).build();

        assertEquals(TEST_CREDENTIAL, concludeCiting(verdict("MOCK_OR_PLACEHOLDER", 0.95), true, facts,
                new Citation(SECRET_FILE, 12, 12)).classification());
    }

    @Test
    void citingAnotherLineOfTheSameFileIsEnough() {
        for (Citation other : List.of(new Citation(SECRET_FILE, 13, 13), new Citation(SECRET_FILE, 20, 30))) {
            assertEquals(MOCK_OR_PLACEHOLDER, concludeCiting(verdict("MOCK_OR_PLACEHOLDER", 0.95), true,
                    evidence().build(), other).classification());
        }
    }

    @Test
    void citingAnotherFileIsEnough() {
        assertEquals(MOCK_OR_PLACEHOLDER, concludeCiting(verdict("MOCK_OR_PLACEHOLDER", 0.95), true,
                evidence().build(), new Citation(OTHER_FILE, 12, 12)).classification());
    }

    @Test
    void sameFileNameAtTheSecretsLineIsItsOwn() {
        SecretEvidence facts = evidence().places(place("tests/unit/conftest.py", 12, PathClass.TEST)).build();

        assertEquals(TEST_CREDENTIAL, concludeCiting(verdict("MOCK_OR_PLACEHOLDER", 0.95), true, facts,
                new Citation("conftest.py", 12, 12)).classification());
    }

    @Test
    void sameFileNameAtAnotherLineIsAnotherPlace() {
        SecretEvidence facts = evidence().places(place("tests/unit/conftest.py", 12, PathClass.TEST)).build();

        assertEquals(MOCK_OR_PLACEHOLDER, concludeCiting(verdict("MOCK_OR_PLACEHOLDER", 0.95), true, facts,
                new Citation("conftest.py", 30, 30)).classification());
    }

    @Test
    void noCitationsMeansOnlyThePathSuggestsAMock() {
        for (List<Citation> citations : Arrays.asList(List.<Citation>of(), null,
                Arrays.asList((Citation) null))) {
            assertEquals(TEST_CREDENTIAL, SecretTriagePolicy.conclude(verdict("MOCK_OR_PLACEHOLDER", 0.95), true,
                    evidence().build(), citations).classification());
        }
    }

    @Test
    void theModelsEvidenceTextIsNotReadByAnyRule() {
        Verdict verdict = new Verdict("MOCK_OR_PLACEHOLDER", 0.95, List.of(OTHER_FILE + ":3"), "Because.", null);

        assertEquals(TEST_CREDENTIAL, conclude(verdict, true, evidence().build()).classification());
    }

    @Test
    void rangeThatCoversAnyOfTheSecretsLinesInThatFileIsItsOwn() {
        SecretEvidence facts = evidence()
                .places(place(SECRET_FILE, 12, PathClass.TEST), place(SECRET_FILE, 30, PathClass.TEST)).build();

        assertEquals(TEST_CREDENTIAL, concludeCiting(verdict("MOCK_OR_PLACEHOLDER", 0.95), true, facts,
                new Citation(SECRET_FILE, 25, 35)).classification());
        assertEquals(MOCK_OR_PLACEHOLDER, concludeCiting(verdict("MOCK_OR_PLACEHOLDER", 0.95), true, facts,
                new Citation(SECRET_FILE, 13, 29)).classification());
    }

    // Reading the verdict

    @Test
    void classificationIsReadCaseInsensitively() {
        assertEquals(TEST_CREDENTIAL, conclude(verdict(" test_credential ", 0.8), true, evidence().build())
                .classification());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   ", "PROBABLY_FINE"})
    void unknownClassificationIsUncertain(String classification) {
        assertEquals(UNCERTAIN, conclude(verdict(classification, 0.95), true, evidence().build()).classification());
    }

    @Test
    void missingPartsOfAVerdictAreTolerated() {
        SecretAssessment assessment = conclude(
                new Verdict("MOCK_OR_PLACEHOLDER", 0.95, null, null, null), true, evidence().build());

        assertEquals(TEST_CREDENTIAL, assessment.classification());
        assertEquals(PATH_SENTENCE, assessment.reasoning());
        assertNull(assessment.recommendation());
    }

    private static void assertDismissalRefused(String classification) {
        SecretAssessment assessment = conclude(verdict(classification, 0.95), true,
                evidence().unknownValue().build());

        assertEquals(UNCERTAIN, assessment.classification());
        assertEquals("Because. " + UNKNOWN_VALUE_SENTENCE, assessment.reasoning());
    }

    private static Verdict verdict(String classification, double confidence) {
        return new Verdict(classification, confidence, List.of(), "Because.", "Rotate it.");
    }

    /** The verdict concluded with no cited place. */
    private static SecretAssessment conclude(Verdict verdict, boolean peerAgreed, SecretEvidence evidence) {
        return SecretTriagePolicy.conclude(verdict, peerAgreed, evidence, List.of());
    }

    private static SecretAssessment concludeCiting(Verdict verdict, boolean peerAgreed, SecretEvidence evidence,
                                                   Citation... citations) {
        return SecretTriagePolicy.conclude(verdict, peerAgreed, evidence, List.of(citations));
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
