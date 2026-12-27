package com.mutidataagent.llm;

import com.mutidataagent.nl2sql.LlmClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LlmSettingsServiceTest {

    @TempDir
    Path tempDir;

    private LlmSettingsService service(LlmClient client, String envContent) throws Exception {
        Path env = tempDir.resolve(".env");
        if (envContent != null) {
            Files.writeString(env, envContent, StandardCharsets.UTF_8);
        }
        return new LlmSettingsService(client, env);
    }

    @Test
    void rejectsHttpBaseUrl() throws Exception {
        LlmClient client = mock(LlmClient.class);
        when(client.currentBaseUrl()).thenReturn("https://api.deepseek.com");
        when(client.currentModel()).thenReturn("deepseek-chat");
        LlmSettingsService service = service(client, null);
        assertThatThrownBy(() -> service.update("deepseek", "http://api.deepseek.com", "sk-123", "deepseek-chat"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("HTTPS");
    }

    @Test
    void rejectsNonWhitelistedBaseUrl() throws Exception {
        LlmClient client = mock(LlmClient.class);
        when(client.currentBaseUrl()).thenReturn("https://api.deepseek.com");
        when(client.currentModel()).thenReturn("deepseek-chat");
        LlmSettingsService service = service(client, null);
        assertThatThrownBy(() -> service.update("deepseek", "https://evil.example.com/v1", "sk-123", "deepseek-chat"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("白名单");
    }

    @Test
    void hostChangeWithoutKeyIsRejected() throws Exception {
        LlmClient client = mock(LlmClient.class);
        when(client.currentBaseUrl()).thenReturn("https://api.deepseek.com");
        when(client.currentModel()).thenReturn("deepseek-chat");
        LlmSettingsService service = service(client, "LLM_API_KEY=sk-stored\n");
        assertThatThrownBy(() -> service.update(
                "qwen", "https://dashscope.aliyuncs.com/compatible-mode/v1", "", "qwen-plus"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("重新输入 API Key");
    }

    @Test
    void blankKeyReusesStoredKeyWhenHostUnchanged() throws Exception {
        LlmClient client = mock(LlmClient.class);
        when(client.currentBaseUrl()).thenReturn("https://api.deepseek.com");
        when(client.currentModel()).thenReturn("deepseek-chat");
        LlmSettingsService service = service(client, "LLM_API_KEY=sk-stored\n");
        service.update("deepseek", "https://api.deepseek.com", "", "deepseek-chat");
        verify(client).reconfigure("https://api.deepseek.com", "sk-stored", "deepseek-chat");
    }

    @Test
    void firstConfigWithoutAnyKeyIsRejected() throws Exception {
        LlmClient client = mock(LlmClient.class);
        when(client.currentBaseUrl()).thenReturn("https://api.deepseek.com");
        when(client.currentModel()).thenReturn("deepseek-chat");
        LlmSettingsService service = service(client, null);
        assertThatThrownBy(() -> service.update("deepseek", "https://api.deepseek.com", "", "deepseek-chat"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("首次配置必填");
    }
}