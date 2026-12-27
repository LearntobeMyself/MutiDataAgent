package com.mutidataagent.tool;

import com.mutidataagent.nl2sql.Nl2SqlResponse;
import com.mutidataagent.rag.DocumentIngestResponse;
import com.mutidataagent.rag.DocumentIngestService;
import com.mutidataagent.rag.NoticeFixture;
import com.mutidataagent.rag.query.RagAnswer;
import com.mutidataagent.rag.store.DocumentChunkStore;
import com.mutidataagent.trace.TraceStep;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class ToolTest {

    @Autowired
    private SqlTool sqlTool;

    @Autowired
    private RagTool ragTool;

    @Autowired
    private DocumentIngestService documentIngestService;

    @Autowired
    private DocumentChunkStore documentChunkStore;

    @Test
    void namesAreDistinctAndDescriptionsArePresent() {
        assertThat(sqlTool.name()).isNotBlank();
        assertThat(ragTool.name()).isNotBlank();
        assertThat(sqlTool.name()).isNotEqualTo(ragTool.name());
        assertThat(sqlTool.description()).isNotBlank();
        assertThat(ragTool.description()).isNotBlank();
    }

    @Test
    @Tag("integration")
    void sqlToolRunsTheExistingNl2SqlChain() {
        ToolResult result = sqlTool.execute("有多少位艺术家？");

        assertThat(result.toolName()).isEqualTo("sql");
        assertThat(result.success()).isTrue();
        assertThat(result.errorMessage()).isNull();
        Nl2SqlResponse sql = (Nl2SqlResponse) result.data();
        assertThat(sql.sql()).containsIgnoringCase("Artist");
        assertThat(sql.rowCount()).isEqualTo(1);
        assertThat(firstNumber(sql)).isEqualTo(275);
    }

    @Test
    @Tag("integration")
    void ragToolRunsTheExistingRagChain() throws Exception {
        DocumentIngestResponse stored = documentIngestService.ingest(NoticeFixture.FILE_NAME, NoticeFixture.bytes());
        assertThat(stored.error()).isNull();
        try {
            ToolResult result = ragTool.execute(NoticeFixture.QUESTION);

            assertThat(result.toolName()).isEqualTo("rag");
            assertThat(result.success()).isTrue();
            assertThat(result.errorMessage()).isNull();
            RagAnswer rag = (RagAnswer) result.data();
            assertThat(rag.answer()).contains(NoticeFixture.TOKEN);
            assertThat(rag.sources()).anyMatch(source ->
                    NoticeFixture.FILE_NAME.equals(source.documentName()) && source.page() == 1);
        } finally {
            documentChunkStore.deleteDocument(stored.documentId());
        }
    }

    @Test
    void sqlToolStillRejectsDestructiveQuestions() {
        ToolResult result = sqlTool.execute("删除所有艺术家");

        assertThat(result.toolName()).isEqualTo("sql");
        assertThat(result.success()).isFalse();
        assertThat(result.errorMessage()).contains("仅支持只读查询");
        Nl2SqlResponse sql = (Nl2SqlResponse) result.data();
        assertThat(sql.sql()).isBlank();
        assertThat(sql.rows()).isEmpty();
        assertThat(status(sql, "ReadOnlyQuestionGuard")).isEqualTo("REJECTED");
        assertThat(status(sql, "SQL Execution")).isEqualTo("SKIPPED");
    }

    private int firstNumber(Nl2SqlResponse sql) {
        Map<String, Object> row = sql.rows().get(0);
        Object value = row.values().iterator().next();
        if (value instanceof Number number) {
            return number.intValue();
        }
        return Integer.parseInt(String.valueOf(value));
    }

    private String status(Nl2SqlResponse sql, String name) {
        return sql.trace().steps().stream()
                .filter(step -> step.name().equals(name))
                .map(TraceStep::status)
                .findFirst()
                .orElseThrow();
    }
}
