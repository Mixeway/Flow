package io.mixeway.mixewayflowapi.integrations.scanner.secrets.service;

import io.mixeway.mixewayflowapi.domain.finding.SecretAssessment;
import io.mixeway.mixewayflowapi.domain.finding.SecretClassification;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.service.SecretEvidence.PathClass;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.service.SecretEvidence.PemType;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.service.SecretEvidence.Variant;

import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * The last word on a flagged secret. The model that assesses it reads files the repository's author controls, so
 * its verdict is checked against the local evidence, and every rule may only make the result more cautious.
 */
public final class SecretTriagePolicy {

    /** A verdict less sure than this cannot lower a finding. */
    public static final double MIN_CONFIDENCE = 0.70;

    /** The model's verdict as it answered; the classification is the text of the answer. */
    public record Verdict(String classification, double confidence, List<String> evidence,
                          String reasoning, String recommendation) {}

    /** A cited place, resolved against the checkout: file is the canonical repo-relative path of an existing file. */
    public record Citation(String file, int firstLine, int lastLine) {}

    /** What a verdict can claim. Which kind of public value it is, the format decides and not the model. */
    private enum Claim {
        REAL_SECRET, TEST_CREDENTIAL, MOCK_OR_PLACEHOLDER, NOT_A_SECRET, PUBLIC_VALUE, UNCERTAIN
    }

    /** The class a rule puts in place of the claim, and what it adds to the reasoning; the sentence may be null. */
    private record Ruling(SecretClassification classification, String sentence) {}

    private static final Set<PathClass> HARMLESS_PATHS = EnumSet.of(
            PathClass.FIXTURE, PathClass.MOCK, PathClass.TEST, PathClass.EXAMPLE, PathClass.DOCS);

    private SecretTriagePolicy() {
    }

    /** The assessment of a value whose nature is certain without asking the model. */
    public static Optional<SecretAssessment> decideWithoutLlm(SecretEvidence evidence) {
        if (evidence.knownExample()) {
            return certain(SecretClassification.MOCK_OR_PLACEHOLDER,
                    "The value is a published documentation example.");
        }
        // A public header written next to a test or a live key does not dismiss the key.
        if (isPublicKeyMaterial(evidence)) {
            return certain(SecretClassification.PUBLIC_KEY_MATERIAL,
                    "The value is public key material and is meant to be shared.");
        }
        return Optional.empty();
    }

    /**
     * The assessment that follows from the model's verdict. The rules run in order and the first one that changes
     * the claimed class ends the evaluation. The citations are the verdict's evidence as resolved against the
     * checkout; no rule reads the model's own text of it.
     */
    public static SecretAssessment conclude(Verdict verdict, boolean peerAgreed, SecretEvidence evidence,
                                            List<Citation> citations) {
        Claim claim = claimOf(verdict.classification());
        double confidence = confidenceOf(verdict.confidence());

        Optional<Ruling> ruling = liveProviderFormat(claim, evidence)
                .or(() -> unconfirmedByThePeer(claim, peerAgreed))
                .or(() -> lowConfidence(claim, confidence))
                .or(() -> unprovenPublicValue(claim, evidence))
                .or(() -> dismissedPrivateKey(claim, evidence))
                .or(() -> dismissedUnknownValue(claim, evidence))
                .or(() -> mockUsedOutsideTests(claim, evidence))
                .or(() -> mockSupportedOnlyByItsPath(claim, citations, evidence));

        SecretClassification classification = ruling.map(Ruling::classification)
                // Rule 4 always rules on a public value, so every claim left over is a stored class.
                .orElseGet(() -> SecretClassification.valueOf(claim.name()));
        String reasoning = ruling.map(Ruling::sentence)
                .map(sentence -> append(verdict.reasoning(), sentence))
                .orElse(verdict.reasoning());
        return new SecretAssessment(classification, confidence, reasoning, verdict.recommendation());
    }

    /** Rule 1: nothing the repository says about a live key makes it harmless. */
    private static Optional<Ruling> liveProviderFormat(Claim claim, SecretEvidence evidence) {
        boolean live = evidence.variant() == Variant.LIVE && !evidence.knownExample() && !evidence.placeholder();
        return live && claim != Claim.REAL_SECRET
                ? ruling(SecretClassification.REAL_SECRET,
                        "Kept as a real secret: the value has a live provider format.")
                : Optional.empty();
    }

    /** Rule 2: one model talked into a mild verdict is not enough. */
    private static Optional<Ruling> unconfirmedByThePeer(Claim claim, boolean peerAgreed) {
        return !peerAgreed && claim != Claim.REAL_SECRET && claim != Claim.UNCERTAIN
                ? ruling(SecretClassification.UNCERTAIN, "A second review did not confirm the assessment.")
                : Optional.empty();
    }

    /** Rule 3: a guess must not lower a finding. */
    private static Optional<Ruling> lowConfidence(Claim claim, double confidence) {
        return confidence < MIN_CONFIDENCE && claim != Claim.REAL_SECRET && claim != Claim.UNCERTAIN
                ? ruling(SecretClassification.UNCERTAIN,
                        String.format(Locale.ROOT, "Confidence is below %.2f.", MIN_CONFIDENCE))
                : Optional.empty();
    }

    /** Rule 4: a value is public only when its format says so, never because the text around it does. */
    private static Optional<Ruling> unprovenPublicValue(Claim claim, SecretEvidence evidence) {
        if (claim != Claim.PUBLIC_VALUE) {
            return Optional.empty();
        }
        if (isPublicKeyMaterial(evidence)) {
            return ruling(SecretClassification.PUBLIC_KEY_MATERIAL, null);
        }
        if (evidence.variant() == Variant.PUBLIC && !isPrivateKey(evidence)) {
            return ruling(SecretClassification.PUBLIC_IDENTIFIER, null);
        }
        return ruling(SecretClassification.UNCERTAIN, "Nothing in the value's format shows it is public.");
    }

