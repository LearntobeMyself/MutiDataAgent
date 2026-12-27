package com.mutidataagent.controller;

import com.mutidataagent.common.api.ApiResponse;
import com.mutidataagent.service.HealthReport;
import com.mutidataagent.service.HealthService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class HealthController {

    private final HealthService healthService;

    public HealthController(HealthService healthService) {
        this.healthService = healthService;
    }

    @GetMapping("/health")
    public ApiResponse<HealthReport> health() {
        return ApiResponse.ok(healthService.check());
    }
}
