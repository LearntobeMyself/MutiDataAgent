package com.mutidataagent.trace;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class TraceLog {

    public static final String SUCCESS = "SUCCESS";
    public static final String REJECTED = "REJECTED";
    public static final String SKIPPED = "SKIPPED";
    public static final String ERROR = "ERROR";

    private final String requestId = UUID.randomUUID().toString();
    private final String type;
    private final String question;
    private final List<TraceStep> steps = new ArrayList<>();

    private TraceLog(String type, String question) {
        this.type = type;
        this.question = question == null ? "" : question;
    }

    public static TraceLog start(String type, String question) {
        return new TraceLog(type, question);
    }

    public void step(String name, String status, long elapsedMs, Map<String, Object> details) {
        Map<String, Object> copy = new LinkedHashMap<>();
        if (details != null) {
            copy.putAll(details);
        }
        steps.add(new TraceStep(name, status, elapsedMs, copy));
    }

    public boolean has(String name) {
        return steps.stream().anyMatch(step -> step.name().equals(name));
    }

    public void fillSkipped(List<String> names) {
        for (String name : names) {
            if (!has(name)) {
                step(name, SKIPPED, 0, Map.of());
            }
        }
    }

    public ExecutionTrace finish(long totalElapsedMs) {
        return new ExecutionTrace(requestId, type, question, List.copyOf(steps), totalElapsedMs);
    }
}