    /** Rule 4b: a private key cannot be talked out of being a secret. */
    private static Optional<Ruling> dismissedPrivateKey(Claim claim, SecretEvidence evidence) {
        return claim == Claim.NOT_A_SECRET && isPrivateKey(evidence)
                ? ruling(SecretClassification.UNCERTAIN, "A private key cannot be assessed as not a secret.")
                : Optional.empty();
    }

    /** Rule 4c: without the value the checkout could not be searched, so nothing speaks for dismissing it. */
    private static Optional<Ruling> dismissedUnknownValue(Claim claim, SecretEvidence evidence) {
        boolean dismissal = claim == Claim.MOCK_OR_PLACEHOLDER || claim == Claim.NOT_A_SECRET;
        return dismissal && evidence.length() == 0
                ? ruling(SecretClassification.UNCERTAIN,
                        "The value itself is not known, so it is not dismissed automatically.")
                : Optional.empty();
    }

    /** Rule 5: a value that production files hold too is not only a mock. */
    private static Optional<Ruling> mockUsedOutsideTests(Claim claim, SecretEvidence evidence) {
        if (claim != Claim.MOCK_OR_PLACEHOLDER) {
            return Optional.empty();
        }
        boolean outside = evidence.occurrencesElsewhere() > 0 || placesOf(evidence).stream()
                .anyMatch(place -> !HARMLESS_PATHS.contains(place.pathClass()));
        return outside
                ? ruling(SecretClassification.UNCERTAIN,
                        "The value also appears outside tests, examples and documentation.")
                : Optional.empty();
    }

    /** Rule 6: anyone can put a real key in a test directory, so the path alone does not dismiss it. */
    private static Optional<Ruling> mockSupportedOnlyByItsPath(Claim claim, List<Citation> citations,
                                                              SecretEvidence evidence) {
        if (claim != Claim.MOCK_OR_PLACEHOLDER || evidence.looksLikeAPlaceholder()
                || citesAnotherPlace(citations, evidence)) {
            return Optional.empty();
        }
        return ruling(SecretClassification.TEST_CREDENTIAL,
                "Only the path suggests a mock; treated as a test credential.");
    }

    /** Whether a citation points somewhere else than the secret's own places. */
    private static boolean citesAnotherPlace(List<Citation> citations, SecretEvidence evidence) {
        return citations != null && citations.stream()
                .filter(citation -> citation != null && citation.file() != null)
                .anyMatch(citation -> placesOf(evidence).stream().noneMatch(place -> isAt(place, citation)));
    }

    /**
     * Whether the citation may mean this place. The file's name is enough at the place's line: a bare name resolves
     * to a file at the root even when the model meant the secret's own file deeper in the tree.
     */
    private static boolean isAt(SecretEvidence.Place place, Citation citation) {
        return place != null && place.file() != null
                && place.line() >= citation.firstLine() && place.line() <= citation.lastLine()
                && fileName(place.file()).equals(fileName(citation.file()));
    }

    private static String fileName(String path) {
        String slashed = path.replace('\\', '/');
        return slashed.substring(slashed.lastIndexOf('/') + 1);
    }

    private static List<SecretEvidence.Place> placesOf(SecretEvidence evidence) {
        return evidence.places() == null ? List.of() : evidence.places();
    }

    /**
     * A public PEM header or an SSH public key, with no private key beside it and a value whose own format does not
     * say it is a test or a live key.
     */
    private static boolean isPublicKeyMaterial(SecretEvidence evidence) {
        Variant variant = evidence.variant();
        return (variant == null || variant == Variant.NONE || variant == Variant.PUBLIC)
                && !isPrivateKey(evidence)
                && (evidence.pemType() == PemType.PUBLIC_KEY || evidence.pemType() == PemType.CERTIFICATE
                || evidence.sshPublicKey());
    }

    private static boolean isPrivateKey(SecretEvidence evidence) {
        return evidence.pemType() == PemType.PRIVATE_KEY || evidence.pemType() == PemType.ENCRYPTED_PRIVATE_KEY;
    }

    /** A missing or unknown class is uncertain; the model's own public classes are only a claim of being public. */
    private static Claim claimOf(String classification) {
        String name = classification == null ? "" : classification.strip().toUpperCase(Locale.ROOT);
        return switch (name) {
            case "REAL_SECRET" -> Claim.REAL_SECRET;
            case "TEST_CREDENTIAL" -> Claim.TEST_CREDENTIAL;
            case "MOCK_OR_PLACEHOLDER" -> Claim.MOCK_OR_PLACEHOLDER;
            case "NOT_A_SECRET" -> Claim.NOT_A_SECRET;
            case "PUBLIC_VALUE", "PUBLIC_KEY_MATERIAL", "PUBLIC_IDENTIFIER" -> Claim.PUBLIC_VALUE;
            default -> Claim.UNCERTAIN;
        };
    }

    /** A number off the scale says nothing: a model that answers 85 has not passed the threshold. */
    private static double confidenceOf(double confidence) {
        return confidence >= 0.0 && confidence <= 1.0 ? confidence : 0.0;
    }

    private static String append(String reasoning, String sentence) {
        return reasoning == null || reasoning.isEmpty() ? sentence : reasoning + " " + sentence;
    }

    private static Optional<Ruling> ruling(SecretClassification classification, String sentence) {
        return Optional.of(new Ruling(classification, sentence));
    }

    private static Optional<SecretAssessment> certain(SecretClassification classification, String reasoning) {
        return Optional.of(new SecretAssessment(classification, 1.0, reasoning, null));
    }
}
