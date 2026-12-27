package com.mutidataagent.nl2sql;

import com.mutidataagent.nl2sql.schema.SchemaCatalog;
import com.mutidataagent.nl2sql.schema.SchemaLinker;
import com.mutidataagent.trace.TraceStep;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class Nl2SqlTraceTest {

    @Mock
    private LlmClient llmClient;

    @Mock
    private SqlExecutor sqlExecutor;

    private Nl2SqlService service;

    @BeforeEach
    void setUp() {
        SchemaCatalog catalog = new SchemaCatalog();
        service = new Nl2SqlService(llmClient, new SchemaLinker(catalog), catalog, sqlExecutor, new QuestionRewriter(), 100, 1000);
    }

    @Test
    void normalQuestionIncludesTrace() throws Exception {
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(anyString())).thenReturn("SELECT COUNT(*) AS artistCount FROM Artist");
        when(sqlExecutor.execute(anyString())).thenReturn(
                new SqlExecutor.QueryResult(List.of(Map.of("artistCount", 275)), 1));

        Nl2SqlResponse response = service.ask("有多少位艺术家？");

        assertThat(response.error()).isNull();
        assertThat(response.trace().type()).isEqualTo("SQL");
        assertThat(response.trace().requestId()).isNotBlank();
        assertThat(status(response, "Question Rewrite")).isEqualTo("SUCCESS");
        assertThat(status(response, "Schema Linking")).isEqualTo("SUCCESS");
        assertThat(status(response, "Unknown Field Check")).isEqualTo("SUCCESS");
        assertThat(status(response, "SQL Generation")).isEqualTo("SUCCESS");
        assertThat(step(response, "SQL Generation").details()).containsKey("generatedSql");
        assertThat(status(response, "SQL Guard")).isEqualTo("SUCCESS");
        assertThat(step(response, "SQL Guard").details()).containsEntry("allowed", true);
        assertThat(status(response, "SQL Execution")).isEqualTo("SUCCESS");
        assertThat(step(response, "SQL Execution").details()).containsEntry("rowCount", 1);
    }

    @Test
    void typoIsRewrittenBeforeSchemaLinking() throws Exception {
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(anyString())).thenReturn("SELECT COUNT(*) AS artistCount FROM Artist");
        when(sqlExecutor.execute(anyString())).thenReturn(
                new SqlExecutor.QueryResult(List.of(Map.of("artistCount", 275)), 1));

        Nl2SqlResponse response = service.ask("一共有多少位艺术加？");

        assertThat(response.error()).isNull();
        assertThat(step(response, "Question Rewrite").details())
                .containsEntry("original", "一共有多少位艺术加？")
                .containsEntry("rewritten", "一共有多少位艺术家？");
        assertThat(response.linkedTables()).contains("Artist");
    }

    @Test
    void destructiveQuestionSkipsGenerationAndExecution() throws Exception {
        Nl2SqlResponse response = service.ask("删除所有艺术家");

        assertThat(response.error()).contains("只读查询");
        assertThat(status(response, "Question")).isEqualTo("SUCCESS");
        assertThat(status(response, "ReadOnlyQuestionGuard")).isEqualTo("REJECTED");
        assertThat(status(response, "SQL Generation")).isEqualTo("SKIPPED");
        assertThat(status(response, "SQL Execution")).isEqualTo("SKIPPED");
        verify(llmClient, never()).complete(anyString());
        verify(sqlExecutor, never()).execute(anyString());
    }

    @Test
    void llmTimeoutKeepsSchemaLinkAndDoesNotLeakUrl() throws Exception {
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(anyString())).thenThrow(new RuntimeException(
                "request to https://api.example.com/v1/chat/completions timed out"));

        Nl2SqlResponse response = service.ask("有多少位艺术家？");

        assertThat(response.error()).isEqualTo("模型响应超时");
        assertThat(response.error()).doesNotContain("http").doesNotContain("example.com");
        assertThat(response.linkedTables()).contains("Artist");
        assertThat(response.linkReasons()).isNotEmpty();
        assertThat(status(response, "Schema Linking")).isEqualTo("SUCCESS");
        assertThat(status(response, "SQL Generation")).isEqualTo("ERROR");
        assertThat(step(response, "SQL Generation").details()).containsEntry("reason", "模型响应超时");
        assertThat(status(response, "SQL Guard")).isEqualTo("SKIPPED");
        assertThat(status(response, "SQL Execution")).isEqualTo("SKIPPED");
        assertThat(status(response, "Answer")).isEqualTo("ERROR");
        verify(sqlExecutor, never()).execute(anyString());
    }

    @Test
    void emptyLlmResponseKeepsSchemaLink() throws Exception {
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(anyString())).thenThrow(new IllegalStateException("LLM returned empty response"));

        Nl2SqlResponse response = service.ask("有多少位艺术家？");

        assertThat(response.error()).isEqualTo("模型没有返回内容");
        assertThat(response.linkedTables()).contains("Artist");
        assertThat(status(response, "Schema Linking")).isEqualTo("SUCCESS");
        assertThat(status(response, "SQL Generation")).isEqualTo("ERROR");
        assertThat(status(response, "SQL Guard")).isEqualTo("SKIPPED");
        assertThat(status(response, "SQL Execution")).isEqualTo("SKIPPED");
        assertThat(status(response, "Answer")).isEqualTo("ERROR");
        verify(sqlExecutor, never()).execute(anyString());
    }

    @Test
    void sqlGuardRejectionDoesNotMarkExecutionAsSuccess() throws Exception {
        Nl2SqlResponse response = service.executeGuardedSql("DELETE FROM Artist");

        assertThat(response.error()).isNotBlank();
        assertThat(status(response, "SQL Guard")).isEqualTo("REJECTED");
        assertThat(step(response, "SQL Guard").details()).containsEntry("allowed", false);
        assertThat(step(response, "SQL Guard").details()).containsKey("reason");
        assertThat(step(response, "Answer").details()).containsKey("reason");
        assertThat(status(response, "SQL Execution")).isEqualTo("SKIPPED");
        assertThat(status(response, "Answer")).isNotEqualTo("SUCCESS");
        verify(sqlExecutor, never()).execute(anyString());
    }

    private TraceStep step(Nl2SqlResponse response, String name) {
        return response.trace().steps().stream()
                .filter(item -> item.name().equals(name))
                .findFirst()
                .orElseThrow();
    }

    private String status(Nl2SqlResponse response, String name) {
        return step(response, name).status();
    }
}
