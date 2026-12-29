package io.mixeway.mixewayflowapi.integrations.llm.service;

import com.fasterxml.jackson.core.json.JsonReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import io.mixeway.mixewayflowapi.db.entity.Finding;
import io.mixeway.mixewayflowapi.db.entity.Settings;
import io.mixeway.mixewayflowapi.domain.settings.FindSettingsService;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

@Service
@Log4j2
@RequiredArgsConstructor
public class LlmApiClient {

    private static final int DEFAULT_MAX_TOKENS = 16000;
    private static final int TIMEOUT_SECONDS = 240;
    private static final int CONNECTIVITY_TIMEOUT_SECONDS = 30;
    private static final int CONNECTIVITY_MAX_TOKENS = 64;
    private static final Duration RETRY_WINDOW = Duration.ofMinutes(5);
    private static final Duration NON_200_RETRY_INTERVAL = Duration.ofSeconds(5);
    private static final AtomicLong CALL_SEQ = new AtomicLong();
    private static final ObjectMapper LENIENT_MAPPER = JsonMapper.builder()
            .enable(JsonReadFeature.ALLOW_BACKSLASH_ESCAPING_ANY_CHARACTER)
            .enable(JsonReadFeature.ALLOW_TRAILING_COMMA)
            .enable(JsonReadFeature.ALLOW_UNESCAPED_CONTROL_CHARS)
            .build();

    private final FindSettingsService findSettingsService;
    private final WebClient llmWebClient;
    private final ObjectMapper objectMapper = new ObjectMapper();

    /** Set after a server rejects {@code response_format=json_object}, so later calls stay on the prompt fallback. */
    private volatile boolean jsonObjectFormatRejected;

    /** SAST callers keep using the no-arg check; it reads the SAST LLM section. */
    public boolean isEnabled() {
        return isEnabled(Finding.Source.SAST);
    }

    public boolean isEnabled(Finding.Source source) {
        return resolve(source) != null;
    }

    /**
     * Single-shot completion from a system + user prompt (no conversation state).
     * Uses the SAST LLM section.
     */
    public LlmResponse chatCompletion(String systemPrompt, String userPrompt) {
        return chatCompletion(systemPrompt, userPrompt, Finding.Source.SAST);
    }

    public LlmResponse chatCompletion(String systemPrompt, String userPrompt, Finding.Source source) {
        List<Map<String, Object>> messages = List.of(
                Map.of("role", "system", "content", systemPrompt),
                Map.of("role", "user", "content", userPrompt)
        );
        return chatCompletion(messages, false, source);
    }

    /**
     * Completion over a full message list, used to drive multi-turn (ReAct-style)
     * conversations where the caller owns the loop. Works with any OpenAI-compatible
     * chat model — no native function-calling support is required.
     *
     * @param messages       the full conversation so far (system, user, assistant, …)
     * @param forceJsonObject requests {@code response_format=json_object}; once a server rejects that,
     *                        a short JSON-only reminder is appended instead. The caller's prompt owns the shape.
     */
    public LlmResponse chatCompletion(List<Map<String, Object>> messages, boolean forceJsonObject) {
        return chatCompletion(messages, forceJsonObject, Finding.Source.SAST);
    }

    public LlmResponse chatCompletion(List<Map<String, Object>> messages, boolean forceJsonObject, Finding.Source source) {
        LlmCredentials credentials = resolve(source);
        if (credentials == null) {
            return LlmResponse.empty();
        }
        if (messages == null || messages.isEmpty()) {
            return LlmResponse.empty();
        }

        String url = credentials.url.replaceAll("/+$", "");
        return doPost(url, credentials, messagesForCall(messages, forceJsonObject, jsonObjectFormatRejected),
                false, forceJsonObject);
    }

    /** The JSON-only reminder is a fallback for servers without {@code response_format}; it is not sent otherwise. */
    static List<Map<String, Object>> messagesForCall(List<Map<String, Object>> messages, boolean forceJsonObject,
                                                     boolean jsonObjectFormatRejected) {
        if (!forceJsonObject || !jsonObjectFormatRejected) {
            return messages;
        }
        return withJsonOnlyReminder(messages);
    }

