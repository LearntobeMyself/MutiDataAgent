package com.mutidataagent.trace;

import java.util.List;

public record ExecutionTrace(
        String requestId,
        String type,
        String question,
        List<TraceStep> steps,
        long totalElapsedMs
) {
}
