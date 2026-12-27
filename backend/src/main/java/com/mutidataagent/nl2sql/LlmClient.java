package com.mutidataagent.nl2sql;

import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.model.output.TokenUsage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;

@Component
public class LlmClient {

    private static final Logger log = LoggerFactory.getLogger(LlmClient.class);

    private volatile ChatModel chatModel;
    private volatile String baseUrl = "";
    private volatile String model = "";
    private volatile boolean apiKeyConfigured;
    private volatile String apiKey = "";
    private final ThreadLocal<TokenUsage> lastUsage = new ThreadLocal<>();

    public LlmClient(
            @Value("${llm.base-url:}") String baseUrl,
            @Value("${llm.api-key:}") String apiKey,
            @Value("${llm.model:}") String model) {
        reconfigure(baseUrl, apiKey, model);
    }

    public synchronized void reconfigure(String baseUrl, String apiKey, String model) {
        this.baseUrl = baseUrl == null ? "" : baseUrl.trim();
        this.model = model == null ? "" : model.trim();
        String key = apiKey == null ? "" : apiKey.trim();
        this.apiKeyConfigured = !key.isBlank();
        this.apiKey = key;
        if (isBlank(this.baseUrl) || key.isBlank() || isBlank(this.model)) {
            log.warn("LLM is not configured. Set LLM_BASE_URL, LLM_API_KEY, LLM_MODEL (or use /api/llm/settings)");
            this.chatModel = null;
            return;
        }
        this.chatModel = OpenAiChatModel.builder()
                .baseUrl(this.baseUrl)
                .apiKey(key)
                .modelName(this.model)
                .temperature(0.0)
                .timeout(Duration.ofSeconds(60))
                .maxRetries(0)
                .logRequests(false)
                .logResponses(false)
                .build();
        log.info("LLM client ready providerBase={} model={} keyConfigured={}",
                this.baseUrl, this.model, true);
    }

    public String currentBaseUrl() {
        return baseUrl;
    }

    public String currentModel() {
        return model;
    }

    public boolean hasApiKey() {
        return apiKeyConfigured;
    }

    public boolean isConfigured() {
        return chatModel != null;
    }

    public String complete(String prompt) {
        ChatResponse response = chat(ChatRequest.builder().messages(UserMessage.from(prompt)).build());
        lastUsage.set(response.tokenUsage());
        String text = response.aiMessage().text();
        if (text == null || text.isBlank()) {
            throw new IllegalStateException("LLM returned empty response");
        }
        return text;
    }

    public Integer lastInputTokens() {
        TokenUsage usage = lastUsage.get();
        if (usage == null) {
            return null;
        }
        return usage.inputTokenCount();
    }

    public ChatResponse chat(ChatRequest request) {
        ChatModel modelRef = chatModel;
        if (modelRef == null) {
            throw new IllegalStateException("LLM_NOT_CONFIGURED");
        }
        ChatResponse response = modelRef.chat(request);
        if (response == null || response.aiMessage() == null) {
            throw new IllegalStateException("LLM returned empty response");
        }
        return response;
    }

    public static String maskKey(String key) {
        if (key == null || key.isBlank()) {
            return "";
        }
        String trimmed = key.trim();
        if (trimmed.length() <= 8) {
            return "****";
        }
        return trimmed.substring(0, 3) + "****" + trimmed.substring(trimmed.length() - 4);
    }


    /**
     * OpenAI-compatible {@code /chat/completions} with {@code stream=true}.
     * Invokes {@code onToken} for each content delta. Falls back to {@link #complete(String)}
     * when the provider rejects streaming.
     */
    public String streamComplete(String prompt, java.util.function.Consumer<String> onToken) {
        if (!isConfigured()) {
            throw new IllegalStateException("LLM_NOT_CONFIGURED");
        }
        try {
            return streamCompleteHttp(prompt, onToken);
        } catch (Exception ex) {
            log.warn("LLM stream failed, falling back to non-stream: {}", ex.toString());
            String text = complete(prompt);
            if (onToken != null && text != null && !text.isBlank()) {
                onToken.accept(text);
            }
            return text;
        }
    }

    private String streamCompleteHttp(String prompt, java.util.function.Consumer<String> onToken) throws Exception {
        String root = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        String url = root + "/chat/completions";
        String payload = "{\"model\":" + jsonString(model)
                + ",\"stream\":true,\"temperature\":0,\"messages\":[{\"role\":\"user\",\"content\":"
                + jsonString(prompt == null ? "" : prompt) + "}]}";
        java.net.http.HttpRequest request = java.net.http.HttpRequest.newBuilder(java.net.URI.create(url))
                .timeout(Duration.ofSeconds(90))
                .header("Authorization", "Bearer " + apiKey)
                .header("Content-Type", "application/json")
                .header("Accept", "text/event-stream")
                .POST(java.net.http.HttpRequest.BodyPublishers.ofString(payload))
                .build();
        java.net.http.HttpClient client = java.net.http.HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .build();
        java.net.http.HttpResponse<java.io.InputStream> response = client.send(
                request, java.net.http.HttpResponse.BodyHandlers.ofInputStream());
        if (response.statusCode() >= 400) {
            throw new IllegalStateException("LLM stream HTTP " + response.statusCode());
        }
        StringBuilder full = new StringBuilder();
        try (java.io.BufferedReader reader = new java.io.BufferedReader(
                new java.io.InputStreamReader(response.body(), java.nio.charset.StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank() || !line.startsWith("data:")) {
                    continue;
                }
                String data = line.substring(5).trim();
                if ("[DONE]".equals(data)) {
                    break;
                }
                String delta = extractDelta(data);
                if (delta != null && !delta.isEmpty()) {
                    full.append(delta);
                    if (onToken != null) {
                        onToken.accept(delta);
                    }
                }
            }
        }
        if (full.isEmpty()) {
            throw new IllegalStateException("LLM stream returned empty response");
        }
        return full.toString();
    }

    private static String extractDelta(String json) {
        int key = json.indexOf("\"content\"");
        if (key < 0) {
            return null;
        }
        int colon = json.indexOf(':', key);
        if (colon < 0) {
            return null;
        }
        int i = colon + 1;
        while (i < json.length() && Character.isWhitespace(json.charAt(i))) {
            i++;
        }
        if (i >= json.length() || json.charAt(i) == 'n') {
            return null; // null
        }
        if (json.charAt(i) != '"') {
            return null;
        }
        StringBuilder out = new StringBuilder();
        for (int j = i + 1; j < json.length(); j++) {
            char c = json.charAt(j);
            if (c == '\\' && j + 1 < json.length()) {
                char n = json.charAt(++j);
                switch (n) {
                    case 'n' -> out.append('\n');
                    case 't' -> out.append('\t');
                    case 'r' -> out.append('\r');
                    case '"' -> out.append('"');
                    case '\\' -> out.append('\\');
                    case 'u' -> {
                        if (j + 4 < json.length()) {
                            out.append((char) Integer.parseInt(json.substring(j + 1, j + 5), 16));
                            j += 4;
                        }
                    }
                    default -> out.append(n);
                }
                continue;
            }
            if (c == '"') {
                break;
            }
            out.append(c);
        }
        return out.toString();
    }

    private static String jsonString(String value) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '"' -> sb.append("\\\"");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.append('"').toString();
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
