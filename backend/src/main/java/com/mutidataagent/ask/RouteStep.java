package com.mutidataagent.ask;

import java.util.Map;

public record RouteStep(String name, String status, Map<String, Object> details) {
}