    private LlmCredentials resolve(Finding.Source source) {
        if (source == null) {
            return null;
        }
        Settings settings = findSettingsService.get();
        if (settings == null) {
            return null;
        }
        if (!settings.isSourceLlmConfigured(source)) {
            return null;
        }
        return new LlmCredentials(
                source,
                settings.sourceLlmApiUrl(source),
                settings.sourceLlmApiKey(source),
                settings.sourceLlmModel(source),
                sanitizeMaxTokens(settings.sourceLlmContextWindow(source)),
                settings.sourceLlmReasoningEffort(source),
                settings.sourceLlmDisableThinking(source)
        );
    }

    /** Whether the administrator allowed secret values to reach the secrets model unmasked. */
    public boolean sendsRawSecretValues() {
        Settings settings = findSettingsService.get();
        return settings != null && settings.isSecretsLlmSendRawValue();
    }

    public int scanConcurrency(Finding.Source source) {
        Settings settings = findSettingsService.get();
        if (settings == null || source == null) {
            return 2;
        }
        int configured = settings.sourceLlmScanConcurrency(source);
        return configured < 1 ? 2 : configured;
    }

    /** Minutes allowed for one severity verification batch before remaining items are cancelled. */
    public int batchTimeoutMinutes(Finding.Source source) {
        Settings settings = findSettingsService.get();
        if (settings == null || source == null) {
            return 30;
        }
        int configured = settings.sourceLlmBatchTimeoutMinutes(source);
        return configured < 1 ? 30 : configured;
    }

    public Set<Finding.Severity> analysisSeverities(Finding.Source source) {
        Settings settings = findSettingsService.get();
        if (settings == null || source == null) {
            return EnumSet.of(Finding.Severity.CRITICAL, Finding.Severity.HIGH);
        }
        return settings.sourceLlmSeverities(source);
    }

    /**
     * Lightweight OpenAI-compatible chat call used by admin settings to verify URL/key/model.
     * No retries — failures are returned immediately with a logged error detail.
     */
    public ConnectivityCheckResult checkConnectivity(String url, String apiKey, String model) {
        if (url == null || url.isBlank()) {
            return ConnectivityCheckResult.failure("API URL is required", null, 0);
        }
        if (model == null || model.isBlank()) {
            return ConnectivityCheckResult.failure("Model name is required", null, 0);
        }

        String endpoint = url.replaceAll("/+$", "");
        Map<String, Object> requestBody = new HashMap<>();
        requestBody.put("model", model.trim());
        requestBody.put("messages", List.of(Map.of("role", "user", "content", "ping")));
        requestBody.put("temperature", 0.0);
        requestBody.put("max_tokens", CONNECTIVITY_MAX_TOKENS);

        long startedAt = System.currentTimeMillis();
        try {
            String responseJson = llmWebClient.post()
                    .uri(endpoint)
                    .headers(headers -> {
                        if (apiKey != null && !apiKey.isBlank()) {
                            headers.setBearerAuth(apiKey.trim());
                        }
                    })
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(requestBody)
                    .retrieve()
                    .bodyToMono(String.class)
                    .timeout(Duration.ofSeconds(CONNECTIVITY_TIMEOUT_SECONDS))
                    .block();
            long elapsedMs = System.currentTimeMillis() - startedAt;

            if (responseJson == null || responseJson.isBlank()) {
                String message = "LLM returned HTTP 200 with empty body";
                log.error("[LlmApiClient] Connectivity check failed for {} model={}: {}", endpoint, model, message);
                return ConnectivityCheckResult.failure(message, 200, elapsedMs);
            }

            JsonNode root = objectMapper.readTree(responseJson);
            JsonNode choices = root.path("choices");
            if (!choices.isArray() || choices.isEmpty()) {
                String message = "LLM response missing choices";
                log.error("[LlmApiClient] Connectivity check failed for {} model={}: {} body={}",
                        endpoint, model, message, truncateForLog(responseJson));
                return ConnectivityCheckResult.failure(message, 200, elapsedMs);
            }

            log.info("[LlmApiClient] Connectivity check OK for {} model={} elapsedMs={}", endpoint, model, elapsedMs);
            return ConnectivityCheckResult.success(elapsedMs);
        } catch (WebClientResponseException e) {
            long elapsedMs = System.currentTimeMillis() - startedAt;
            String body = e.getResponseBodyAsString();
            String message = "HTTP " + e.getStatusCode().value()
                    + (body == null || body.isBlank() ? "" : ": " + truncateForLog(body));
            log.error("[LlmApiClient] Connectivity check failed for {} model={} elapsedMs={}: {}",
                    endpoint, model, elapsedMs, message);
            return ConnectivityCheckResult.failure(message, e.getStatusCode().value(), elapsedMs);
        } catch (Exception e) {
            long elapsedMs = System.currentTimeMillis() - startedAt;
            String message = e.getClass().getSimpleName() + ": "
                    + (e.getMessage() == null || e.getMessage().isBlank() ? "request failed" : e.getMessage());
            log.error("[LlmApiClient] Connectivity check failed for {} model={} elapsedMs={}: {}",
                    endpoint, model, elapsedMs, message);
            return ConnectivityCheckResult.failure(message, null, elapsedMs);
        }
    }

