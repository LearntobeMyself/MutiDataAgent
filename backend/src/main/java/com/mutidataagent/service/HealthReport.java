package com.mutidataagent.service;

import java.util.Map;

public record HealthReport(String status, Map<String, ComponentStatus> components) {
}
