package io.mixeway.mixewayflowapi.domain.finding;

/** The AI's assessment of one secret value. */
public record SecretAssessment(SecretClassification classification, double confidence,
                               String reasoning, String recommendation) {
}
