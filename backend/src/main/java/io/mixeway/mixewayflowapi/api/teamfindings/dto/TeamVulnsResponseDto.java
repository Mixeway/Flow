package io.mixeway.mixewayflowapi.api.teamfindings.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

@Data
public class TeamVulnsResponseDto {
    Long id;
    String name;
    String location;
    String source;
    String status;
    String severity;
    String inserted;
    @JsonProperty("last_seen")
    String lastSeen;
    @JsonProperty("component_name")
    String componentName;
    String urgency;
    String repoUrl;
    @JsonProperty("jira_ticket_key")
    String jiraTicketKey;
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