package io.mixeway.mixewayflowapi.domain.finding;

import io.mixeway.mixewayflowapi.db.entity.Finding;

import java.util.Arrays;

import static io.mixeway.mixewayflowapi.db.entity.Finding.AiVerificationGrade.FALSE_POSITIVE;
import static io.mixeway.mixewayflowapi.db.entity.Finding.AiVerificationGrade.TRUE_POSITIVE;
import static io.mixeway.mixewayflowapi.db.entity.Finding.Severity.HIGH;
import static io.mixeway.mixewayflowapi.db.entity.Finding.Severity.INFO;
import static io.mixeway.mixewayflowapi.db.entity.Finding.Severity.LOW;

/**
 * What an AI assessment can find a flagged value to be. The class alone decides the grade and the severity, so an
 * assessment copied to another row has the same effects there.
 */
public enum SecretClassification {
    REAL_SECRET(TRUE_POSITIVE, null, "real secret"),
    TEST_CREDENTIAL(TRUE_POSITIVE, HIGH, "test credential"),
    PUBLIC_KEY_MATERIAL(TRUE_POSITIVE, INFO, "public key material"),
    PUBLIC_IDENTIFIER(TRUE_POSITIVE, LOW, "public identifier"),
    MOCK_OR_PLACEHOLDER(FALSE_POSITIVE, null, "mock or placeholder"),
    NOT_A_SECRET(FALSE_POSITIVE, null, "not a secret"),
    UNCERTAIN(Finding.AiVerificationGrade.UNCERTAIN, null, "uncertain");

    private final Finding.AiVerificationGrade grade;
    private final Finding.Severity severity;
    private final String label;

    SecretClassification(Finding.AiVerificationGrade grade, Finding.Severity severity, String label) {
        this.grade = grade;
        this.severity = severity;
        this.label = label;
    }

    public Finding.AiVerificationGrade grade() {
        return grade;
    }

    /** The severity a finding of this class is held at; null leaves the scanner's one. */
    public Finding.Severity severity() {
        return severity;
    }

    public String label() {
        return label;
    }

    /** The class stored on a finding; null when there is none or the name is not known. */
    public static SecretClassification ofStored(String name) {
        return Arrays.stream(values())
                .filter(classification -> classification.name().equals(name))
                .findFirst()
                .orElse(null);
    }
}
