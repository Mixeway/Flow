package io.mixeway.mixewayflowapi.integrations.scanner.sast.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** One alert of GitHub's code scanning API, with the fields Flow records as a SAST finding. */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class CodeScanningAlert {
    /** A tag such as "external/cwe/cwe-089". */
    private static final Pattern CWE_TAG = Pattern.compile("(?i)cwe-(\\d+)");
    private static final int NAME_LIMIT = 200;
    private static final int LOCATION_LIMIT = 200;

    @JsonProperty("number")
    private Integer number;

    @JsonProperty("state")
    private String state;

    @JsonProperty("html_url")
    private String htmlUrl;

    @JsonProperty("rule")
    private Rule rule;

    @JsonProperty("tool")
    private Tool tool;

    @JsonProperty("most_recent_instance")
    private Instance mostRecentInstance;

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Rule {
        @JsonProperty("id")
        private String id;

        @JsonProperty("severity")
        private String severity;

        @JsonProperty("description")
        private String description;

        @JsonProperty("name")
        private String name;

        @JsonProperty("tags")
        private List<String> tags;

        @JsonProperty("full_description")
        private String fullDescription;

        @JsonProperty("security_severity_level")
        private String securitySeverityLevel;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Tool {
        @JsonProperty("name")
        private String name;

        @JsonProperty("version")
        private String version;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Instance {
        @JsonProperty("ref")
        private String ref;

        @JsonProperty("state")
        private String state;

        @JsonProperty("message")
        private Message message;

        @JsonProperty("location")
        private Location location;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Message {
        @JsonProperty("text")
        private String text;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Location {
        @JsonProperty("path")
        private String path;

        @JsonProperty("start_line")
        private Integer startLine;

        @JsonProperty("end_line")
        private Integer endLine;
    }

    public boolean isOpen() {
        if (!"open".equalsIgnoreCase(state)) {
            return false;
        }
        return mostRecentInstance == null || mostRecentInstance.getState() == null
                || "open".equalsIgnoreCase(mostRecentInstance.getState());
    }

    /** The analysis GitHub reports for this alert is of the branch being scanned. */
    public boolean onBranch(String branch) {
        if (branch == null || branch.isBlank() || mostRecentInstance == null) {
            return false;
        }
        String ref = mostRecentInstance.getRef();
        if (ref == null || ref.isBlank()) {
            return false;
        }
        return ref.equals(branch) || ref.equals("refs/heads/" + branch);
    }

    /** The rule's description, the title a finding is shown under, or its id when it has none. */
    public String vulnerabilityName() {
        if (rule == null) {
            return null;
        }
        String name = firstText(rule.getDescription(), rule.getName(), rule.getId());
        if (name == null) {
            return null;
        }
        return name.length() > NAME_LIMIT ? name.substring(0, NAME_LIMIT) : name;
    }

    public String ruleId() {
        return rule == null ? null : rule.getId();
    }

    public String descriptionText() {
        if (rule == null) {
            return null;
        }
        return firstText(rule.getFullDescription(), rule.getDescription());
    }

    public String toolName() {
        return tool == null ? null : tool.getName();
    }

    public String messageText() {
        if (mostRecentInstance == null || mostRecentInstance.getMessage() == null) {
            return null;
        }
        return mostRecentInstance.getMessage().getText();
    }

    public String path() {
        if (mostRecentInstance == null || mostRecentInstance.getLocation() == null) {
            return null;
        }
        return mostRecentInstance.getLocation().getPath();
    }

    public Integer line() {
        if (mostRecentInstance == null || mostRecentInstance.getLocation() == null) {
            return null;
        }
        return mostRecentInstance.getLocation().getStartLine();
    }

    /** {@code path:line}, the way Bearer records a SAST finding, shortened so the line stays. */
    public String location() {
        String path = normalizedPath(path());
        Integer line = line();
        if (path == null || line == null) {
            return null;
        }
        String suffix = ":" + line;
        if (path.length() + suffix.length() <= LOCATION_LIMIT) {
            return path + suffix;
        }
        int keep = LOCATION_LIMIT - suffix.length();
        if (keep <= 0) {
            return suffix.substring(Math.max(0, suffix.length() - LOCATION_LIMIT));
        }
        return path.substring(0, keep) + suffix;
    }

    /**
     * Code scanning writes {@code critical}/{@code high}/{@code medium}/{@code low}, and otherwise the rule's
     * {@code error}/{@code warning}/{@code note}. Both come back as the severities Flow already records.
     */
    public String severity() {
        if (rule == null) {
            return null;
        }
        String level = firstText(rule.getSecuritySeverityLevel(), rule.getSeverity());
        if (level == null) {
            return null;
        }
        return switch (level.toLowerCase(Locale.ROOT)) {
            case "critical" -> "critical";
            case "high", "error" -> "high";
            case "medium", "warning" -> "medium";
            case "low" -> "low";
            case "note", "none" -> "info";
            default -> level.toLowerCase(Locale.ROOT);
        };
    }

    /** CWE ids named in the rule's tags, as {@code CWE-89}. */
    public List<String> cwes() {
        if (rule == null || rule.getTags() == null) {
            return List.of();
        }
        List<String> cwes = new ArrayList<>();
        for (String tag : rule.getTags()) {
            if (tag == null) {
                continue;
            }
            Matcher matcher = CWE_TAG.matcher(tag);
            if (matcher.find()) {
                cwes.add("CWE-" + Integer.parseInt(matcher.group(1)));
            }
        }
        return cwes;
    }

    /** Slashes one way, without a leading {@code ./} or {@code /}, so two reports of one file compare alike. */
    public static String normalizedPath(String path) {
        if (path == null) {
            return null;
        }
        String normalized = path.trim().replace('\\', '/');
        while (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        return normalized.isEmpty() ? null : normalized;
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
