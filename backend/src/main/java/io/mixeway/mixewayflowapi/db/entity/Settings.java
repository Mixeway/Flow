package io.mixeway.mixewayflowapi.db.entity;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

@Entity
@Getter
@NoArgsConstructor
@Table(name = "settings")
public class Settings {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "auth_type_user_pass", nullable = false)
    private boolean authTypeUserPass = false;

    @Column(name = "auth_type_oauth", nullable = false)
    private boolean authTypeOAuth = false;

    @Column(name = "oauth_app_name")
    private String oauthAppName;

    @Column(name = "oauth_secret")
    @JsonIgnore
    private String oauthSecret;

    @Column(name = "oauth_issuer_url")
    private String oauthIssuerUrl;

    @Column(name = "sca_mode_embeded", nullable = false)
    private boolean scaModeEmbeded = false;

    @Column(name = "sca_mode_external", nullable = false)
    private boolean scaModeExternal = false;

    @Column(name = "sca_api_url")
    private String scaApiUrl;

    @Column(name = "sca_api_key")
    @JsonIgnore
    private String scaApiKey;

    @Column(name = "smtp_hostname")
    private String smtpHostname;

    @Column(name = "smtp_port")
    private int smtpPort;

    @Column(name = "smtp_username")
    private String smtpUsername;

    @Column(name = "smtp_password")
    @JsonIgnore
    private String smtpPassword;

    @Column(name = "smtp_tls", nullable = false)
    private boolean smtpTls = false;

    @Column(name = "smtp_starttls", nullable = false)
    private boolean smtpStarttls = false;

    @Column(name = "enable_smtp", nullable = false)
    private boolean enableSmtp = false;

    @Column(name = "enable_wiz", nullable = false)
    private boolean enableWiz = false;

    @Column(name = "wiz_secret")
    @JsonIgnore
    private String wizSecret;

    @Column(name = "wiz_client_id")
    private String wizClientId;

    /**
     * Scans of GitHub repositories also import their code scanning, secret scanning and Dependabot alerts
     * as SAST, SECRETS and SCA findings, read with the repository's own access token.
     */
    @Column(name = "enable_github_advanced_security", nullable = false)
    private boolean enableGithubAdvancedSecurity = false;

    @Column(name = "gemini_api_key")
    @Setter
    private String geminiApiKey;

    /**
     * Remediation SLA in days per severity, counted from when a finding was first seen.
     * A null value means no SLA is tracked for that severity.
     */
    @Column(name = "sla_critical_days")
    private Integer slaCriticalDays = 14;

    @Column(name = "sla_high_days")
    private Integer slaHighDays = 30;

    @Column(name = "sla_medium_days")
    private Integer slaMediumDays;

    @Column(name = "sla_low_days")
    private Integer slaLowDays;

    public void configSla(Integer criticalDays, Integer highDays, Integer mediumDays, Integer lowDays) {
        this.slaCriticalDays = criticalDays;
        this.slaHighDays = highDays;
        this.slaMediumDays = mediumDays;
        this.slaLowDays = lowDays;
    }

    @Column(name = "sast_llm_enabled", nullable = false)
    private boolean sastLlmEnabled = false;
    @Column(name = "sast_llm_api_url", length = 500)
    private String sastLlmApiUrl;
    @Column(name = "sast_llm_api_key", length = 500)
    @JsonIgnore
    private String sastLlmApiKey;
    @Column(name = "sast_llm_model", length = 200)
    private String sastLlmModel;
    @Column(name = "sast_llm_context_window", nullable = false)
    private int sastLlmContextWindow = 16384;
    @Column(name = "sast_llm_scan_concurrency", nullable = false)
    private int sastLlmScanConcurrency = 2;
    @Column(name = "sast_llm_batch_timeout_minutes", nullable = false)
    private int sastLlmBatchTimeoutMinutes = 30;
    @Column(name = "sast_llm_severities", nullable = false, length = 100)
    private String sastLlmSeverities = "CRITICAL,HIGH";
    @Column(name = "sast_llm_reasoning_effort", length = 20)
    private String sastLlmReasoningEffort = "medium";
    @Column(name = "sast_llm_disable_thinking", nullable = false)
    private boolean sastLlmDisableThinking = true;

    @Column(name = "sca_llm_enabled", nullable = false)
    private boolean scaLlmEnabled = false;
    @Column(name = "sca_llm_api_url", length = 500)
    private String scaLlmApiUrl;
    @Column(name = "sca_llm_api_key", length = 500)
    @JsonIgnore
    private String scaLlmApiKey;
    @Column(name = "sca_llm_model", length = 200)
    private String scaLlmModel;
    @Column(name = "sca_llm_context_window", nullable = false)
    private int scaLlmContextWindow = 8192;
    @Column(name = "sca_llm_scan_concurrency", nullable = false)
    private int scaLlmScanConcurrency = 2;
    @Column(name = "sca_llm_batch_timeout_minutes", nullable = false)
    private int scaLlmBatchTimeoutMinutes = 30;
    @Column(name = "sca_llm_severities", nullable = false, length = 100)
    private String scaLlmSeverities = "CRITICAL,HIGH";
    @Column(name = "sca_llm_reasoning_effort", length = 20)
    private String scaLlmReasoningEffort = "medium";
    @Column(name = "sca_llm_disable_thinking", nullable = false)
    private boolean scaLlmDisableThinking = true;

    @Column(name = "iac_llm_enabled", nullable = false)
    private boolean iacLlmEnabled = false;
    @Column(name = "iac_llm_api_url", length = 500)
    private String iacLlmApiUrl;
    @Column(name = "iac_llm_api_key", length = 500)
    @JsonIgnore
    private String iacLlmApiKey;
    @Column(name = "iac_llm_model", length = 200)
    private String iacLlmModel;
    @Column(name = "iac_llm_context_window", nullable = false)
    private int iacLlmContextWindow = 8192;
    @Column(name = "iac_llm_scan_concurrency", nullable = false)
    private int iacLlmScanConcurrency = 2;
    @Column(name = "iac_llm_batch_timeout_minutes", nullable = false)
    private int iacLlmBatchTimeoutMinutes = 30;
    @Column(name = "iac_llm_severities", nullable = false, length = 100)
    private String iacLlmSeverities = "CRITICAL,HIGH";
    @Column(name = "iac_llm_reasoning_effort", length = 20)
    private String iacLlmReasoningEffort = "medium";
    @Column(name = "iac_llm_disable_thinking", nullable = false)
    private boolean iacLlmDisableThinking = true;

    @Column(name = "secrets_llm_enabled", nullable = false)
    private boolean secretsLlmEnabled = false;
    @Column(name = "secrets_llm_api_url", length = 500)
    private String secretsLlmApiUrl;
    @Column(name = "secrets_llm_api_key", length = 500)
    @JsonIgnore
    private String secretsLlmApiKey;
    @Column(name = "secrets_llm_model", length = 200)
    private String secretsLlmModel;
    @Column(name = "secrets_llm_context_window", nullable = false)
    private int secretsLlmContextWindow = 8192;
    @Column(name = "secrets_llm_scan_concurrency", nullable = false)
    private int secretsLlmScanConcurrency = 2;
    @Column(name = "secrets_llm_batch_timeout_minutes", nullable = false)
    private int secretsLlmBatchTimeoutMinutes = 30;
    @Column(name = "secrets_llm_severities", nullable = false, length = 100)
    private String secretsLlmSeverities = "CRITICAL,HIGH";
    @Column(name = "secrets_llm_reasoning_effort", length = 20)
    private String secretsLlmReasoningEffort = "medium";
    @Column(name = "secrets_llm_disable_thinking", nullable = false)
    private boolean secretsLlmDisableThinking = true;
    /** Secret values are masked in LLM prompts unless this is set, which is meant for a locally hosted model. */
    @Column(name = "secrets_llm_send_raw_value", nullable = false)
    private boolean secretsLlmSendRawValue = false;

    @Column(name = "dast_llm_enabled", nullable = false)
    private boolean dastLlmEnabled = false;
    @Column(name = "dast_llm_api_url", length = 500)
    private String dastLlmApiUrl;
    @Column(name = "dast_llm_api_key", length = 500)
    @JsonIgnore
    private String dastLlmApiKey;
    @Column(name = "dast_llm_model", length = 200)
    private String dastLlmModel;
    @Column(name = "dast_llm_context_window", nullable = false)
    private int dastLlmContextWindow = 8192;
    @Column(name = "dast_llm_scan_concurrency", nullable = false)
    private int dastLlmScanConcurrency = 2;
    @Column(name = "dast_llm_batch_timeout_minutes", nullable = false)
    private int dastLlmBatchTimeoutMinutes = 30;
    @Column(name = "dast_llm_severities", nullable = false, length = 100)
    private String dastLlmSeverities = "CRITICAL,HIGH";
    @Column(name = "dast_llm_reasoning_effort", length = 20)
    private String dastLlmReasoningEffort = "medium";
    @Column(name = "dast_llm_disable_thinking", nullable = false)
    private boolean dastLlmDisableThinking = true;

    /**
     * One LLM endpoint per scanner source, read from columns on this settings row.
     */
    @JsonProperty("llmSources")
    public List<LlmSourceView> getLlmSources() {
        List<LlmSourceView> views = new ArrayList<>();
        for (Finding.Source source : Finding.Source.values()) {
            LlmFields fields = llmFields(source);
            views.add(new LlmSourceView(
                    source.name(),
                    fields.enabled,
                    fields.apiUrl,
                    fields.model,
                    hasText(fields.apiKey),
                    fields.contextWindow,
                    fields.scanConcurrency,
                    fields.batchTimeoutMinutes,
                    severityNames(fields.severities),
                    fields.reasoningEffort,
                    fields.disableThinking,
                    source == Finding.Source.SECRETS && secretsLlmSendRawValue
            ));
        }
        return views;
    }

    @JsonIgnore
    public boolean isSourceLlmConfigured(Finding.Source source) {
        LlmFields fields = llmFields(source);
        return fields.enabled && hasText(fields.apiUrl) && hasText(fields.apiKey) && hasText(fields.model);
    }

    @JsonIgnore
    public String sourceLlmApiUrl(Finding.Source source) {
        return llmFields(source).apiUrl;
    }

    @JsonIgnore
    public String sourceLlmApiKey(Finding.Source source) {
        return llmFields(source).apiKey;
    }

    @JsonIgnore
    public String sourceLlmModel(Finding.Source source) {
        return llmFields(source).model;
    }

    @JsonIgnore
    public int sourceLlmContextWindow(Finding.Source source) {
        return llmFields(source).contextWindow;
    }

    @JsonIgnore
    public int sourceLlmScanConcurrency(Finding.Source source) {
        return llmFields(source).scanConcurrency;
    }

    @JsonIgnore
    public int sourceLlmBatchTimeoutMinutes(Finding.Source source) {
        return llmFields(source).batchTimeoutMinutes;
    }

    @JsonIgnore
    public Set<Finding.Severity> sourceLlmSeverities(Finding.Source source) {
        return parseSeverities(llmFields(source).severities);
    }

    /** {@code null} means the {@code reasoning_effort} parameter is not sent. */
    @JsonIgnore
    public String sourceLlmReasoningEffort(Finding.Source source) {
        String value = llmFields(source).reasoningEffort;
        return hasText(value) ? value : null;
    }

    @JsonIgnore
    public boolean sourceLlmDisableThinking(Finding.Source source) {
        return llmFields(source).disableThinking;
    }

    public void upsertLlmSource(Finding.Source source, boolean enabled, String apiUrl, String apiKey, String model,
                                int contextWindow, int scanConcurrency, int batchTimeoutMinutes, String severities,
                                String reasoningEffort, boolean disableThinking) {
        switch (source) {
            case SAST -> {
                this.sastLlmEnabled = enabled;
                this.sastLlmApiUrl = apiUrl;
                this.sastLlmApiKey = apiKey;
                this.sastLlmModel = model;
                this.sastLlmContextWindow = contextWindow;
                this.sastLlmScanConcurrency = scanConcurrency;
                this.sastLlmBatchTimeoutMinutes = batchTimeoutMinutes;
                this.sastLlmSeverities = severities;
                this.sastLlmReasoningEffort = reasoningEffort;
                this.sastLlmDisableThinking = disableThinking;
            }
            case SCA -> {
                this.scaLlmEnabled = enabled;
                this.scaLlmApiUrl = apiUrl;
                this.scaLlmApiKey = apiKey;
                this.scaLlmModel = model;
                this.scaLlmContextWindow = contextWindow;
                this.scaLlmScanConcurrency = scanConcurrency;
                this.scaLlmBatchTimeoutMinutes = batchTimeoutMinutes;
                this.scaLlmSeverities = severities;
                this.scaLlmReasoningEffort = reasoningEffort;
                this.scaLlmDisableThinking = disableThinking;
            }
            case IAC -> {
                this.iacLlmEnabled = enabled;
                this.iacLlmApiUrl = apiUrl;
                this.iacLlmApiKey = apiKey;
                this.iacLlmModel = model;
                this.iacLlmContextWindow = contextWindow;
                this.iacLlmScanConcurrency = scanConcurrency;
                this.iacLlmBatchTimeoutMinutes = batchTimeoutMinutes;
                this.iacLlmSeverities = severities;
                this.iacLlmReasoningEffort = reasoningEffort;
                this.iacLlmDisableThinking = disableThinking;
            }
            case SECRETS -> {
                this.secretsLlmEnabled = enabled;
                this.secretsLlmApiUrl = apiUrl;
                this.secretsLlmApiKey = apiKey;
                this.secretsLlmModel = model;
                this.secretsLlmContextWindow = contextWindow;
                this.secretsLlmScanConcurrency = scanConcurrency;
                this.secretsLlmBatchTimeoutMinutes = batchTimeoutMinutes;
                this.secretsLlmSeverities = severities;
                this.secretsLlmReasoningEffort = reasoningEffort;
                this.secretsLlmDisableThinking = disableThinking;
            }
            case DAST -> {
                this.dastLlmEnabled = enabled;
                this.dastLlmApiUrl = apiUrl;
                this.dastLlmApiKey = apiKey;
                this.dastLlmModel = model;
                this.dastLlmContextWindow = contextWindow;
                this.dastLlmScanConcurrency = scanConcurrency;
                this.dastLlmBatchTimeoutMinutes = batchTimeoutMinutes;
                this.dastLlmSeverities = severities;
                this.dastLlmReasoningEffort = reasoningEffort;
                this.dastLlmDisableThinking = disableThinking;
            }
            default -> throw new IllegalArgumentException("LLM settings are not stored for " + source);
        }
    }

    public void changeSecretsLlmSendRawValue(boolean sendRawValue) {
        this.secretsLlmSendRawValue = sendRawValue;
    }

    private LlmFields llmFields(Finding.Source source) {
        return switch (source) {
            case SAST -> new LlmFields(sastLlmEnabled, sastLlmApiUrl, sastLlmApiKey, sastLlmModel, sastLlmContextWindow, sastLlmScanConcurrency, sastLlmBatchTimeoutMinutes, sastLlmSeverities, sastLlmReasoningEffort, sastLlmDisableThinking);
            case SCA -> new LlmFields(scaLlmEnabled, scaLlmApiUrl, scaLlmApiKey, scaLlmModel, scaLlmContextWindow, scaLlmScanConcurrency, scaLlmBatchTimeoutMinutes, scaLlmSeverities, scaLlmReasoningEffort, scaLlmDisableThinking);
            case IAC -> new LlmFields(iacLlmEnabled, iacLlmApiUrl, iacLlmApiKey, iacLlmModel, iacLlmContextWindow, iacLlmScanConcurrency, iacLlmBatchTimeoutMinutes, iacLlmSeverities, iacLlmReasoningEffort, iacLlmDisableThinking);
            case SECRETS -> new LlmFields(secretsLlmEnabled, secretsLlmApiUrl, secretsLlmApiKey, secretsLlmModel, secretsLlmContextWindow, secretsLlmScanConcurrency, secretsLlmBatchTimeoutMinutes, secretsLlmSeverities, secretsLlmReasoningEffort, secretsLlmDisableThinking);
            case DAST -> new LlmFields(dastLlmEnabled, dastLlmApiUrl, dastLlmApiKey, dastLlmModel, dastLlmContextWindow, dastLlmScanConcurrency, dastLlmBatchTimeoutMinutes, dastLlmSeverities, dastLlmReasoningEffort, dastLlmDisableThinking);
            default -> new LlmFields(false, null, null, null, 8192, 2, 30, "CRITICAL,HIGH", "medium", true);
        };
    }

    private static Set<Finding.Severity> parseSeverities(String stored) {
        EnumSet<Finding.Severity> selected = EnumSet.noneOf(Finding.Severity.class);
        if (stored != null) {
            for (String part : stored.split(",")) {
                if (part == null || part.isBlank()) {
                    continue;
                }
                try {
                    selected.add(Finding.Severity.valueOf(part.trim()));
                } catch (IllegalArgumentException ignored) {
                    // skip unknown values left in older rows
                }
            }
        }
        if (selected.isEmpty()) {
            selected.add(Finding.Severity.CRITICAL);
            selected.add(Finding.Severity.HIGH);
        }
        return selected;
    }

    private static List<String> severityNames(String stored) {
        return parseSeverities(stored).stream().map(Enum::name).toList();
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private record LlmFields(boolean enabled, String apiUrl, String apiKey, String model, int contextWindow, int scanConcurrency,
                             int batchTimeoutMinutes, String severities, String reasoningEffort, boolean disableThinking) {
    }

    @Getter
    public static final class LlmSourceView {
        private final String source;
        private final boolean enabled;
        private final String apiUrl;
        private final String model;
        private final boolean apiKeyConfigured;
        private final int contextWindow;
        private final int scanConcurrency;
        private final int batchTimeoutMinutes;
        private final List<String> severities;
        private final String reasoningEffort;
        private final boolean disableThinking;
        private final boolean sendRawValue;

        public LlmSourceView(String source, boolean enabled, String apiUrl, String model, boolean apiKeyConfigured,
                             int contextWindow, int scanConcurrency, int batchTimeoutMinutes, List<String> severities,
                             String reasoningEffort, boolean disableThinking, boolean sendRawValue) {
            this.source = source;
            this.enabled = enabled;
            this.apiUrl = apiUrl;
            this.model = model;
            this.apiKeyConfigured = apiKeyConfigured;
            this.contextWindow = contextWindow;
            this.scanConcurrency = scanConcurrency;
            this.batchTimeoutMinutes = batchTimeoutMinutes;
            this.severities = severities;
            this.reasoningEffort = reasoningEffort == null ? "" : reasoningEffort;
            this.disableThinking = disableThinking;
            this.sendRawValue = sendRawValue;
        }
    }

    public void enableWiz(String clientId, String secret) {
        this.enableWiz = true;
        this.wizClientId = clientId;
        this.wizSecret = secret;
    }

    public void disableWiz() {
        this.enableWiz = false;
        this.wizClientId = null;
        this.wizSecret = null;
    }

    public void configGithubAdvancedSecurity(boolean enabled) {
        this.enableGithubAdvancedSecurity = enabled;
    }

    // Enable Authentication Login
    public void enableAuthLogin() {
        this.authTypeUserPass = true;
    }

    // Disable Authentication Login
    public void disableAuthLogin() {
        this.authTypeUserPass = false;
    }

    // Enable SSO with OAuth configuration
    public void enableSSO(String appName, String secret, String issuerUrl) {
        this.authTypeOAuth = true;
        this.oauthAppName = appName;
        this.oauthSecret = secret;
        this.oauthIssuerUrl = issuerUrl;
    }

    // Disable SSO and clear OAuth configuration
    public void disableSSO() {
        this.authTypeOAuth = false;
        this.oauthAppName = null;
        this.oauthSecret = null;
        this.oauthIssuerUrl = null;
    }

    // Enable SMTP with configuration
    public void enableSMTP(String hostname, int port, String username, String password, boolean tls, boolean starttls) {
        this.enableSmtp = true;
        this.smtpHostname = hostname;
        this.smtpPort = port;
        this.smtpUsername = username;
        this.smtpPassword = password;
        this.smtpTls = tls;
        this.smtpStarttls = starttls;
    }

    // Disable SMTP and clear SMTP configuration
    public void disableSMTP() {
        this.enableSmtp = false;
        this.smtpHostname = null;
        this.smtpPort = 0;
        this.smtpUsername = null;
        this.smtpPassword = null;
        this.smtpTls = false;
        this.smtpStarttls = false;
    }

    public void configScaEmbedded(){
        this.scaModeEmbeded = true;
        this.scaModeExternal = false;
    }
    public void configScaExternalDT(String hostname, String apiKey){
        this.scaModeEmbeded = false;
        this.scaModeExternal = true;
        this.scaApiUrl = hostname;
        this.scaApiKey = apiKey;
    }

    public void configScaEmbeddedInitialized(String hostname, String apikey) {
        this.scaModeEmbeded = true;
        this.scaModeExternal = false;
        this.scaApiKey = apikey;
        this.scaApiUrl = hostname;
    }

}