    private static String truncateForLog(String value) {
        if (value == null) {
            return "";
        }
        String compact = value.replaceAll("\\s+", " ").trim();
        return compact.length() <= 500 ? compact : compact.substring(0, 500) + "...";
    }

    public record ConnectivityCheckResult(boolean ok, String message, Integer httpStatus, long elapsedMs) {
        static ConnectivityCheckResult success(long elapsedMs) {
            return new ConnectivityCheckResult(true, "LLM connection successful", 200, elapsedMs);
        }

        static ConnectivityCheckResult failure(String message, Integer httpStatus, long elapsedMs) {
            return new ConnectivityCheckResult(false, message, httpStatus, elapsedMs);
        }
    }

    private LlmResponse doPost(String url, LlmCredentials credentials,
                               List<Map<String, Object>> messages, boolean reducedReasoning,
                               boolean requestJsonObject) {
        Map<String, Object> requestBody = new HashMap<>();
        requestBody.put("model", credentials.model);
        int maxTokensForCall = credentials.contextWindow;
        requestBody.put("messages", messages);
        requestBody.put("temperature", 0.0);
        requestBody.put("max_tokens", maxTokensForCall);
        boolean sendJsonObject = requestJsonObject && !jsonObjectFormatRejected;
        if (sendJsonObject) {
            requestBody.put("response_format", Map.of("type", "json_object"));
        }
        if (reducedReasoning) {
            // OpenAI-style servers read reasoning_effort; Qwen-family chat templates (vLLM/SGLang) read enable_thinking.
            if (credentials.reasoningEffort != null) {
                requestBody.put("reasoning_effort", credentials.reasoningEffort);
            }
            if (credentials.disableThinking) {
                requestBody.put("chat_template_kwargs", Map.of("enable_thinking", false));
            }
        }

        long callId = CALL_SEQ.incrementAndGet();
        int promptChars = totalPromptChars(messages);
        log.debug("[LlmApiClient] req#{} source={} POST {} model={} messages={} prompt_chars={} max_tokens={} reduced_reasoning={}",
                callId, credentials.source, url, credentials.model, messages.size(), promptChars, maxTokensForCall,
                reducedReasoning);

        long deadline = System.currentTimeMillis() + RETRY_WINDOW.toMillis();
        int attempt = 0;
        while (mayTryAgain(deadline)) {
            attempt++;
            long startedAt = System.currentTimeMillis();
            String responseJson = null;
            try {
                responseJson = llmWebClient.post()
                        .uri(url)
                        .header("Authorization", "Bearer " + credentials.apiKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .bodyValue(requestBody)
                        .retrieve()
                        .bodyToMono(String.class)
                        .timeout(Duration.ofSeconds(TIMEOUT_SECONDS))
                        .block();
                long elapsedMs = System.currentTimeMillis() - startedAt;

                if (responseJson == null) {
                    log.warn("[LlmApiClient] req#{} attempt={} elapsedMs={} HTTP 200 with null body",
                            callId, attempt, elapsedMs);
                    LlmConversationRecorder.record(messages, credentials.model, elapsedMs, attempt, "empty", "");
                    if (!mayTryAgain(deadline)) {
                        log.warn("[LlmApiClient] Empty response from LLM API after retries.");
                        return LlmResponse.empty();
                    }
                    log.warn("[LlmApiClient] Empty response from LLM API (attempt {}), retrying.", attempt);
                    sleepBeforeRetry();
                    continue;
                }

                JsonNode root = objectMapper.readTree(responseJson);
                JsonNode choices = root.path("choices");
                JsonNode message = choices.isArray() && !choices.isEmpty() ? choices.get(0).path("message") : null;
                JsonNode contentNode = message == null ? null : message.get("content");
                String rawContent = messageText(contentNode);
                String reasoningText = extraFieldText(message, "reasoning_content", "reasoning");
                String content = rawContent;
                if (!containsJsonObject(content) && containsJsonObject(reasoningText)) {
                    content = reasoningText;
                } else if (content.isBlank() && !reasoningText.isBlank()) {
                    content = reasoningText;
                }
                log.debug("[LlmApiClient] req#{} attempt={} elapsedMs={} raw_len={} finish_reason={} usage={} content_len={} content_blank={} reasoning_len={}",
                        callId, attempt, elapsedMs, responseJson.length(), finishReason(root), usageSummary(root),
                        content.length(), content.isBlank(),
                        extraFieldLen(message, "reasoning_content", "reasoning"));

                if (choices.isArray() && !choices.isEmpty()) {
                    int promptTokens = root.path("usage").path("prompt_tokens").asInt(0);
                    int completionTokens = root.path("usage").path("completion_tokens").asInt(0);
                    boolean canReduce = canReduceReasoning(credentials.reasoningEffort, credentials.disableThinking);
                    boolean alreadyLogged = false;
                    if (truncatedBeforeAnswer(finishReason(root), rawContent)) {
                        log.warn("[LlmApiClient] req#{} output budget exhausted inside reasoning before any content "
                                        + "(usage={}, reasoning_len={}, reduced_reasoning={}, can_reduce={})",
                                callId, usageSummary(root), reasoningText.length(), reducedReasoning, canReduce);
                        LlmConversationRecorder.record(messages, credentials.model, elapsedMs, attempt,
                                "truncated_before_answer", content.trim());
                        alreadyLogged = true;
                        if (!reducedReasoning && canReduce) {
                            return doPost(url, credentials, messages, true, requestJsonObject);
                        }
                        if (reducedReasoning) {
                            // Truncated thinking is not an answer; passing it on would put it into the conversation history.
                            return LlmResponse.empty();
                        }
                    }
                    if (content.isBlank()) {
                        log.warn("[LlmApiClient] req#{} HTTP 200 but empty message.content (finish_reason={}, usage={}, content_node={}, reasoning_len={})",
                                callId, finishReason(root), usageSummary(root), contentNodeType(contentNode),
                                extraFieldLen(message, "reasoning_content", "reasoning"));
                    }
                    if (canReduce && shouldRetryProseOnly(requestJsonObject, reducedReasoning, content)) {
                        log.warn("[LlmApiClient] req#{} JSON requested but content has no JSON object (finish_reason={}, content_len={}); "
                                        + "retrying with reduced reasoning",
                                callId, finishReason(root), content.length());
                        LlmConversationRecorder.record(messages, credentials.model, elapsedMs, attempt,
                                "prose_only", content.trim());
                        alreadyLogged = true;
                        LlmResponse retried = doPost(url, credentials, messages, true, requestJsonObject);
                        if (!retried.isEmpty()) {
                            return retried;
                        }
                    }
                    if (!alreadyLogged) {
                        LlmConversationRecorder.record(messages, credentials.model, elapsedMs, attempt,
                                "ok", content.trim());
                    }
                    return new LlmResponse(content.trim(), promptTokens, completionTokens);
                }

                log.warn("[LlmApiClient] req#{} no choices in LLM response (attempt {})", callId, attempt);
                LlmConversationRecorder.record(messages, credentials.model, elapsedMs, attempt,
                        "no_choices", responseJson);
                if (!mayTryAgain(deadline)) {
                    log.warn("[LlmApiClient] No choices in LLM response after retries");
                    return LlmResponse.empty();
                }
                sleepBeforeRetry();
                continue;

            } catch (WebClientResponseException e) {
                long elapsedMs = System.currentTimeMillis() - startedAt;
                int status = e.getStatusCode().value();
                log.warn("[LlmApiClient] req#{} attempt={} elapsedMs={} HTTP {}",
                        callId, attempt, elapsedMs, status);
                LlmConversationRecorder.record(messages, credentials.model, elapsedMs, attempt,
                        "http_" + status, e.getResponseBodyAsString());

                if (status == 400 && sendJsonObject && responseFormatRejected(e)) {
                    jsonObjectFormatRejected = true;
                    log.warn("[LlmApiClient] req#{} server rejected response_format=json_object; retrying with prompt-only JSON",
                            callId);
                    return doPost(url, credentials, withJsonOnlyReminder(messages), reducedReasoning, requestJsonObject);
                }

                if (!shouldRetryStatus(status)) {
                    log.warn("[LlmApiClient] Non-retryable HTTP {} from LLM API", status);
                    return LlmResponse.empty();
                }

                if (!mayTryAgain(deadline)) {
                    log.warn("[LlmApiClient] LLM API returned HTTP {} after retries", status);
                    return LlmResponse.empty();
                }
                log.warn("[LlmApiClient] LLM API returned HTTP {} (attempt {}), retrying", status, attempt);
                sleepBeforeRetry();
            } catch (Exception e) {
                long elapsedMs = System.currentTimeMillis() - startedAt;
                log.warn("[LlmApiClient] req#{} attempt={} elapsedMs={} call failed: {}: {}",
                        callId, attempt, elapsedMs, e.getClass().getSimpleName(), e.getMessage());
                LlmConversationRecorder.record(messages, credentials.model, elapsedMs, attempt,
                        e.getClass().getSimpleName(),
                        e.getMessage() == null ? "" : e.getMessage());
                if (!mayTryAgain(deadline)) {
                    return LlmResponse.empty();
                }
                sleepBeforeRetry();
            }
        }
        return LlmResponse.empty();
    }

    private static int sanitizeMaxTokens(int configured) {
        if (configured < 256) {
            return DEFAULT_MAX_TOKENS;
        }
        return configured;
    }


    private int totalPromptChars(List<Map<String, Object>> messages) {
        int total = 0;
        if (messages == null) {
            return 0;
        }
        for (Map<String, Object> message : messages) {
            Object content = message == null ? null : message.get("content");
            if (content != null) {
                total += content.toString().length();
            }
        }
        return total;
    }

    private static String finishReason(JsonNode root) {
        if (root == null) {
            return "missing";
        }
        JsonNode choiceReason = root.path("choices").path(0).path("finish_reason");
        if (choiceReason.isTextual() && !choiceReason.asText("").isBlank()) {
            return choiceReason.asText();
        }
        JsonNode rootReason = root.path("finish_reason");
        if (rootReason.isTextual() && !rootReason.asText("").isBlank()) {
            return rootReason.asText();
        }
        return "missing";
    }

    private static String usageSummary(JsonNode root) {
        if (root == null) {
            return "{prompt_tokens=0, completion_tokens=0, total_tokens=0}";
        }
        JsonNode usage = root.path("usage");
        return "{prompt_tokens=" + usage.path("prompt_tokens").asInt(0)
                + ", completion_tokens=" + usage.path("completion_tokens").asInt(0)
                + ", total_tokens=" + usage.path("total_tokens").asInt(0) + "}";
    }

    private static String contentNodeType(JsonNode content) {
        if (content == null || content.isMissingNode()) {
            return "missing";
        }
        if (content.isNull()) {
            return "null";
        }
        if (content.isTextual()) {
            return "text";
        }
        if (content.isArray()) {
            return "array";
        }
        if (content.isObject()) {
            return "object";
        }
        return content.getNodeType().name().toLowerCase();
    }

    private static int extraFieldLen(JsonNode message, String... names) {
        return extraFieldText(message, names).length();
    }

    private static String extraFieldText(JsonNode message, String... names) {
        if (message == null || !message.isObject()) {
            return "";
        }
        for (String name : names) {
            JsonNode node = message.get(name);
            if (node != null && node.isTextual() && !node.asText("").isBlank()) {
                return node.asText("");
            }
        }
        return "";
    }

    private static String messageText(JsonNode content) {
        if (content == null || content.isNull() || content.isMissingNode()) {
            return "";
        }
        if (content.isTextual()) {
            return content.asText("");
        }
        if (content.isArray()) {
            StringBuilder text = new StringBuilder();
            for (JsonNode part : content) {
                String piece = "";
                if (part.isTextual()) {
                    piece = part.asText("");
                } else if (part.isObject() && part.path("text").isTextual()) {
                    piece = part.path("text").asText("");
                }
                if (!piece.isBlank()) {
                    if (!text.isEmpty()) {
                        text.append('\n');
                    }
                    text.append(piece);
                }
            }
            return text.toString();
        }
        return content.asText("");
    }

    /**
     * Thinking models sometimes write their whole analysis into {@code content} and never emit
     * the object; with thinking disabled they usually answer with the JSON directly.
     */
    static boolean shouldRetryProseOnly(boolean requestJsonObject, boolean reducedReasoning, String content) {
        return requestJsonObject && !reducedReasoning && content != null && !content.isBlank()
                && !containsParsableJsonObject(content);
    }

    /**
     * Judged on the raw {@code content} field: thinking models put a long, cut-off reasoning trace
     * in a separate field, which would otherwise mask the empty answer.
     */
    static boolean truncatedBeforeAnswer(String finishReason, String rawContent) {
        return "length".equals(finishReason) && (rawContent == null || rawContent.isBlank());
    }

    /** Without one of these settings a "reduced reasoning" retry would resend the identical request. */
    static boolean canReduceReasoning(String reasoningEffort, boolean disableThinking) {
        return disableThinking || (reasoningEffort != null && !reasoningEffort.isBlank());
    }

    private static boolean containsParsableJsonObject(String value) {
        int attempts = 0;
        for (int i = value.indexOf('{'); i >= 0 && attempts < 64; i = value.indexOf('{', i + 1), attempts++) {
            try {
                JsonNode node = LENIENT_MAPPER.readTree(value.substring(i));
                if (node != null && node.isObject()) {
                    return true;
                }
            } catch (Exception ignored) {
                // Not an object starting here; try the next brace.
            }
        }
        return false;
    }

    private static boolean containsJsonObject(String value) {
        if (value == null) {
            return false;
        }
        int open = value.indexOf('{');
        return open >= 0 && value.indexOf('}', open + 1) > open;
    }

    private static boolean responseFormatRejected(WebClientResponseException exception) {
        String body = exception.getResponseBodyAsString();
        if (body == null || body.isBlank()) {
            return false;
        }
        String lower = body.toLowerCase(Locale.ROOT);
        return lower.contains("response_format") || lower.contains("json_object") || lower.contains("json_schema");
    }

    private boolean shouldRetryStatus(int status) {
        return status == 408 || status == 429 || status >= 500;
    }

    private static List<Map<String, Object>> withJsonOnlyReminder(List<Map<String, Object>> messages) {
        List<Map<String, Object>> augmentedMessages = new ArrayList<>(messages);
        augmentedMessages.add(Map.of(
                "role", "user",
                "content", jsonOnlyReminder(requestsFinalOnly(messages))
        ));
        return augmentedMessages;
    }

    /**
     * The forced-final turn already told the model to stop calling tools. Because the reminder
     * is appended last, anything that sounds like permission to act would reopen tool calls.
     */
    static boolean requestsFinalOnly(List<Map<String, Object>> messages) {
        String last = lastUserContent(messages).toLowerCase(Locale.ROOT);
        return last.contains("do not request any tool")
                || last.contains("do not request a tool")
                || last.contains("stop investigating")
                || last.contains("stop searching");
    }

    /** Shape-neutral on purpose: callers with different JSON shapes share this client. */
    static String jsonOnlyReminder(boolean finalOnly) {
        if (finalOnly) {
            return "RESPONSE FORMAT REQUIREMENT:\n"
                    + "Return ONLY the final JSON object, with exactly the fields and order the instructions above specify. "
                    + "No markdown, no prose, no text outside the JSON. Do not request any tool.";
        }
        return "RESPONSE FORMAT REQUIREMENT:\n"
                + "Return ONLY one valid JSON object, in one of the shapes the instructions above specify. "
                + "No markdown, no prose, no text outside the JSON.";
    }

    private static String lastUserContent(List<Map<String, Object>> messages) {
        if (messages == null) {
            return "";
        }
        for (int i = messages.size() - 1; i >= 0; i--) {
            Map<String, Object> message = messages.get(i);
            if (message != null && "user".equals(message.get("role"))) {
                Object content = message.get("content");
                return content == null ? "" : content.toString();
            }
        }
        return "";
    }

    /** Every attempt of an interrupted thread fails at once, so its caller gets no further ones. */
    private static boolean mayTryAgain(long deadline) {
        return System.currentTimeMillis() <= deadline && !Thread.currentThread().isInterrupted();
    }

    private void sleepBeforeRetry() {
        try {
            Thread.sleep(NON_200_RETRY_INTERVAL.toMillis());
        } catch (InterruptedException interruptedException) {
            Thread.currentThread().interrupt();
        }
    }

    private record LlmCredentials(Finding.Source source, String url, String apiKey, String model, int contextWindow,
                                  String reasoningEffort, boolean disableThinking) {
    }

    public record LlmResponse(String content, int promptTokens, int completionTokens) {
        public boolean isEmpty() {
            return content == null || content.isBlank();
        }

        static LlmResponse empty() {
            return new LlmResponse("", 0, 0);
        }
    }
}
