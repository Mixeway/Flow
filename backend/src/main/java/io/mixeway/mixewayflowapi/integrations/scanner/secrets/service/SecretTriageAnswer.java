package io.mixeway.mixewayflowapi.integrations.scanner.secrets.service;

import com.fasterxml.jackson.databind.JsonNode;
import io.mixeway.mixewayflowapi.integrations.scanner.sast.service.SastReactResponseParser;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.service.SecretTriagePolicy.Verdict;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** One answer of a model that assesses a secret or reviews an assessment, read leniently. */
final class SecretTriageAnswer {

    private static final Set<String> TOOLS = Set.of("search_repo", "read_file", "find_files");

    private final JsonNode node;

    private SecretTriageAnswer(JsonNode node) {
        this.node = node;
    }

    /** The answer; one that is no JSON object asks for nothing and gives no verdict. */
    static SecretTriageAnswer of(String content) {
        return new SecretTriageAnswer(SastReactResponseParser.tryParse(content));
    }

    String action() {
        return text("action").toLowerCase(Locale.ROOT);
    }

    boolean asksForATool() {
        return TOOLS.contains(action());
    }

    /** A verdict names a class; some models leave the action out. */
    boolean isFinal() {
        return !text("classification").isEmpty() && (action().equals("final") || action().isEmpty());
    }

    boolean agrees() {
        return node != null && node.path("agree").asBoolean(false);
    }

    Verdict verdict() {
        return new Verdict(text("classification"), confidence(), evidence(), text("reasoning"), text("recommendation"));
    }

    String text(String field) {
        return node == null ? "" : node.path(field).asText("").strip();
    }

    int number(String field) {
        return node == null ? 0 : node.path(field).asInt(0);
    }

    /** From 0 to 1; percents are scaled. What is no number becomes 0, which no rule takes for certainty. */
    private double confidence() {
        String text = text("confidence");
        double value;
        try {
            value = Double.parseDouble(text.replace("%", "").replace(',', '.').strip());
        } catch (NumberFormatException e) {
            return 0.0;
        }
        boolean percent = text.contains("%") || (value > 1.0 && value <= 100.0);
        return percent ? value / 100.0 : value;
    }

    private List<String> evidence() {
        JsonNode entries = node.path("evidence");
        List<String> texts = new ArrayList<>();
        if (entries.isTextual()) {
            texts.add(entries.asText());
        }
        for (JsonNode entry : entries) {
            if (entry.isTextual()) {
                texts.add(entry.asText());
            }
        }
        return texts;
    }
}
