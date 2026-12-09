package io.mixeway.mixewayflowapi.integrations.scanner.secrets.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

/** One alert of GitHub's secret scanning API, with the fields Flow records as a secret finding. */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class SecretScanningAlert {
    private static final int NAME_LIMIT = 200;

    @JsonProperty("number")
    private Integer number;

    @JsonProperty("state")
    private String state;

    @JsonProperty("html_url")
    private String htmlUrl;

    @JsonProperty("secret_type")
    private String secretType;

    @JsonProperty("secret_type_display_name")
    private String secretTypeDisplayName;

    @JsonProperty("secret")
    private String secret;

    public boolean isOpen() {
        return "open".equalsIgnoreCase(state);
    }

    /** The display name, or the secret type when GitHub gives none. */
    public String vulnerabilityName() {
        String name = firstText(secretTypeDisplayName, secretType);
        if (name == null) {
            return null;
        }
        return name.length() > NAME_LIMIT ? name.substring(0, NAME_LIMIT) : name;
    }

    private static String firstText(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return null;
    }
}
