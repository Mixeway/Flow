package io.mixeway.mixewayflowapi.integrations.scanner.secrets.service;

import java.util.List;

/**
 * The facts about a flagged secret that the application establishes itself, without sending the value anywhere.
 * They are the input of the model that assesses the secret and the ground of the rules it cannot override.
 * No component holds the value or the matched text.
 *
 * @param shape                uuid, hex32, hex40, hex64, jwt, pem, base64 or other
 * @param jwtSummary           null when the value is not a JWT
 * @param places               where the scanner reported the value
 * @param occurrencesInTests   files of the checkout that hold the value and are tests, fixtures, mocks, examples or docs
 * @param occurrencesElsewhere the other files of the checkout that hold the value
 * @param nearbyHosts          hosts and addresses written close to the value in the checkout
 * @param inHead               whether the checkout still has it
 */
public record SecretEvidence(
        int length, double entropy, String shape,
        boolean placeholder, boolean knownExample,
        String provider, Variant variant,
        PemType pemType, boolean sshPublicKey,
        String jwtSummary,
        List<Place> places,
        int occurrencesInTests, int occurrencesElsewhere,
        List<String> nearbyHosts, boolean inHead) {

    /** What a known provider format says the value is for. */
    public enum Variant { LIVE, TEST, PUBLIC, NONE }

    /** What a PEM header says the value holds. */
    public enum PemType { PUBLIC_KEY, CERTIFICATE, PRIVATE_KEY, ENCRYPTED_PRIVATE_KEY, NONE }

    /** What kind of file a path points at. */
    public enum PathClass { FIXTURE, MOCK, TEST, EXAMPLE, DOCS, CI, CONFIG, CODE }

    /** One place the scanner reported. */
    public record Place(String file, int line, String commit, String commitDate, PathClass pathClass,
                        String profile, String variableName, boolean comment) {}

    /** Too plain to pass for a real secret. */
    public boolean looksLikeAPlaceholder() {
        return placeholder || length < 12 || entropy < 3.5;
    }
}
