package com.mutidataagent.ask;

import com.mutidataagent.intent.IntentType;
import com.mutidataagent.nl2sql.Nl2SqlResponse;
import com.mutidataagent.rag.DocumentIngestResponse;
import com.mutidataagent.rag.DocumentIngestService;
import com.mutidataagent.rag.NoticeFixture;
import com.mutidataagent.rag.query.RagAnswer;
import com.mutidataagent.rag.store.DocumentChunkStore;
import com.mutidataagent.tool.ToolRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class AskRouteTest {

    @Autowired
    private AskService askService;

    @Autowired
    private DocumentIngestService documentIngestService;

    @Autowired
    private DocumentChunkStore documentChunkStore;

    @Autowired
    private MockMvc mockMvc;

    @MockitoSpyBean
    private com.mutidataagent.nl2sql.Nl2SqlService nl2SqlService;

    @MockitoSpyBean
    private com.mutidataagent.rag.query.RagQueryService ragQueryService;

    @MockitoSpyBean
    private ToolRegistry toolRegistry;

    @BeforeEach
    void resetSpies() {
        clearInvocations(nl2SqlService, ragQueryService, toolRegistry);
    }

    @Test
    @Tag("integration")
    void sqlQuestionUsesTheExistingNl2SqlService() {
        AskResponse response = askService.ask("一共有多少位艺术家？");

        assertThat(response.intent()).isEqualTo(IntentType.SQL);
        assertThat(response.confidence()).isBetween(0.0, 1.0);
        assertThat(response.reason()).isNotBlank();
        assertThat(response.result()).isInstanceOf(Nl2SqlResponse.class);
        Nl2SqlResponse sql = (Nl2SqlResponse) response.result();
        assertThat(sql.error()).isNull();
        assertThat(sql.sql()).containsIgnoringCase("Artist");
        assertThat(sql.rowCount()).isEqualTo(1);
        assertThat(firstNumber(sql)).isEqualTo(275);
        assertThat(sql.trace()).isNotNull();
        assertThat(sql.trace().type()).isEqualTo("SQL");
        assertThat(selectedTool(response)).isEqualTo("sql");
        verify(toolRegistry).get("sql");
        verify(nl2SqlService).ask("一共有多少位艺术家？");
        verify(ragQueryService, never()).ask(anyString());
        assertThat(response.route()).extracting(RouteStep::name).contains("Tool Calling", "SQL");
        assertThat(response.answer()).isNotBlank();
    }

    @Test
    @Tag("integration")
    void ragQuestionUsesTheExistingRagService() throws Exception {
        DocumentIngestResponse stored = storeNotice();
        try {
            AskResponse response = askService.ask(NoticeFixture.QUESTION);

            assertThat(response.intent()).isEqualTo(IntentType.RAG);
            assertThat(response.answer()).isNotBlank();
            assertThat(response.result()).isInstanceOf(RagAnswer.class);
            RagAnswer rag = (RagAnswer) response.result();
            assertThat(rag.error()).isNull();
            assertThat(rag.sources()).anyMatch(source ->
                    NoticeFixture.FILE_NAME.equals(source.documentName())
                            && source.page() == 1
                            && source.aboveThreshold());
            assertThat(selectedTool(response)).isEqualTo("rag");
            verify(toolRegistry).get("rag");
            verify(ragQueryService).ask(NoticeFixture.QUESTION);
            verify(nl2SqlService, never()).ask(anyString());
        } finally {
            documentChunkStore.deleteDocument(stored.documentId());
        }
    }

    @Test
    void destructiveQuestionIsRejectedBeforeClarificationOrTools() {
        AskResponse response = askService.ask("删除所有艺术家");

        assertThat(response.intent()).isEqualTo(IntentType.SQL);
        assertThat(response.answer()).contains("仅支持只读查询");
        assertThat(response.answer()).doesNotContain("口径");
        assertThat(response.clarification()).isNull();
        assertThat(response.result()).isNull();
        assertThat(response.toolResults()).isEmpty();
        assertThat(response.route()).anyMatch(step ->
                "ReadOnlyQuestionGuard".equals(step.name()) && "REJECTED".equals(step.status()));
        verify(toolRegistry, never()).get(anyString());
        verify(nl2SqlService, never()).ask(anyString());
        verify(ragQueryService, never()).ask(anyString());
    }

    @Test
    @Tag("integration")
    void askNl2SqlAndRagEndpointsStillRespond() throws Exception {
        String ask = postJson("/api/ask", "有多少位艺术家？");
        assertThat(ask).contains("\"intent\":\"SQL\"");
        assertThat(ask).contains("\"tool\":\"sql\"");
        assertThat(ask).contains("275");

        String nl2sql = postJson("/api/nl2sql", "有多少位艺术家？");
        assertThat(nl2sql).contains("275");
        assertThat(nl2sql).containsIgnoringCase("Artist");

        DocumentIngestResponse stored = storeNotice();
        try {
            String rag = postJson("/api/rag/ask", NoticeFixture.QUESTION);
            assertThat(rag).contains(NoticeFixture.FILE_NAME);
            assertThat(rag).contains(NoticeFixture.TOKEN);
            assertThat(rag).contains("\"page\":1");
        } finally {
            documentChunkStore.deleteDocument(stored.documentId());
        }
    }

    private DocumentIngestResponse storeNotice() {
        DocumentIngestResponse stored = documentIngestService.ingest(NoticeFixture.FILE_NAME, NoticeFixture.bytes());
        assertThat(stored.error()).isNull();
        assertThat(stored.documentId()).isNotBlank();
        return stored;
    }

    private String postJson(String path, String question) throws Exception {
        return mockMvc.perform(post(path)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"" + question + "\"}"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
    }

    private String selectedTool(AskResponse response) {
        return response.route().stream()
                .filter(step -> step.name().equals("Tool Selection"))
                .map(step -> String.valueOf(step.details().get("tool")))
                .findFirst()
                .orElseThrow();
    }

    private int firstNumber(Nl2SqlResponse sql) {
        Map<String, Object> row = sql.rows().get(0);
        Object value = row.values().iterator().next();
        if (value instanceof Number number) {
            return number.intValue();
        }
        return Integer.parseInt(String.valueOf(value));
    }
}
