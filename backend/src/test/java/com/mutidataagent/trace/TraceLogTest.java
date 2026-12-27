package com.mutidataagent.trace;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TraceLogTest {

    @Test
    void createsARequestTrace() {
        ExecutionTrace trace = TraceLog.start("RAG", "游客可以查询什么？").finish(12);
        assertThat(trace.requestId()).isNotBlank();
        assertThat(trace.type()).isEqualTo("RAG");
        assertThat(trace.question()).isEqualTo("游客可以查询什么？");
        assertThat(trace.steps()).isEmpty();
        assertThat(trace.totalElapsedMs()).isEqualTo(12);
    }

    @Test
    void appendsStepsInOrder() {
        TraceLog log = TraceLog.start("SQL", "有多少位艺术家？");
        log.step("Question", TraceLog.SUCCESS, 1, Map.of());
        log.step("Schema Linking", TraceLog.SUCCESS, 4, Map.of("tables", java.util.List.of("Artist")));
        ExecutionTrace trace = log.finish(5);
        assertThat(trace.steps()).extracting(TraceStep::name).containsExactly("Question", "Schema Linking");
        assertThat(trace.steps().get(1).status()).isEqualTo(TraceLog.SUCCESS);
        assertThat(trace.steps().get(1).elapsedMs()).isEqualTo(4);
        assertThat(trace.steps().get(1).details()).containsEntry("tables", java.util.List.of("Artist"));
    }
}
