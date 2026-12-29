package io.mixeway.mixewayflowapi.api.coderepo.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

@Data
public class VulnsResponseDto {
    Long id;
    String name;
    String location;
    String source;
    String status;
    String severity;
    String inserted;
    @JsonProperty("last_seen")
    String lastSeen;
    String urgency;
    @JsonProperty("jira_ticket_key")
    String jiraTicketKey;
    @JsonProperty("suppressed_until")
    String suppressedUntil;
    @JsonProperty("ai_verification_grade")
    String aiVerificationGrade;
    @JsonProperty("ai_verification_confidence")
    Double aiVerificationConfidence;
    /** The scanner's severity, only while the AI assessment holds the finding at a lower one. */
    @JsonProperty("original_severity")
    String originalSeverity;
    @JsonProperty("ai_classification")
    String aiClassification;
    @JsonProperty("ai_overridden_by_user")
    boolean aiOverriddenByUser;

}
