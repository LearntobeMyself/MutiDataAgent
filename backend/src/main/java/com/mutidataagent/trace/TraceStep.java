package com.mutidataagent.trace;

import java.util.Map;

public record TraceStep(
        String name,
        String status,
        long elapsedMs,
        Map<String, Object> details
) {
}
