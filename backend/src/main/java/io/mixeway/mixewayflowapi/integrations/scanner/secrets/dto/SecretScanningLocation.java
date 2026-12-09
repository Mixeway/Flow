package io.mixeway.mixewayflowapi.integrations.scanner.secrets.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

/** One place a secret scanning alert was found. Only a commit location carries a file and a line. */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class SecretScanningLocation {

    @JsonProperty("type")
    private String type;

    @JsonProperty("details")
    private Details details;

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Details {
        @JsonProperty("path")
        private String path;

        @JsonProperty("start_line")
        private Integer startLine;

        @JsonProperty("commit_sha")
        private String commitSha;
    }

    public String path() {
        return details == null ? null : details.getPath();
    }

    public String commitSha() {
        return details == null ? null : details.getCommitSha();
    }

    public Integer line() {
        return details == null ? null : details.getStartLine();
    }
}
