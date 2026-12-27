package com.mutidataagent.llm;

import com.mutidataagent.nl2sql.LlmClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Service
public class LlmSettingsService {

    private static final Logger log = LoggerFactory.getLogger(LlmSettingsService.class);

    public static final List<Map<String, String>> PROVIDERS = List.of(
            Map.of("id", "deepseek", "name", "DeepSeek", "baseUrl", "https://api.deepseek.com", "defaultModel", "deepseek-chat"),
            Map.of("id", "qwen", "name", "通义千问 / Qwen", "baseUrl", "https://dashscope.aliyuncs.com/compatible-mode/v1", "defaultModel", "qwen-plus"),
            Map.of("id", "zhipu", "name", "智谱 GLM", "baseUrl", "https://open.bigmodel.cn/api/paas/v4", "defaultModel", "glm-4-flash"),
            Map.of("id", "baichuan", "name", "百川", "baseUrl", "https://api.baichuan-ai.com/v1", "defaultModel", "Baichuan4"),
            Map.of("id", "moonshot", "name", "Moonshot / Kimi", "baseUrl", "https://api.moonshot.cn/v1", "defaultModel", "moonshot-v1-8k"),
            Map.of("id", "doubao", "name", "豆包 / 火山方舟", "baseUrl", "https://ark.cn-beijing.volces.com/api/v3", "defaultModel", "doubao-pro-32k")
    );

    private final LlmClient llmClient;
    private final Path envFile;
    private volatile String provider = "deepseek";
    private volatile String storedApiKey = "";

    @Autowired
    public LlmSettingsService(LlmClient llmClient) {
        this(llmClient, canonicalEnvFile());
    }

    LlmSettingsService(LlmClient llmClient, Path envFile) {
        this.llmClient = llmClient;
        this.envFile = envFile;
        Map<String, String> env = readEnvMap();
        if (env.containsKey("LLM_PROVIDER") && !env.get("LLM_PROVIDER").isBlank()) {
            this.provider = env.get("LLM_PROVIDER").trim().toLowerCase(Locale.ROOT);
        }
        if (env.containsKey("LLM_API_KEY")) {
            this.storedApiKey = env.get("LLM_API_KEY");
        }
    }

    public Map<String, Object> current() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("provider", provider);
        data.put("baseUrl", llmClient.currentBaseUrl());
        data.put("model", llmClient.currentModel());
        data.put("apiKeyConfigured", llmClient.hasApiKey());
        data.put("apiKeyMasked", LlmClient.maskKey(storedApiKey));
        data.put("configured", llmClient.isConfigured());
        data.put("providers", PROVIDERS);
        return data;
    }

    public Map<String, Object> update(String providerId, String baseUrl, String apiKey, String model) {
        String nextProvider = providerId == null || providerId.isBlank() ? provider : providerId.trim().toLowerCase(Locale.ROOT);
        String nextBase = normalizeBase(baseUrl);
        String nextModel = model == null ? "" : model.trim();
        String nextKey = apiKey == null ? "" : apiKey.trim();
        if (nextBase.isBlank() || nextModel.isBlank()) {
            throw new IllegalArgumentException("baseUrl 与 model 不能为空");
        }
        if (!nextBase.toLowerCase(Locale.ROOT).startsWith("https://")) {
            throw new IllegalArgumentException("baseUrl 只允许 HTTPS");
        }
        if (!isWhitelistedBase(nextBase)) {
            throw new IllegalArgumentException("baseUrl 不在受支持的供应商白名单内");
        }
        String currentHost = hostOf(llmClient.currentBaseUrl());
        String nextHost = hostOf(nextBase);
        boolean hostChanged = !currentHost.isEmpty() && !currentHost.equals(nextHost);
        if (nextKey.isBlank()) {
            if (hostChanged) {
                throw new IllegalArgumentException("切换供应商/域名后必须重新输入 API Key");
            }
            nextKey = storedApiKey;
        }
        if (nextKey.isBlank()) {
            throw new IllegalArgumentException("请提供 API Key（首次配置必填）");
        }

        llmClient.reconfigure(nextBase, nextKey, nextModel);
        this.provider = nextProvider;
        this.storedApiKey = nextKey;
        persistEnv(nextProvider, nextBase, nextKey, nextModel);
        log.info("LLM settings updated provider={} base={} model={} keyConfigured={}",
                nextProvider, nextBase, nextModel, true);
        return current();
    }

    private void persistEnv(String providerId, String baseUrl, String apiKey, String model) {
        try {
            Map<String, String> values = readEnvMap(envFile);
            values.put("LLM_PROVIDER", providerId);
            values.put("LLM_BASE_URL", baseUrl);
            values.put("LLM_API_KEY", apiKey);
            values.put("LLM_MODEL", model);
            List<String> lines = new ArrayList<>();
            lines.add("# MutiDataAgent LLM settings — do not commit secrets");
            for (Map.Entry<String, String> e : values.entrySet()) {
                lines.add(e.getKey() + "=" + e.getValue());
            }
            Files.write(envFile, lines, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException("无法写入 LLM 配置到 " + envFile, ex);
        }
    }

    static Path canonicalEnvFile() {
        Path dir = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        for (int i = 0; i < 5 && dir != null; i++) {
            if (Files.isRegularFile(dir.resolve(".env.example")) || Files.isRegularFile(dir.resolve("docker-compose.yml"))) {
                return dir.resolve(".env");
            }
            dir = dir.getParent();
        }
        return Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize().resolve(".env");
    }

    private static String hostOf(String url) {
        if (url == null || url.isBlank()) {
            return "";
        }
        try {
            String host = java.net.URI.create(url.trim()).getHost();
            return host == null ? "" : host;
        } catch (IllegalArgumentException ex) {
            return "";
        }
    }

    private static String normalizeBase(String url) {
        if (url == null) {
            return "";
        }
        String trimmed = url.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static boolean isWhitelistedBase(String baseUrl) {
        String norm = normalizeBase(baseUrl);
        for (Map<String, String> provider : PROVIDERS) {
            if (norm.equals(provider.get("baseUrl"))) {
                return true;
            }
        }
        return false;
    }

    private Map<String, String> readEnvMap() {
        return readEnvMap(envFile);
    }

    private Map<String, String> readEnvMap(Path envFile) {
        Map<String, String> values = new LinkedHashMap<>();
        if (envFile == null || !Files.isRegularFile(envFile)) {
            return values;
        }
        try {
            for (String raw : Files.readAllLines(envFile, StandardCharsets.UTF_8)) {
                String line = raw.trim();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                int eq = line.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                values.put(line.substring(0, eq).trim(), line.substring(eq + 1).trim());
            }
        } catch (IOException ignored) {
            // keep empty
        }
        return values;
    }
}
