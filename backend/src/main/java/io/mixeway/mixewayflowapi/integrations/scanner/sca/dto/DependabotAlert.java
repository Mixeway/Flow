package io.mixeway.mixewayflowapi.integrations.scanner.sca.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** One alert of GitHub's Dependabot alerts API, with the fields Flow records as an SCA finding. */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class DependabotAlert {
    /** A manifest pins one version as "= 1.30.0"; ranges such as ">= 1.0, < 2.0" name none. */
    private static final Pattern PINNED_VERSION = Pattern.compile("^=\\s*(\\S+)$");

    @JsonProperty("number")
    private Integer number;

    @JsonProperty("state")
    private String state;

    @JsonProperty("dependency")
    private Dependency dependency;

    @JsonProperty("security_advisory")
    private SecurityAdvisory securityAdvisory;

    @JsonProperty("security_vulnerability")
    private SecurityVulnerability securityVulnerability;

    @JsonProperty("html_url")
    private String htmlUrl;

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Dependency {
        @JsonProperty("package")
        private Package pkg;

        @JsonProperty("manifest_path")
        private String manifestPath;

        @JsonProperty("version_requirement")
        private String versionRequirement;

        @JsonProperty("scope")
        private String scope;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Package {
        @JsonProperty("ecosystem")
        private String ecosystem;

        @JsonProperty("name")
        private String name;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class SecurityAdvisory {
        @JsonProperty("ghsa_id")
        private String ghsaId;

        @JsonProperty("cve_id")
        private String cveId;

        @JsonProperty("summary")
        private String summary;

        @JsonProperty("description")
        private String description;

        @JsonProperty("severity")
        private String severity;

        @JsonProperty("identifiers")
        private List<Identifier> identifiers;

        @JsonProperty("references")
        private List<Reference> references;

        @JsonProperty("epss")
        private Epss epss;

        @JsonProperty("cwes")
        private List<Cwe> cwes;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Identifier {
        @JsonProperty("value")
        private String value;

        @JsonProperty("type")
        private String type;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Reference {
        @JsonProperty("url")
        private String url;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Epss {
        @JsonProperty("percentage")
        private Double percentage;

        @JsonProperty("percentile")
        private Double percentile;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Cwe {
        @JsonProperty("cwe_id")
        private String cweId;

        @JsonProperty("name")
        private String name;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class SecurityVulnerability {
        @JsonProperty("package")
        private Package pkg;

        @JsonProperty("severity")
        private String severity;

        @JsonProperty("vulnerable_version_range")
        private String vulnerableVersionRange;

        @JsonProperty("first_patched_version")
        private PatchedVersion firstPatchedVersion;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class PatchedVersion {
        @JsonProperty("identifier")
        private String identifier;
    }

    public String packageName() {
        if (dependency != null && dependency.getPkg() != null && hasText(dependency.getPkg().getName())) {
            return dependency.getPkg().getName();
        }
        if (securityVulnerability != null && securityVulnerability.getPkg() != null) {
            return securityVulnerability.getPkg().getName();
        }
        return null;
    }

    public String packageEcosystem() {
        if (dependency != null && dependency.getPkg() != null && hasText(dependency.getPkg().getEcosystem())) {
            return dependency.getPkg().getEcosystem();
        }
        if (securityVulnerability != null && securityVulnerability.getPkg() != null) {
            return securityVulnerability.getPkg().getEcosystem();
        }
        return null;
    }

    /** The version the manifest uses, or null when it only gives a range. */
    public String installedVersion() {
        if (dependency == null || dependency.getVersionRequirement() == null) {
            return null;
        }
        Matcher matcher = PINNED_VERSION.matcher(dependency.getVersionRequirement().trim());
        return matcher.matches() ? matcher.group(1) : null;
    }

    public String patchedVersion() {
        if (securityVulnerability == null || securityVulnerability.getFirstPatchedVersion() == null) {
            return null;
        }
        return securityVulnerability.getFirstPatchedVersion().getIdentifier();
    }

    /** Named after its CVE like Grype's matches are, and after its GitHub advisory when it has no CVE. */
    public String vulnerabilityName() {
        if (securityAdvisory == null) {
            return null;
        }
        return hasText(securityAdvisory.getCveId()) ? securityAdvisory.getCveId() : securityAdvisory.getGhsaId();
    }

    /** Every identifier of the advisory: its CVE, its GHSA and any other the advisory lists. */
    public Set<String> vulnerabilityIds() {
        Set<String> ids = new LinkedHashSet<>();
        if (securityAdvisory == null) {
            return ids;
        }
        addId(ids, securityAdvisory.getCveId());
        addId(ids, securityAdvisory.getGhsaId());
        if (securityAdvisory.getIdentifiers() != null) {
            for (Identifier identifier : securityAdvisory.getIdentifiers()) {
                addId(ids, identifier.getValue());
            }
        }
        return ids;
    }

    public String severity() {
        if (securityVulnerability != null && hasText(securityVulnerability.getSeverity())) {
            return securityVulnerability.getSeverity();
        }
        return securityAdvisory == null ? null : securityAdvisory.getSeverity();
    }

    public boolean isOpen() {
        return "open".equalsIgnoreCase(state);
    }

    private static void addId(Set<String> ids, String id) {
        if (hasText(id)) {
            ids.add(id.trim());
        }
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
