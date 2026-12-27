package com.mutidataagent.controller;

import com.mutidataagent.common.api.ApiResponse;
import com.mutidataagent.llm.LlmSettingsService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api")
public class LlmSettingsController {

    private final LlmSettingsService settingsService;

    public LlmSettingsController(LlmSettingsService settingsService) {
        this.settingsService = settingsService;
    }

    @GetMapping("/llm/settings")
    public ApiResponse<Map<String, Object>> get() {
        return ApiResponse.ok(settingsService.current());
    }

    @PutMapping("/llm/settings")
    public ResponseEntity<ApiResponse<Map<String, Object>>> put(@RequestBody Map<String, Object> body) {
        try {
            String provider = str(body.get("provider"));
            String baseUrl = str(body.get("baseUrl"));
            String apiKey = str(body.get("apiKey"));
            String model = str(body.get("model"));
            return ResponseEntity.ok(ApiResponse.ok(settingsService.update(provider, baseUrl, apiKey, model)));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(ApiResponse.fail("BAD_REQUEST", ex.getMessage()));
        }
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
