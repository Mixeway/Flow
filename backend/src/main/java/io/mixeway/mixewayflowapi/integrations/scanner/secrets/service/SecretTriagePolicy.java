package io.mixeway.mixewayflowapi.integrations.scanner.secrets.service;

import io.mixeway.mixewayflowapi.domain.finding.SecretAssessment;
import io.mixeway.mixewayflowapi.domain.finding.SecretClassification;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.service.SecretEvidence.PathClass;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.service.SecretEvidence.PemType;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.service.SecretEvidence.Variant;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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

    /** What a verdict can claim. Which kind of public value it is, the format decides and not the model. */
    private enum Claim {
        REAL_SECRET, TEST_CREDENTIAL, MOCK_OR_PLACEHOLDER, NOT_A_SECRET, PUBLIC_VALUE, UNCERTAIN
    }

    /** The class a rule puts in place of the claim, and what it adds to the reasoning; the sentence may be null. */
    private record Ruling(SecretClassification classification, String sentence) {}

    /** The start of an evidence entry that points at a line: {@code path:line}. */
    private static final Pattern CITATION = Pattern.compile("([^\\s:]+):(\\d{1,9})(?!\\d)");

    private SecretTriagePolicy() {
    }

    /** The assessment of a value whose nature is certain without asking the model. */
    public static Optional<SecretAssessment> decideWithoutLlm(SecretEvidence evidence) {
        if (evidence.knownExample()) {
            return certain(SecretClassification.MOCK_OR_PLACEHOLDER,
                    "The value is a published documentation example.");
        }
        // A public header written next to a live key must not dismiss the key.
        if (evidence.variant() != Variant.LIVE && isPublicKeyMaterial(evidence)) {
            return certain(SecretClassification.PUBLIC_KEY_MATERIAL,
                    "The value is public key material and is meant to be shared.");
        }
        return Optional.empty();
    }

    /**
     * The assessment that follows from the model's verdict. The rules run in order and the first one that changes
     * the claimed class ends the evaluation.
     */
    public static SecretAssessment conclude(Verdict verdict, boolean peerAgreed, SecretEvidence evidence) {
        Claim claim = claimOf(verdict.classification());
        double confidence = confidenceOf(verdict.confidence());

        Optional<Ruling> ruling = liveProviderFormat(claim, evidence)
                .or(() -> unconfirmedByThePeer(claim, peerAgreed))
                .or(() -> lowConfidence(claim, confidence))
                .or(() -> unprovenPublicValue(claim, evidence))
                .or(() -> dismissedPrivateKey(claim, evidence))
                .or(() -> mockUsedOutsideTests(claim, evidence))
                .or(() -> mockSupportedOnlyByItsPath(claim, verdict.evidence(), evidence));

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
        return claim == Claim.NOT_A_SECRET && evidence.pemType() == PemType.PRIVATE_KEY
                ? ruling(SecretClassification.UNCERTAIN, "A private key cannot be assessed as not a secret.")
                : Optional.empty();
    }

    /** Rule 5: a value that production files hold too is not only a mock. */
    private static Optional<Ruling> mockUsedOutsideTests(Claim claim, SecretEvidence evidence) {
        if (claim != Claim.MOCK_OR_PLACEHOLDER) {
            return Optional.empty();
        }
        boolean outside = evidence.occurrencesElsewhere() > 0 || evidence.places().stream()
                .map(SecretEvidence.Place::pathClass)
                .anyMatch(path -> path == PathClass.CI || path == PathClass.CONFIG || path == PathClass.CODE);
        return outside
                ? ruling(SecretClassification.UNCERTAIN,
                        "The value also appears outside tests, examples and documentation.")
                : Optional.empty();
    }

    /** Rule 6: anyone can put a real key in a test directory, so the path alone does not dismiss it. */
    private static Optional<Ruling> mockSupportedOnlyByItsPath(Claim claim, List<String> citations,
                                                              SecretEvidence evidence) {
        if (claim != Claim.MOCK_OR_PLACEHOLDER || evidence.looksLikeAPlaceholder()
                || citesAnotherLine(citations, evidence)) {
            return Optional.empty();
        }
        return ruling(SecretClassification.TEST_CREDENTIAL,
                "Only the path suggests a mock; treated as a test credential.");
    }

    /** Whether an entry starts with a {@code path:line} that is not one of the secret's own places. */
    private static boolean citesAnotherLine(List<String> citations, SecretEvidence evidence) {
        if (citations == null) {
            return false;
        }
        return citations.stream()
                .filter(Objects::nonNull)
                .map(String::strip)
                .map(entry -> entry.startsWith("`") || entry.startsWith("\"") || entry.startsWith("'")
                        ? entry.substring(1) : entry)
                .anyMatch(entry -> {
                    Matcher citation = CITATION.matcher(withoutDotSlash(entry));
                    if (!citation.lookingAt()) {
                        return false;
                    }
                    String file = citation.group(1);
                    int line = Integer.parseInt(citation.group(2));
                    return evidence.places().stream()
                            .noneMatch(place -> place.line() == line && withoutDotSlash(place.file()).equals(file));
                });
    }

    private static String withoutDotSlash(String path) {
        return path.startsWith("./") ? path.substring(2) : path;
    }

    /** A public PEM header or an SSH public key, with no private key beside it. */
    private static boolean isPublicKeyMaterial(SecretEvidence evidence) {
        return !isPrivateKey(evidence)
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
