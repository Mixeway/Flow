package io.mixeway.mixewayflowapi.integrations.scanner.secrets.service;

import io.mixeway.mixewayflowapi.domain.finding.CreateFindingService;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.dto.SecretCandidate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The candidates that carry one secret value, so that the value is assessed once however many places hold it.
 * {@link #toString()} leaves the value out, so that a group can never leak it into a log.
 */
public record SecretGroup(String secret, List<SecretCandidate> candidates) {

    /** One group per value, in order of first appearance; a candidate without a value (null or empty) is its own group. */
    public static List<SecretGroup> of(List<SecretCandidate> candidates) {
        List<SecretGroup> groups = new ArrayList<>();
        Map<String, SecretGroup> byValue = new LinkedHashMap<>();
        for (SecretCandidate candidate : candidates) {
            String value = candidate.secret();
            boolean hasValue = value != null && !value.isEmpty();
            SecretGroup group = hasValue ? byValue.get(value) : null;
            if (group == null) {
                group = new SecretGroup(value, new ArrayList<>());
                groups.add(group);
                if (hasValue) {
                    byValue.put(value, group);
                }
            }
            group.candidates().add(candidate);
        }
        return groups;
    }

    /** What identifies the rows of the group's secret when its assessment is saved. */
    public List<CreateFindingService.SecretRow> rows() {
        return candidates.stream()
                .map(candidate -> CreateFindingService.SecretRow.of(candidate.finding()))
                .toList();
    }

    @Override
    public String toString() {
        return "SecretGroup[candidates=" + candidates.size() + "]";
    }
}
