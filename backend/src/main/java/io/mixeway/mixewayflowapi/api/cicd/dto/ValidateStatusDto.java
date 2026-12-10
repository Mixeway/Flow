package io.mixeway.mixewayflowapi.api.cicd.dto;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import lombok.Data;

import java.util.List;

@Data
@JsonPropertyOrder({"codeRepoId", "result", "detectedTreats"})
public class ValidateStatusDto {
    /** Id of the repository in Flow. */
    Long codeRepoId;
    String result;
    List<Threat> detectedTreats;

    @Data
    @JsonPropertyOrder({"location", "name", "severity", "source"})
    public static class Threat {
        String location;
        String name;
        String severity;
        /** Scanner that produced the finding: SAST, SCA, IAC, SECRETS, and so on. */
        String source;

        public Threat(String location, String name, String severity, String source) {
            this.location = location;
            this.name = name;
            this.severity = severity;
            this.source = source;
        }
    }

}

