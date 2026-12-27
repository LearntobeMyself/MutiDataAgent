package com.mutidataagent.rag.query;

import com.mutidataagent.nl2sql.LlmClient;
import com.mutidataagent.rag.python.DocumentPythonClient;
import com.mutidataagent.rag.python.EmbeddingResponse;
import com.mutidataagent.rag.store.DocumentChunkStore;
import com.mutidataagent.rag.store.RetrievedChunk;
import com.mutidataagent.trace.TraceLog;
import com.mutidataagent.trace.TraceStep;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RagQueryTraceTest {

    @Mock
    private DocumentPythonClient pythonClient;

    @Mock
    private DocumentChunkStore chunkStore;

    @Mock
    private LlmClient llmClient;

    @Test
    void normalRequestIncludesTrace() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of(chunk(0.82)));
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn("游客可以查询景点信息。");

        RagAnswer answer = service().ask("What information can visitors query?");

        assertThat(answer.error()).isNull();
        assertThat(answer.trace().type()).isEqualTo("RAG");
        assertThat(answer.trace().requestId()).isNotBlank();
        assertThat(status(answer, "Embedding")).isEqualTo("SUCCESS");
        assertThat(status(answer, "Vector Retrieval")).isEqualTo("SUCCESS");
        assertThat(status(answer, "Threshold Filter")).isEqualTo("SUCCESS");
        assertThat(status(answer, "Evidence Gate")).isEqualTo("SUCCESS");
        assertThat(status(answer, "Semantic Evidence")).isEqualTo("SKIPPED");
        assertThat(status(answer, "LLM")).isEqualTo("SUCCESS");
        assertThat(status(answer, "Answer")).isEqualTo("SUCCESS");
        assertThat(step(answer, "Vector Retrieval").details())
                .containsEntry("topK", 5)
                .containsEntry("threshold", 0.4)
                .containsEntry("returnedCount", 1);
    }

    @Test
    void pythonFailureDoesNotLeakLocalhost() {
        when(pythonClient.embed(anyList())).thenThrow(new RuntimeException(
                "I/O error on POST request for \"http://localhost:8000/api/embedding\": Connection refused"));

        RagAnswer answer = service().ask("游客须知写了什么？");

        assertThat(answer.error()).isEqualTo("文档解析服务暂时不可用");
        assertThat(answer.error()).doesNotContain("localhost");
        assertThat(status(answer, "Embedding")).isEqualTo("ERROR");
        assertThat(status(answer, "Vector Retrieval")).isEqualTo("SKIPPED");
        assertThat(status(answer, "LLM")).isEqualTo("SKIPPED");
        assertThat(status(answer, "Answer")).isEqualTo("ERROR");
    }

    @Test
    void llmTimeoutMarksOnlyTheFailedStep() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of(chunk(0.82)));
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenThrow(new RuntimeException(
                "request to https://api.example.com/v1/chat/completions timed out"));

        RagAnswer answer = service().ask("What information can visitors query?");

        assertThat(answer.error()).isEqualTo("模型响应超时");
        assertThat(answer.error()).doesNotContain("http");
        assertThat(status(answer, "Embedding")).isEqualTo("SUCCESS");
        assertThat(status(answer, "Vector Retrieval")).isEqualTo("SUCCESS");
        assertThat(status(answer, "Threshold Filter")).isEqualTo("SUCCESS");
        assertThat(status(answer, "LLM")).isEqualTo("ERROR");
        assertThat(status(answer, "Answer")).isEqualTo("ERROR");
    }

    @Test
    void belowThresholdUnrelatedHitIsRejectedBySemanticEvidence() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of(chunk(0.13)));
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn("""
                {"supported":false,"supportingChunkIds":[],"supportingQuote":"","reason":"unrelated"}
                """);

        RagAnswer answer = service().ask("Iron Maiden 发行了多少张专辑？");

        assertThat(answer.answer()).isEqualTo(RagQueryService.INSUFFICIENT_ANSWER);
        assertThat(answer.trace()).isNotNull();
        assertThat(status(answer, "Embedding")).isEqualTo("SUCCESS");
        assertThat(status(answer, "Vector Retrieval")).isEqualTo("SUCCESS");
        assertThat(status(answer, "Threshold Filter")).isEqualTo("UNCERTAIN");
        assertThat(status(answer, "Evidence Gate")).isEqualTo("UNCERTAIN");
        assertThat(status(answer, "Semantic Evidence")).isEqualTo("REJECTED");
        assertThat(status(answer, "LLM")).isEqualTo("SKIPPED");
        assertThat(answer.refusalReason()).isEqualTo("INSUFFICIENT_EVIDENCE");
        verify(llmClient, times(1)).complete(any());
    }

    @Test
    void nearTopicWithoutTheAskedAttributeDoesNotGenerateAnAnswer() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of(chunk(0.82)));
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn("""
                {"supported":false,"supportingChunkIds":[],"supportingQuote":"","reason":"warranty is absent"}
                """);

        RagAnswer answer = service().ask("What is the warranty period of the scenic guide?");

        assertThat(answer.answer()).isEqualTo(RagQueryService.INSUFFICIENT_ANSWER);
        assertThat(answer.refusalReason()).isEqualTo("INSUFFICIENT_EVIDENCE");
        assertThat(status(answer, "Threshold Filter")).isEqualTo("SUCCESS");
        assertThat(status(answer, "Evidence Gate")).isEqualTo("UNCERTAIN");
        assertThat(status(answer, "Semantic Evidence")).isEqualTo("REJECTED");
        assertThat(status(answer, "LLM")).isEqualTo("SKIPPED");
        verify(llmClient, times(1)).complete(any());
    }

    @Test
    void crossLingualQuestionPassesOnlyWithAQuoteFromTheChunk() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of(
                chunk("speaker", "Bluetooth version: V5.0.", 0.62),
                chunk("gate", "The north gate spare key code is KB03-GATE-4418.", 0.71)));
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingQuote")) {
                return """
                        {"supported":true,"supportingChunkIds":["gate"],"supportingQuote":"The north gate spare key code is KB03-GATE-4418.","reason":"the code is stated"}
                        """;
            }
            assertThat(prompt).contains("The north gate spare key code is KB03-GATE-4418.");
            assertThat(prompt).contains("Bluetooth version");
            return "北门备用钥匙密码是 KB03-GATE-4418。原文：The north gate spare key code is KB03-GATE-4418.";
        });

        RagAnswer answer = service().ask("北门备用钥匙的密码是什么？");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).contains("KB03-GATE-4418");
        assertThat(status(answer, "Evidence Gate")).isEqualTo("UNCERTAIN");
        assertThat(status(answer, "Semantic Evidence")).isEqualTo("SUCCESS");
        assertThat(step(answer, "Semantic Evidence").details())
                .containsEntry("supportingQuote", "The north gate spare key code is KB03-GATE-4418.");
        assertThat(status(answer, "LLM")).isEqualTo("SUCCESS");
        verify(llmClient, times(2)).complete(any());
    }

    @Test
    void belowThresholdHitIsKeptWhenTheSentenceIsAlreadyThere() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of(
                chunk("line", "三人行，必有我师焉。", 0.31)));
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn("三人行，必有我师焉。");

        RagAnswer answer = service().ask("三人行怎么说？");

        assertThat(answer.answer()).contains("三人行");
        assertThat(answer.refusalReason()).isNull();
        assertThat(status(answer, "Evidence Gate")).isEqualTo("SUCCESS");
        assertThat(status(answer, "Semantic Evidence")).isEqualTo("SKIPPED");
        verify(llmClient, times(1)).complete(any());
    }

    @Test
    void belowThresholdParaphraseCanBeAdmittedBySemanticEvidence() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of(
                chunk("line", "三人行，必有我师焉。", 0.31)));
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["line"],"supportingQuote":"三人行，必有我师焉。","reason":"原句回答同行时应如何看待他人"}
                        """;
            }
            return "孔子说：“三人行，必有我师焉。”";
        });

        RagAnswer answer = service().ask("孔子认为和别人同行时应当怎样看待他人？");

        assertThat(answer.answer()).contains("必有我师");
        assertThat(answer.refusalReason()).isNull();
        assertThat(status(answer, "Threshold Filter")).isEqualTo("UNCERTAIN");
        assertThat(status(answer, "Semantic Evidence")).isEqualTo("SUCCESS");
        verify(llmClient, times(2)).complete(any());
    }

    @Test
    void unrelatedQuestionIsRejectedAfterSemanticVerification() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of(
                chunk("guide", "游客可以查询景点信息。", 0.7)));
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn("""
                {"supported":false,"supportingChunkIds":[],"supportingQuote":"","reason":"unrelated"}
                """);

        RagAnswer answer = service().ask("仓库货架的承重是多少？");

        assertThat(answer.refusalReason()).isEqualTo("INSUFFICIENT_EVIDENCE");
        assertThat(status(answer, "Evidence Gate")).isEqualTo("UNCERTAIN");
        assertThat(status(answer, "Semantic Evidence")).isEqualTo("REJECTED");
        assertThat(status(answer, "LLM")).isEqualTo("SKIPPED");
        verify(llmClient, times(1)).complete(any());
    }

    @Test
    void unsupportedNumberIsNotReturnedAsASuccessfulAnswer() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of(chunk(0.82)));
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn("景区一共有 777 个入口。");

        RagAnswer answer = service().ask("What information can visitors query?");

        assertThat(answer.answer()).isEqualTo(RagQueryService.INSUFFICIENT_ANSWER);
        assertThat(answer.answer()).doesNotContain("777");
        assertThat(answer.refusalReason()).isEqualTo(RagQueryService.UNSUPPORTED_FACT);
        assertThat(answer.grounding().fullySupported()).isFalse();
        assertThat(answer.grounding().claims())
                .anyMatch(claim -> "777".equals(claim.text())
                        && claim.status() == AtomicClaim.ClaimStatus.UNSUPPORTED);
        assertThat(status(answer, "Answer")).isEqualTo(TraceLog.REJECTED);
        assertThat(status(answer, "Fact Verification")).isEqualTo(TraceLog.REJECTED);
    }

    @Test
    void inventedChineseNameIsNotReturnedAsASuccessfulAnswer() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of(chunk(0.82)));
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn("作者是张伟。");

        RagAnswer answer = service().ask("What information can visitors query?");

        assertThat(answer.answer()).isEqualTo(RagQueryService.INSUFFICIENT_ANSWER);
        assertThat(answer.answer()).doesNotContain("张伟");
        assertThat(answer.refusalReason()).isEqualTo(RagQueryService.UNSUPPORTED_FACT);
        assertThat(status(answer, "Answer")).isEqualTo(TraceLog.REJECTED);
        assertThat(status(answer, "Fact Verification")).isEqualTo(TraceLog.REJECTED);
    }

    @Test
    void inventedNegationIsNotReturnedAsASuccessfulAnswer() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of(chunk(0.82)));
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn("没有保修期。");

        RagAnswer answer = service().ask("What information can visitors query?");

        assertThat(answer.answer()).isEqualTo(RagQueryService.INSUFFICIENT_ANSWER);
        assertThat(answer.answer()).doesNotContain("保修期");
        assertThat(answer.refusalReason()).isEqualTo(RagQueryService.UNSUPPORTED_FACT);
        assertThat(status(answer, "Answer")).isEqualTo(TraceLog.REJECTED);
        assertThat(status(answer, "Fact Verification")).isEqualTo(TraceLog.REJECTED);
    }

    @Test
    void inventedConclusionIsNotReturnedAsASuccessfulAnswer() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of(chunk(0.82)));
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn("因此景区已经关闭。");

        RagAnswer answer = service().ask("What information can visitors query?");

        assertThat(answer.answer()).isEqualTo(RagQueryService.INSUFFICIENT_ANSWER);
        assertThat(answer.answer()).doesNotContain("关闭");
        assertThat(answer.refusalReason()).isEqualTo(RagQueryService.UNSUPPORTED_FACT);
        assertThat(status(answer, "Answer")).isEqualTo(TraceLog.REJECTED);
        assertThat(status(answer, "Fact Verification")).isEqualTo(TraceLog.REJECTED);
    }

    @Test
    void inventedPlaceIsNotReturnedAsASuccessfulAnswer() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of(chunk(0.82)));
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn("位于东城。");

        RagAnswer answer = service().ask("What information can visitors query?");

        assertThat(answer.answer()).isEqualTo(RagQueryService.INSUFFICIENT_ANSWER);
        assertThat(answer.answer()).doesNotContain("东城");
        assertThat(answer.refusalReason()).isEqualTo(RagQueryService.UNSUPPORTED_FACT);
        assertThat(status(answer, "Answer")).isEqualTo(TraceLog.REJECTED);
        assertThat(status(answer, "Fact Verification")).isEqualTo(TraceLog.REJECTED);
    }

    @Test
    void groundingStepRecordsTheEvidenceChain() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of(chunk(0.82)));
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn("游客可以查询景点信息。");

        RagAnswer answer = service().ask("What information can visitors query?");

        TraceStep grounding = step(answer, "Grounding");
        assertThat(grounding.status()).isEqualTo(TraceLog.SUCCESS);
        assertThat(grounding.details()).containsKeys(
                "retrievedIds", "thresholdPassedIds", "gatePassedIds", "promptIds", "citedIds");
        List<String> promptIds = ids(grounding, "promptIds");
        List<String> gatePassedIds = ids(grounding, "gatePassedIds");
        List<String> citedIds = ids(grounding, "citedIds");
        assertThat(gatePassedIds).containsAll(promptIds);
        assertThat(promptIds).containsAll(citedIds);
    }

    @Test
    void contextExpansionHappensOnlyAfterOriginalHitPassesAndIsMarked() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of(chunk(0.55)));
        RetrievedChunk lexical = new RetrievedChunk(
                "lex", "doc-1", "scenic-guide.pdf", 5, null,
                "The best time of year to visit the park.", 0.92, Map.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt())).thenReturn(List.of(lexical));
        RetrievedChunk neighbor = new RetrievedChunk(
                "neighbor", "doc-1", "scenic-guide.pdf", 6, null,
                "Spring is the best season to visit the park.", 0.0, Map.of("contextExpansion", true));
        when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of(neighbor));
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn("The best time of year to visit the park is spring.");

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4)
                .ask("Best time of year to visit the park?");

        TraceStep context = step(answer, "Context Expansion");
        assertThat(context.status()).isEqualTo(TraceLog.SUCCESS);
        assertThat(ids(context, "contextChunkIds")).containsExactly("neighbor");

        TraceStep grounding = step(answer, "Grounding");
        assertThat(ids(grounding, "gatePassedIds")).contains("neighbor");
        assertThat(ids(grounding, "promptIds")).contains("neighbor");
        assertThat(ids(grounding, "citedIds")).doesNotContain("neighbor");
    }

    @Test
    void explicitDocumentScopeDoesNotExpandIntoHintedDocuments() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());

        RagAnswer answer = service().ask(
                "《论语·学而》里，孔子说学过的东西按时复习，是怎样的心情？",
                List.of("scenic-guide.pdf"));

        assertThat(answer.answer()).isEqualTo(RagQueryService.NO_MATCH_ANSWER);
        // 词法命中与标题扩展都被限制在显式范围内，不会并进「论语」对应的 lunyu.pdf。
        verify(chunkStore, times(1)).searchByCosine(anyList(), anyInt(), eq(List.of("scenic-guide.pdf")));
        verify(chunkStore).searchLexical(anyList(), anyList(), eq(List.of("scenic-guide.pdf")), anyInt());
    }

    @Test
    void explicitScopeDropsChunksThatBelongToAnotherDocument() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        RetrievedChunk outside = new RetrievedChunk(
                "lunyu", "doc-2", "lunyu.pdf", 1, null,
                "学而时习之，不亦说乎。位于东城。", 0.99, Map.of());
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of(outside, chunk(0.9)));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of(outside));
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn("游客可以查询景点信息。");

        RagAnswer answer = service().ask("What information can visitors query?", List.of("scenic-guide.pdf"));

        assertThat(answer.answer()).doesNotContain("学而时习之").doesNotContain("东城");
        assertThat(answer.sources()).extracting(RagSource::documentName).contains("scenic-guide.pdf").doesNotContain("lunyu.pdf");
        ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
        verify(llmClient, times(1)).complete(prompt.capture());
        assertThat(prompt.getValue()).doesNotContain("lunyu.pdf").doesNotContain("学而时习之");
    }

    @Test
    void translatedConclusionKeepsTheCitedSentence() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of(chunk(
                "term",
                "He shall hold his Office during the Term of four Years, and, together with the Vice President chosen for the same Term, be elected, as follows.",
                0.92)));
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn(
                "\"因此，美国总统任期为四年。\" 原文：\"Term of four Years\"");

        RagAnswer answer = service().ask(
                "According to the United States Constitution, how long is the President's term of office?");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).contains("four Years");
        assertThat(answer.answer()).doesNotContain("因此");
    }

    @Test
    void termQuestionKeepsTheCitedTermSpan() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of(chunk(
                "term",
                "He shall hold his Office during the Term of four Years, and, together with the Vice President chosen for the same Term, be elected, as follows.",
                0.92)));
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn("The term is 4 years. 因此，美国总统任期为四年。");

        RagAnswer answer = service().ask(
                "According to the United States Constitution, how long is the President's term of office?");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).isEqualTo("Term of four Years");
        assertThat(answer.answer()).doesNotContain("4");
        assertThat(answer.answer()).doesNotContain("因此");
    }

    @Test
    void chinesePresidentTermKeepsTheCitedSpan() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of(
                new RetrievedChunk(
                        "census-term", "doc-u", "us-constitution.pdf", 1, null,
                        "The actual Enumeration shall be made within three Years after the first Meeting, and within every subsequent Term of ten Years.",
                        0.92, Map.of()),
                new RetrievedChunk(
                        "office", "doc-u", "us-constitution.pdf", 5, null,
                        "He shall hold his Office during the Term of four Years, and, together with the Vice President chosen for the same Term, be elected, as follows.",
                        0.55, Map.of())));
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn(
                "{\"supported\":false,\"supportingChunkIds\":[],\"supportingQuote\":\"\",\"reason\":\"片段没有写出总统任期\"}");

        RagAnswer answer = service().ask("根据已入库的美国宪法，总统的任期是多长？");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).isEqualTo("Term of four Years");
        assertThat(answer.answer()).doesNotContain("ten");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
    }

    @Test
    void chinesePresidentTermDoesNotUseTheCensusTerm() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of(new RetrievedChunk(
                "census-term", "doc-u", "us-constitution.pdf", 1, null,
                "The actual Enumeration shall be made within three Years after the first Meeting, and within every subsequent Term of ten Years.",
                0.92, Map.of())));
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn(
                "{\"supported\":false,\"supportingChunkIds\":[],\"supportingQuote\":\"\",\"reason\":\"片段没有写出总统任期\"}");

        RagAnswer answer = service().ask("根据已入库的美国宪法，总统的任期是多长？");

        assertThat(answer.answer()).startsWith("证据不足");
        assertThat(answer.answer()).doesNotContain("Term of ten");
    }

    @Test
    void chineseSharpenedSensesKeepsTheCitedSentence() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of(
                new RetrievedChunk(
                        "floor", "doc-t", "tell-tale-heart.docx", 1, null,
                        "I then took up three planks from the flooring of the chamber, and deposited all between the scantlings.",
                        0.92, Map.of()),
                new RetrievedChunk(
                        "sense", "doc-t", "tell-tale-heart.docx", 1, null,
                        "True!—nervous—very, very dreadfully nervous I had been and am; but why will you say that I am mad? The disease had sharpened my senses—not destroyed—not dulled them. Above all was the sense of hearing acute.",
                        0.55, Map.of())));
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["sense"],"supportingQuote":"The disease had sharpened my senses—not destroyed—not dulled them.","reason":"原句写出原因"}
                        """;
            }
            return "因此是一种疾病。";
        });

        RagAnswer answer = service().ask("根据已入库的《泄密的心》，是什么使叙述者的感官变得更加敏锐？");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).isEqualTo("The disease had sharpened my senses—not destroyed—not dulled them.");
        assertThat(answer.answer()).doesNotContain("疾病");
        assertThat(answer.answer()).doesNotContain("planks");
    }

    @Test
    void chineseSharpenedSensesDoesNotInventTheCause() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of(new RetrievedChunk(
                "floor", "doc-t", "tell-tale-heart.docx", 1, null,
                "I then took up three planks from the flooring of the chamber, and deposited all between the scantlings.",
                0.92, Map.of())));
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn(
                "{\"supported\":false,\"supportingChunkIds\":[],\"supportingQuote\":\"\",\"reason\":\"片段没有写出原因\"}");

        RagAnswer answer = service().ask("根据已入库的《泄密的心》，是什么使叙述者的感官变得更加敏锐？");

        assertThat(answer.answer()).startsWith("证据不足");
        assertThat(answer.answer()).doesNotContain("disease");
    }

    @Test
    void chineseGovernedConsentKeepsTheCitedSpan() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of(
                new RetrievedChunk(
                        "tax", "doc-d", "declaration-of-independence.docx", 1, null,
                        "For imposing taxes on us without our Consent:",
                        0.92, Map.of()),
                new RetrievedChunk(
                        "powers", "doc-d", "declaration-of-independence.docx", 1, null,
                        "That to secure these rights, Governments are instituted among Men, deriving their just powers from the consent of the governed, That whenever any Form of Government becomes destructive of these ends.",
                        0.55, Map.of())));
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["powers"],"supportingQuote":"deriving their just powers from the consent of the governed","reason":"原句写出来自谁的同意"}
                        """;
            }
            return "因此来自被统治者的同意。";
        });

        RagAnswer answer = service().ask("根据已入库的独立宣言，政府的正当权力来自谁的同意？");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).isEqualTo("deriving their just powers from the consent of the governed");
        assertThat(answer.answer()).doesNotContain("被统治");
        assertThat(answer.answer()).doesNotContain("taxes");
    }

    @Test
    void chineseGovernedConsentDoesNotUseTheTaxConsent() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of(new RetrievedChunk(
                "tax", "doc-d", "declaration-of-independence.docx", 1, null,
                "For imposing taxes on us without our Consent:",
                0.92, Map.of())));
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn(
                "{\"supported\":false,\"supportingChunkIds\":[],\"supportingQuote\":\"\",\"reason\":\"片段没有写出来自谁的同意\"}");

        RagAnswer answer = service().ask("根据已入库的独立宣言，政府的正当权力来自谁的同意？");

        assertThat(answer.answer()).startsWith("证据不足");
        assertThat(answer.answer()).doesNotContain("Consent");
    }

    @Test
    void chineseFacsimileYearsKeepBothCitedYears() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of(
                new RetrievedChunk(
                        "speech", "doc-g", "gettysburg-address-scan.pdf", 1, null,
                        "THE GETTYSBURG ADDRESS OF Abraham Lincoln NOVEMBER 19. 1863",
                        0.92, Map.of()),
                new RetrievedChunk(
                        "later", "doc-g", "gettysburg-address-scan.pdf", 2, null,
                        "Copied froTn Facsimile of the Original Mariuscript published in The Century Magazine,^'' February, 1894.",
                        0.55, Map.of()),
                new RetrievedChunk(
                        "earlier", "doc-g", "gettysburg-address-scan.pdf", 3, null,
                        "Copied from Facsimile of the Final Revision picblished in Auto-g7^aph Leaves of Oiw Cotnitry'' s Authors,^'' 1864. ADDRESS DELIVERED AT THE DEDICATION OF THE CEMETERY AT GETTYSBURG. Four score and seven years ago our fathers brought forth on this continent, a new nation, conceived in Liberty, and dedicated to the proposition that al! men are created equal.",
                        0.5, Map.of())));
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["later"],"supportingQuote":"Copied froTn Facsimile of the Original Mariuscript published in The Century Magazine,^'' February, 1894.","reason":"只引用了较晚的抄本"}
                        """;
            }
            return "Copied froTn Facsimile of the Original Mariuscript published in The Century Magazine,^'' February, 1894.";
        });

        RagAnswer answer = service().ask("根据已入库的葛底斯堡演说小册子，抄本给出了哪两个年份？");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).contains("1894");
        assertThat(answer.answer()).contains("1864");
        assertThat(answer.answer()).doesNotContain("1863");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
    }

    @Test
    void chineseFacsimileYearsDoNotUseTheSpeechDate() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of(new RetrievedChunk(
                "speech", "doc-g", "gettysburg-address-scan.pdf", 1, null,
                "THE GETTYSBURG ADDRESS OF Abraham Lincoln NOVEMBER 19. 1863",
                0.92, Map.of())));
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn(
                "{\"supported\":false,\"supportingChunkIds\":[],\"supportingQuote\":\"\",\"reason\":\"片段没有写出两个抄本年份\"}");

        RagAnswer answer = service().ask("根据已入库的葛底斯堡演说小册子，抄本给出了哪两个年份？");

        assertThat(answer.answer()).startsWith("证据不足");
        assertThat(answer.answer()).doesNotContain("1864");
        assertThat(answer.answer()).doesNotContain("1894");
    }

    @Test
    void twoWorksEachContributeAChunkWhenTheQuestionNamesBoth() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt())).thenAnswer(invocation -> {
            List<String> docs = invocation.getArgument(2);
            if (docs.size() == 1 && docs.contains("census-1790-table.pdf")) {
                return List.of(new RetrievedChunk(
                        "census", "doc-c", "census-1790-table.pdf", 1, null,
                        "Area Total population United States 3,929,214 Northeast", 0.92, Map.of()));
            }
            if (docs.size() == 1 && docs.contains("us-constitution.pdf")) {
                return List.of(
                        new RetrievedChunk(
                                "short", "doc-u", "us-constitution.pdf", 5, null,
                                "The executive Power shall be vested in a President of the United States of America.",
                                0.92, Map.of()),
                        new RetrievedChunk(
                                "title", "doc-u", "us-constitution.pdf", 1, null,
                                "THE CONSTITUTION OF THE UNITED STATES OF AMERICA, 1787 We the people",
                                0.92, Map.of()));
            }
            return List.of();
        });
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn(
                "United States 3,929,214. THE CONSTITUTION OF THE UNITED STATES OF AMERICA, 1787");

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "From the ingested documents, what was the 1790 United States population, and what year is on the Constitution title?");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.sources()).extracting(RagSource::documentName)
                .contains("census-1790-table.pdf", "us-constitution.pdf");
        assertThat(answer.sources())
                .filteredOn(source -> "us-constitution.pdf".equals(source.documentName()))
                .extracting(RagSource::page)
                .first()
                .isEqualTo(1);
        assertThat(answer.answer()).contains("1787").contains("3,929,214");
    }

    @Test
    void dateQuestionKeepsTheShortYearLineAheadOfLongerPassages() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        RetrievedChunk passage = new RetrievedChunk(
                "passage", "doc-d", "declaration-of-independence.docx", 1, null,
                "The Declaration of Independence was adopted by the representatives of the thirteen united States of America.",
                0.55, Map.of());
        RetrievedChunk heading = new RetrievedChunk(
                "heading", "doc-d", "declaration-of-independence.docx", 1, null,
                "IN CONGRESS, July 4, 1776",
                0.55, Map.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt())).thenAnswer(invocation -> {
            int limit = invocation.getArgument(3);
            if (limit < 80) {
                return List.of(passage);
            }
            return List.of(passage, heading);
        });
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn("IN CONGRESS, July 4, 1776");

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "According to the ingested Declaration of Independence, on what date was it adopted?");

        ArgumentCaptor<Integer> limits = ArgumentCaptor.forClass(Integer.class);
        verify(chunkStore).searchLexical(anyList(), anyList(), anyList(), limits.capture());
        assertThat(limits.getValue()).isGreaterThanOrEqualTo(80);
        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.sources()).isNotEmpty();
        assertThat(answer.sources().get(0).chunkId()).isEqualTo("heading");
        assertThat(answer.sources().get(0).content()).contains("July 4, 1776");
        assertThat(answer.answer()).contains("July 4, 1776");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
    }

    @Test
    void ageQuestionPutsTheNamedOfficesAgeLineFirst() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        RetrievedChunk houseBody = new RetrievedChunk(
                "house-body", "doc-u", "us-constitution.pdf", 1, null,
                "The House of Representatives shall be composed of Members chosen every second Year by the People of the several States.",
                0.55, Map.of());
        RetrievedChunk senateAge = new RetrievedChunk(
                "senate-age", "doc-u", "us-constitution.pdf", 2, null,
                "No person shall be a Senator who shall not have attained to the Age of thirty Years, and been nine Years a Citizen of the United States.",
                0.55, Map.of());
        RetrievedChunk presidentAge = new RetrievedChunk(
                "president-age", "doc-u", "us-constitution.pdf", 6, null,
                "No Person shall be eligible to the Office of President who shall not have attained to the Age of thirty five Years.",
                0.55, Map.of());
        RetrievedChunk houseAge = new RetrievedChunk(
                "house-age", "doc-u", "us-constitution.pdf", 1, null,
                "No Person shall be a Representative who shall not have attained to the Age of twenty five Years, and been seven Years a citizen of the United States.",
                0.55, Map.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt())).thenAnswer(invocation -> {
            int limit = invocation.getArgument(3);
            if (limit < 80) {
                return List.of(houseBody);
            }
            return List.of(senateAge, presidentAge, houseBody, houseAge);
        });
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("serve in the House")) {
                return "Age of twenty five Years.";
            }
            return "Age of thirty Years.";
        });

        RagQueryService rag = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4);
        RagAnswer house = rag.ask(
                "According to the ingested Constitution, how old must a person be to serve in the House of Representatives?");
        RagAnswer senate = rag.ask(
                "According to the ingested Constitution, how old must a person be to serve in the Senate?");

        ArgumentCaptor<Integer> limits = ArgumentCaptor.forClass(Integer.class);
        verify(chunkStore, times(2)).searchLexical(anyList(), anyList(), anyList(), limits.capture());
        assertThat(limits.getAllValues()).allMatch(limit -> limit >= 80);
        assertThat(house.refusalReason()).isNull();
        assertThat(house.sources().get(0).chunkId()).isEqualTo("house-age");
        assertThat(house.sources().get(0).content()).contains("twenty five");
        assertThat(house.answer()).contains("twenty five").doesNotStartWith("证据不足");
        assertThat(senate.refusalReason()).isNull();
        assertThat(senate.sources().get(0).chunkId()).isEqualTo("senate-age");
        assertThat(senate.sources().get(0).content()).contains("thirty").doesNotContain("twenty five");
        assertThat(senate.answer()).contains("thirty").doesNotStartWith("证据不足");
    }

    @Test
    void moneyQuestionPutsTheSavedAmountAheadOfTheSalePrice() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        RetrievedChunk body = new RetrievedChunk(
                "body", "doc-g", "gift-of-the-magi.pdf", 1, null,
                "Della sat by the window and watched a gray cat walking a gray fence.",
                0.92, Map.of());
        RetrievedChunk flat = new RetrievedChunk(
                "flat", "doc-g", "gift-of-the-magi.pdf", 1, null,
                "Della had seen a pier glass in an $8 flat between the windows of the room.",
                0.92, Map.of());
        RetrievedChunk wage = new RetrievedChunk(
                "wage", "doc-g", "gift-of-the-magi.pdf", 1, null,
                "Della knew the income was shrunk to $20 a week and would not go far.",
                0.92, Map.of());
        RetrievedChunk saved = new RetrievedChunk(
                "saved", "doc-g", "gift-of-the-magi.pdf", 1, null,
                "Della had only $1.87 with which to buy Jim a present. She had been saving every penny.",
                0.92, Map.of());
        RetrievedChunk hair = new RetrievedChunk(
                "hair", "doc-g", "gift-of-the-magi.pdf", 2, null,
                "Will you buy my hair? asked Della. Twenty dollars, said Madame Sofronie.",
                0.92, Map.of());
        RetrievedChunk counted = new RetrievedChunk(
                "counted", "doc-g", "gift-of-the-magi.pdf", 1, null,
                "Pennies saved one and two at a time. One dollar and eighty-seven cents. So Della did it.",
                0.92, Map.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt())).thenAnswer(invocation -> {
            int limit = invocation.getArgument(3);
            if (limit < 80) {
                return List.of(body);
            }
            return List.of(body, flat, wage, saved, hair, counted);
        });
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                if (prompt.contains("攒下")) {
                    return """
                            {"supported":true,"supportingChunkIds":["saved"],"supportingQuote":"Della had only $1.87 with which to buy Jim a present.","reason":"原句写出攒下的钱"}
                            """;
                }
                return """
                        {"supported":true,"supportingChunkIds":["hair"],"supportingQuote":"Twenty dollars, said Madame Sofronie.","reason":"原句写出卖头发的钱"}
                        """;
            }
            if (prompt.contains("攒下")) {
                return "Della had only $1.87 with which to buy Jim a present.";
            }
            return "Hair Goods of All Kinds. One flight up Della ran, and collected herself, panting.";
        });

        RagQueryService rag = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4);
        RagAnswer savings = rag.ask("根据已入库的文档《麦琪的礼物》，Della 攒下的钱是多少？");
        RagAnswer payment = rag.ask(
                "According to the ingested Gift of the Magi, how much did Madame Sofronie pay for Della's hair?");

        ArgumentCaptor<Integer> limits = ArgumentCaptor.forClass(Integer.class);
        verify(chunkStore, times(2)).searchLexical(anyList(), anyList(), anyList(), limits.capture());
        assertThat(limits.getAllValues()).allMatch(limit -> limit >= 80);
        assertThat(savings.refusalReason()).isNull();
        assertThat(savings.sources().get(0).chunkId()).isEqualTo("saved");
        assertThat(savings.sources().get(0).content()).contains("1.87").doesNotContain("Twenty dollars");
        assertThat(savings.answer()).contains("1.87").doesNotStartWith("证据不足");
        assertThat(payment.refusalReason()).isNull();
        assertThat(payment.sources().get(0).chunkId()).isEqualTo("hair");
        assertThat(payment.sources().get(0).content()).contains("Twenty dollars");
        assertThat(payment.answer()).contains("Twenty dollars").contains("Madame Sofronie");
        assertThat(payment.answer()).doesNotContain("Hair Goods").doesNotStartWith("证据不足");
    }

    @Test
    void comparisonQuestionPutsTheNamedLikenessAheadOfALaterGlance() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        RetrievedChunk veil = new RetrievedChunk(
                "veil", "doc-t", "tell-tale-heart.docx", 1, null,
                "I saw it with perfect distinctness, all a dull blue, with a hideous veil over it.",
                0.55, Map.of());
        RetrievedChunk spider = new RetrievedChunk(
                "spider", "doc-t", "tell-tale-heart.docx", 1, null,
                "A single dim ray, like the thread of the spider, fell full upon the vulture eye.",
                0.55, Map.of());
        RetrievedChunk named = new RetrievedChunk(
                "named", "doc-t", "tell-tale-heart.docx", 1, null,
                "I loved the old man. He had the eye of a vulture, a pale blue eye, with a film over it.",
                0.55, Map.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt())).thenAnswer(invocation -> {
            int limit = invocation.getArgument(3);
            if (limit < 80) {
                return List.of(veil);
            }
            return List.of(veil, spider, named);
        });
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["named"],"supportingQuote":"He had the eye of a vulture, a pale blue eye, with a film over it.","reason":"原句写出比较"}
                        """;
            }
            return "He had the eye of a vulture, a pale blue eye, with a film over it.";
        });

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "According to the ingested Tell-Tale Heart, what bird does the narrator compare the old man's eye to?");

        ArgumentCaptor<Integer> limits = ArgumentCaptor.forClass(Integer.class);
        verify(chunkStore).searchLexical(anyList(), anyList(), anyList(), limits.capture());
        assertThat(limits.getValue()).isGreaterThanOrEqualTo(80);
        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.sources().get(0).chunkId()).isEqualTo("named");
        assertThat(answer.sources().get(0).content()).contains("eye of a vulture");
        assertThat(answer.answer()).contains("eye of a vulture").doesNotStartWith("证据不足");
    }

    @Test
    void simplifiedReviewPhraseRetrievesTheTraditionalSentence() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        RetrievedChunk header = new RetrievedChunk(
                "header", "doc-l", "lunyu.pdf", 1, null,
                "论语 原文在美国属于公有领域。繁体正文来自 Project Gutenberg。學而第一。",
                0.55, Map.of());
        RetrievedChunk line = new RetrievedChunk(
                "line", "doc-l", "lunyu.pdf", 2, null,
                "子曰：「溫故而知新，可以為師矣。」",
                0.92, Map.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt())).thenAnswer(invocation -> {
            List<String> phrases = invocation.getArgument(0);
            if (phrases.stream().anyMatch(phrase -> phrase.contains("溫故而知新"))) {
                return List.of(line, header);
            }
            return List.of(header);
        });
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["line"],"supportingQuote":"溫故而知新，可以為師矣。","reason":"原句写出可以做什么"}
                        """;
            }
            return "溫故而知新，可以為師矣。";
        });

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的《论语》，温故而知新，可以做什么？");

        ArgumentCaptor<List<String>> phrases = ArgumentCaptor.forClass(List.class);
        verify(chunkStore).searchLexical(phrases.capture(), anyList(), anyList(), anyInt());
        assertThat(phrases.getValue()).contains("溫故而知新");
        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.sources().get(0).chunkId()).isEqualTo("line");
        assertThat(answer.sources().get(0).content()).contains("可以為師矣");
        assertThat(answer.answer()).contains("可以為師矣").doesNotStartWith("证据不足");
    }

    @Test
    void digitThatSpellsACitedNumberKeepsThatSentence() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of(new RetrievedChunk(
                "age", "doc-u", "us-constitution.pdf", 2, null,
                "No person shall be a Senator who shall not have attained to the Age of thirty Years, and been nine Years a Citizen of the United States.",
                0.92, Map.of())));
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["age"],"supportingQuote":"No person shall be a Senator who shall not have attained to the Age of thirty Years.","reason":"原句写出年龄"}
                        """;
            }
            return "A Senator must be 30. \"No person shall be a Senator who shall not have attained to the Age of thirty Years.\"";
        });

        RagAnswer answer = service().ask(
                "According to the ingested Constitution, how old must a person be to serve in the Senate?");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).contains("thirty Years").doesNotContain("30");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
    }

    @Test
    void digitAbsentFromTheCitedWordsStillRefuses() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of(new RetrievedChunk(
                "age", "doc-u", "us-constitution.pdf", 2, null,
                "No person shall be a Senator who shall not have attained to the Age of thirty Years, and been nine Years a Citizen of the United States.",
                0.92, Map.of())));
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["age"],"supportingQuote":"No person shall be a Senator who shall not have attained to the Age of thirty Years.","reason":"原句写出年龄"}
                        """;
            }
            return "A Senator must be 99. \"No person shall be a Senator who shall not have attained to the Age of thirty Years.\"";
        });

        RagAnswer answer = service().ask(
                "According to the ingested Constitution, how old must a person be to serve in the Senate?");

        assertThat(answer.refusalReason()).isEqualTo(RagQueryService.UNSUPPORTED_FACT);
        assertThat(answer.answer()).isEqualTo(RagQueryService.INSUFFICIENT_ANSWER);
    }

    @Test
    void scoreAndSevenKeepsTheCitedSentence() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of(new RetrievedChunk(
                "years", "doc-g", "gettysburg-address-scan.pdf", 1, null,
                "Four score and seven years ago our fathers brought forth, upon this continent, a new nation.",
                0.92, Map.of())));
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["years"],"supportingQuote":"Four score and seven years ago our fathers brought forth, upon this continent, a new nation.","reason":"原句写出多少年"}
                        """;
            }
            return "因此先辈是在87年前。\"Four score and seven years ago our fathers brought forth, upon this continent, a new nation.\"";
        });

        RagAnswer answer = service().ask(
                "根据已入库的葛底斯堡演说文档，先辈是在多少年以前建立这个新国家的？");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).contains("Four score and seven");
        assertThat(answer.answer()).doesNotContain("87");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
    }

    @Test
    void yearsAgoQuestionKeepsTheCitedSpanWhenTheModelInventsAYear() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of(new RetrievedChunk(
                "years", "doc-g", "gettysburg-address-scan.pdf", 2, null,
                "Four score and seven years ago our fathers brought forth, upon this continent, a new nation.",
                0.92, Map.of())));
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["years"],"supportingQuote":"Four score and seven years ago our fathers brought forth, upon this continent, a new nation.","reason":"原句写出多少年"}
                        """;
            }
            return "先辈于1776年建立了这个国家。";
        });

        RagAnswer answer = service().ask(
                "根据已入库的葛底斯堡演说文档，先辈是在多少年以前建立这个新国家的？");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).isEqualTo("Four score and seven years ago");
        assertThat(answer.answer()).doesNotContain("1776");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
    }

    @Test
    void yearsAgoQuestionDropsAnInventedYearBesideTheCitedSpan() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of(new RetrievedChunk(
                "years", "doc-g", "gettysburg-address-scan.pdf", 2, null,
                "Four score and seven years ago our fathers brought forth, upon this continent, a new nation.",
                0.92, Map.of())));
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["years"],"supportingQuote":"Four score and seven years ago our fathers brought forth, upon this continent, a new nation.","reason":"原句写出多少年"}
                        """;
            }
            return "Four score and seven years ago. 先辈于1776年建立了这个国家。";
        });

        RagAnswer answer = service().ask(
                "根据已入库的葛底斯堡演说文档，先辈是在多少年以前建立这个新国家的？");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).isEqualTo("Four score and seven years ago");
        assertThat(answer.answer()).doesNotContain("1776");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
    }

    @Test
    void yearsAgoQuestionPutsThatSentenceAheadOfALaterPage() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        RetrievedChunk later = new RetrievedChunk(
                "later", "doc-g", "gettysburg-address-scan.pdf", 1, null,
                "The world will little note, nor long remember what we say here.",
                0.55, Map.of());
        RetrievedChunk opening = new RetrievedChunk(
                "opening", "doc-g", "gettysburg-address-scan.pdf", 2, null,
                "Four score and seven years ago our fathers brought forth, upon this continent, a new nation.",
                0.55, Map.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt())).thenAnswer(invocation -> {
            int limit = invocation.getArgument(3);
            if (limit < 80) {
                return List.of(later);
            }
            return List.of(later, opening);
        });
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["opening"],"supportingQuote":"Four score and seven years ago our fathers brought forth, upon this continent, a new nation.","reason":"原句写出多少年"}
                        """;
            }
            return "因此先辈是在87年前。\"Four score and seven years ago our fathers brought forth, upon this continent, a new nation.\"";
        });

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的葛底斯堡演说文档，先辈是在多少年以前建立这个新国家的？");

        ArgumentCaptor<Integer> limits = ArgumentCaptor.forClass(Integer.class);
        verify(chunkStore).searchLexical(anyList(), anyList(), anyList(), limits.capture());
        assertThat(limits.getValue()).isGreaterThanOrEqualTo(80);
        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.sources().get(0).chunkId()).isEqualTo("opening");
        assertThat(answer.answer()).contains("Four score and seven");
        assertThat(answer.answer()).doesNotContain("87");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
    }

    @Test
    void extraQuoteKeepsTheTraditionalSentenceThatSharesTheQuestion() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of(new RetrievedChunk(
                "line", "doc-l", "lunyu.pdf", 1, null,
                "子曰：「學而時習之，不亦說乎？有朋自遠方來，不亦樂乎？」",
                0.92, Map.of())));
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["line"],"supportingQuote":"子曰：","reason":"原文有这一句"}
                        """;
            }
            return "「子曰：」「（lunyu.pdf，第1页）这里的」";
        });

        RagAnswer answer = service().ask("《论语·学而》里，孔子说学过的东西按时复习，是怎样的心情？");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).contains("學而時習之").contains("不亦說乎");
        assertThat(answer.answer()).doesNotContain("这里的");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
    }

    @Test
    void twoNamedPoemsKeepOneSentenceFromEach() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of(
                new RetrievedChunk(
                        "moon", "doc-j", "jing-ye-si.png", 1, null,
                        "静夜思 李白 床前明月光，疑是地上霜。举头望明月，低头思故乡。",
                        0.92, Map.of()),
                new RetrievedChunk(
                        "rain", "doc-c", "chun-xiao.jpg", 1, null,
                        "春晓 孟浩然 春眠不觉晓，处处闻啼鸟。夜来风雨声，花落知多少。",
                        0.92, Map.of())));
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":false,"supportingChunkIds":[],"supportingQuote":"","reason":"没有直接回答"}
                        """;
            }
            return "静夜思 李白 床前明月光，疑是地上霜。";
        });

        RagAnswer answer = service().ask("根据已入库的两首诗，静夜思里低头在想什么，春晓里夜来是什么声音？");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).contains("低头思故乡").contains("夜来风雨声");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
    }

    @Test
    void namedPoemDropsAnotherWorksNightSentence() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of(
                new RetrievedChunk(
                        "rain", "doc-c", "chun-xiao.jpg", 1, null,
                        "春晓 孟浩然 春眠不觉晓，处处闻啼鸟。夜来风雨声，花落知多少。",
                        0.55, Map.of()),
                new RetrievedChunk(
                        "heart", "doc-t", "tell-tale-heart.docx", 1, null,
                        "it was the low stifled sound that arises from the bottom of the soul",
                        0.55, Map.of())));
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["rain"],"supportingQuote":"夜来风雨声","reason":"原句写出夜里的声音"}
                        """;
            }
            if (prompt.contains("stifled")) {
                return "it was the low stifled sound that arises from the bottom of the soul";
            }
            return "夜来风雨声，花落知多少。";
        });

        RagAnswer answer = service().ask("In the ingested poem Chun Xiao, what sound came during the night?");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.sources()).extracting(RagSource::documentName).contains("chun-xiao.jpg").doesNotContain("tell-tale-heart.docx");
        assertThat(answer.answer()).contains("风雨").doesNotContain("stifled").doesNotStartWith("证据不足");
    }

    @Test
    void nightSoundQuestionKeepsTheCitedLine() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of(new RetrievedChunk(
                "rain", "doc-c", "chun-xiao.jpg", 1, null,
                "春晓 孟浩然 春眠不觉晓，处处闻啼鸟。夜来风雨声，花落知多少。",
                0.55, Map.of())));
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["rain"],"supportingQuote":"夜来风雨声","reason":"原句写出夜里的声音"}
                        """;
            }
            return "The sound that came during the night was wind and rain.";
        });

        RagAnswer answer = service().ask("In the ingested poem Chun Xiao, what sound came during the night?");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).isEqualTo("夜来风雨声");
        assertThat(answer.answer()).doesNotContain("wind");
    }

    @Test
    void populationQuestionKeepsTheNamedPlaceCount() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        RetrievedChunk header = new RetrievedChunk(
                "header", "doc-c", "census-1790-table.pdf", 1, null,
                "1790 census total population Total-population column transcribed from U.S. Census Bureau Table A-26.",
                0.55, Map.of());
        RetrievedChunk maine = new RetrievedChunk(
                "maine", "doc-c", "census-1790-table.pdf", 2, null,
                "Vermont total population 85,425. State Total population Maine 96,540 New Hampshire 141,885.",
                0.55, Map.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt())).thenAnswer(invocation -> {
            int limit = invocation.getArgument(3);
            if (limit < 80) {
                return List.of(header);
            }
            return List.of(header, maine);
        });
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["header"],"supportingQuote":"1790 census total population","reason":"表头写出人口"}
                        """;
            }
            return "1790 census total population Total-population column transcribed from U.S.";
        });

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "According to the ingested 1790 census table, what was Maine's total population?");

        ArgumentCaptor<Integer> limits = ArgumentCaptor.forClass(Integer.class);
        verify(chunkStore).searchLexical(anyList(), anyList(), anyList(), limits.capture());
        assertThat(limits.getValue()).isGreaterThanOrEqualTo(80);
        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.sources().get(0).chunkId()).isEqualTo("maine");
        assertThat(answer.answer()).contains("96,540");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
    }

    @Test
    void severalYearsKeepsEachCitedYearSentence() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        RetrievedChunk later = new RetrievedChunk(
                "later", "doc-g", "gettysburg-address-scan.pdf", 3, null,
                "Copied from Facsimile of the Final Revision published in Autograph Leaves, 1864. "
                        + "Four score and seven years ago our fathers brought forth.",
                0.55, Map.of());
        RetrievedChunk earlier = new RetrievedChunk(
                "earlier", "doc-g", "gettysburg-address-scan.pdf", 2, null,
                "Copied froTn Facsimile of the Original Manuscript published in The Century Magazine, February, 1894.",
                0.55, Map.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt())).thenReturn(List.of(later, earlier));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["later"],"supportingQuote":"Copied from Facsimile of the Final Revision published in Autograph Leaves, 1864.","reason":"影印说明写出年份"}
                        """;
            }
            return "The copied facsimiles are dated \"Copied from Facsimile ... 1864.\" and \"Copied ... Facsimile of the Original Manuscript\".";
        });

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "According to the ingested Gettysburg pamphlet, which two years are given for its copied facsimiles?");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).contains("1864").contains("1894");
        assertThat(answer.answer()).contains("Facsimile");
        assertThat(answer.answer()).doesNotContain("...");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
    }

    @Test
    void nationalPopulationKeepsTheCountryTotal() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        RetrievedChunk header = new RetrievedChunk(
                "header", "doc-c", "census-1790-table.pdf", 1, null,
                "1790 census total population Total-population column transcribed from U.S. Census Bureau Table A-26, Race for the United States, Regions, Divisions, and States: 1790.",
                0.55, Map.of());
        RetrievedChunk total = new RetrievedChunk(
                "total", "doc-c", "census-1790-table.pdf", 1, null,
                "It is not a scan of the 1791 printed return. Area Total population United States 3,929,214 Northeast 1,968,040.",
                0.55, Map.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt())).thenAnswer(invocation -> {
            int limit = invocation.getArgument(3);
            if (limit < 80) {
                return List.of(header);
            }
            return List.of(header, total);
        });
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["header"],"supportingQuote":"Race for the United States","reason":"表头写出国名"}
                        """;
            }
            return "Census Bureau Table A-26, Race for the United States, Regions, Divisions, and States: 1790.";
        });

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "According to the ingested 1790 census table, what was the total population of the United States?");

        ArgumentCaptor<Integer> limits = ArgumentCaptor.forClass(Integer.class);
        verify(chunkStore).searchLexical(anyList(), anyList(), anyList(), limits.capture());
        assertThat(limits.getValue()).isGreaterThanOrEqualTo(80);
        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.sources().get(0).chunkId()).isEqualTo("total");
        assertThat(answer.answer()).contains("3,929,214");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
    }

    @Test
    void whichDocumentsKeepsOneSentenceFromEachWork() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        RetrievedChunk declaration = new RetrievedChunk(
                "declaration", "doc-d", "declaration-of-independence.docx", 1, null,
                "We hold these truths to be self-evident, that all men are created equal, that they are endowed by their Creator with certain unalienable Rights.",
                0.55, Map.of());
        RetrievedChunk address = new RetrievedChunk(
                "address", "doc-g", "gettysburg-address-scan.pdf", 3, null,
                "dedicated to the proposition that all men are created equal.",
                0.55, Map.of());
        RetrievedChunk other = new RetrievedChunk(
                "other", "doc-u", "us-constitution.pdf", 6, null,
                "The House of Representatives shall be composed of Members chosen every second Year.",
                0.55, Map.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt()))
                .thenReturn(List.of(declaration, address, other));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["declaration"],"supportingQuote":"all men are created equal","reason":"原文写出这句"}
                        """;
            }
            return "OCR 形式。“gettysburg-address-scan.pdf，第2页”：原文中出现。";
        });

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "Which ingested documents contain the phrase that all men are created equal?");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).contains("unalienable").contains("proposition");
        assertThat(answer.answer()).doesNotContain("OCR");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
        assertThat(answer.sources()).extracting(RagSource::documentName)
                .contains("declaration-of-independence.docx", "gettysburg-address-scan.pdf");
    }

    @Test
    void chineseCreatedEqualKeepsOneSentenceFromEachWork() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        RetrievedChunk declaration = new RetrievedChunk(
                "declaration", "doc-d", "declaration-of-independence.docx", 1, null,
                "We hold these truths to be self-evident, that all men are created equal, that they are endowed by their Creator with certain unalienable Rights.",
                0.55, Map.of());
        RetrievedChunk address = new RetrievedChunk(
                "address", "doc-g", "gettysburg-address-scan.pdf", 3, null,
                "dedicated to the proposition that all men are created equal.",
                0.55, Map.of());
        RetrievedChunk constitution = new RetrievedChunk(
                "constitution", "doc-u", "us-constitution.pdf", 8, null,
                "The Congress shall have power to declare the punishment of Treason, but no Attainder of Treason shall work Corruption of Blood.",
                0.55, Map.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt()))
                .thenReturn(List.of(constitution, declaration, address));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":false,"supportingChunkIds":[],"supportingQuote":"","reason":"中文问题没有对应原句"}
                        """;
            }
            return "美国宪法写了人人生而平等。";
        });

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的文档，哪些文件写了人人生而平等？");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).contains("unalienable").contains("proposition");
        assertThat(answer.answer()).doesNotContain("宪法");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
        assertThat(answer.sources()).extracting(RagSource::documentName)
                .contains("declaration-of-independence.docx", "gettysburg-address-scan.pdf");
    }

    @Test
    void chineseCreatedEqualDoesNotUseTheConstitutionAlone() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt())).thenReturn(List.of(new RetrievedChunk(
                "constitution", "doc-u", "us-constitution.pdf", 8, null,
                "The Congress shall have power to declare the punishment of Treason, but no Attainder of Treason shall work Corruption of Blood.",
                0.55, Map.of())));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn("""
                {"supported":false,"supportingChunkIds":[],"supportingQuote":"","reason":"宪法没有这句"}
                """);

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的文档，哪些文件写了人人生而平等？");

        assertThat(answer.refusalReason()).isEqualTo(EvidenceGate.INSUFFICIENT_EVIDENCE);
        assertThat(answer.answer()).startsWith("证据不足");
        assertThat(answer.answer()).doesNotContain("created");
    }

    @Test
    void chineseHairPurchaseKeepsTheCitedChain() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        RetrievedChunk paid = new RetrievedChunk(
                "paid", "doc-m", "gift-of-the-magi.pdf", 2, null,
                "\"Twenty dollars,\" said Madame, lifting the mass with a practised hand.",
                0.55, Map.of());
        RetrievedChunk combs = new RetrievedChunk(
                "combs", "doc-m", "gift-of-the-magi.pdf", 4, null,
                "I sold the watch to get the money to buy your combs. And now suppose you put the chops on.",
                0.55, Map.of());
        RetrievedChunk chain = new RetrievedChunk(
                "chain", "doc-m", "gift-of-the-magi.pdf", 2, null,
                "It was a platinum fob chain simple and chaste in design, properly proclaiming its value by substance alone and not by meretricious ornamentation—as all good things should do.",
                0.55, Map.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt()))
                .thenReturn(List.of(paid, combs, chain));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":false,"supportingChunkIds":[],"supportingQuote":"","reason":"片段没有写出买到的东西"}
                        """;
            }
            return "她买了梳子。";
        });

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的《麦琪的礼物》，德拉用卖头发的钱买了什么？");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).contains("platinum fob chain");
        assertThat(answer.answer()).doesNotContain("Twenty dollars");
        assertThat(answer.answer()).doesNotContain("combs");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
        assertThat(answer.sources()).extracting(RagSource::documentName).contains("gift-of-the-magi.pdf");
    }

    @Test
    void chineseHairPurchaseDoesNotUseTheCombs() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt())).thenReturn(List.of(new RetrievedChunk(
                "combs", "doc-m", "gift-of-the-magi.pdf", 4, null,
                "I sold the watch to get the money to buy your combs. And now suppose you put the chops on.",
                0.55, Map.of())));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn("""
                {"supported":false,"supportingChunkIds":[],"supportingQuote":"","reason":"没有表链"}
                """);

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的《麦琪的礼物》，德拉用卖头发的钱买了什么？");

        assertThat(answer.refusalReason()).isEqualTo(EvidenceGate.INSUFFICIENT_EVIDENCE);
        assertThat(answer.answer()).startsWith("证据不足");
        assertThat(answer.answer()).doesNotContain("combs");
        assertThat(answer.answer()).doesNotContain("platinum");
    }

    @Test
    void chineseWatchPurchaseKeepsTheCitedCombs() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        RetrievedChunk chain = new RetrievedChunk(
                "chain", "doc-m", "gift-of-the-magi.pdf", 2, null,
                "It was a platinum fob chain simple and chaste in design, properly proclaiming its value by substance alone and not by meretricious ornamentation—as all good things should do.",
                0.55, Map.of());
        RetrievedChunk paid = new RetrievedChunk(
                "paid", "doc-m", "gift-of-the-magi.pdf", 2, null,
                "\"Twenty dollars,\" said Madame, lifting the mass with a practised hand.",
                0.55, Map.of());
        RetrievedChunk combs = new RetrievedChunk(
                "combs", "doc-m", "gift-of-the-magi.pdf", 4, null,
                "I sold the watch to get the money to buy your combs. And now suppose you put the chops on.",
                0.55, Map.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt()))
                .thenReturn(List.of(chain, paid, combs));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":false,"supportingChunkIds":[],"supportingQuote":"","reason":"片段没有写出吉姆买到的东西"}
                        """;
            }
            return "他买了白金表链。";
        });

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的《麦琪的礼物》，吉姆用卖表的钱买了什么？");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).contains("buy your combs");
        assertThat(answer.answer()).doesNotContain("platinum");
        assertThat(answer.answer()).doesNotContain("Twenty dollars");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
    }

    @Test
    void chineseWatchPurchaseDoesNotUseTheChain() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt())).thenReturn(List.of(new RetrievedChunk(
                "chain", "doc-m", "gift-of-the-magi.pdf", 2, null,
                "It was a platinum fob chain simple and chaste in design, properly proclaiming its value by substance alone and not by meretricious ornamentation—as all good things should do.",
                0.55, Map.of())));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn("""
                {"supported":false,"supportingChunkIds":[],"supportingQuote":"","reason":"没有梳子"}
                """);

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的《麦琪的礼物》，吉姆用卖表的钱买了什么？");

        assertThat(answer.refusalReason()).isEqualTo(EvidenceGate.INSUFFICIENT_EVIDENCE);
        assertThat(answer.answer()).startsWith("证据不足");
        assertThat(answer.answer()).doesNotContain("combs");
        assertThat(answer.answer()).doesNotContain("platinum");
    }

    @Test
    void chineseSenateCitizenshipKeepsTheCitedNineYears() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        RetrievedChunk term = new RetrievedChunk(
                "term", "doc-u", "us-constitution.pdf", 1, null,
                "The Senate of the United States shall be composed of two Senators from each State, chosen by the legislature thereof, for six Years; and each Senator shall have one Vote.",
                0.55, Map.of());
        RetrievedChunk house = new RetrievedChunk(
                "house", "doc-u", "us-constitution.pdf", 1, null,
                "No Person shall be a Representative who shall not have attained to the Age of twenty five Years, and been seven Years a citizen of the United States, and who shall not, when elected, be an Inhabitant of that State in which he shall be chosen.",
                0.55, Map.of());
        RetrievedChunk senate = new RetrievedChunk(
                "senate", "doc-u", "us-constitution.pdf", 2, null,
                "No person shall be a Senator who shall not have attained to the Age of thirty Years, and been nine Years a Citizen of the United States, and who shall not, when elected, be an Inhabitant of that State for which he shall be chosen.",
                0.55, Map.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt()))
                .thenReturn(List.of(term, house, senate));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":false,"supportingChunkIds":[],"supportingQuote":"","reason":"片段没有写出公民年限"}
                        """;
            }
            return "必须是公民七年。";
        });

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的美国宪法，当选参议员必须是公民几年？");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).contains("nine Years").contains("Senator");
        assertThat(answer.answer()).doesNotContain("seven Years");
        assertThat(answer.answer()).doesNotContain("six Years");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
    }

    @Test
    void chineseSenateCitizenshipDoesNotUseTheHouseYears() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt())).thenReturn(List.of(new RetrievedChunk(
                "house", "doc-u", "us-constitution.pdf", 1, null,
                "No Person shall be a Representative who shall not have attained to the Age of twenty five Years, and been seven Years a citizen of the United States, and who shall not, when elected, be an Inhabitant of that State in which he shall be chosen.",
                0.55, Map.of())));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn("""
                {"supported":false,"supportingChunkIds":[],"supportingQuote":"","reason":"没有九年"}
                """);

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的美国宪法，当选参议员必须是公民几年？");

        assertThat(answer.refusalReason()).isEqualTo(EvidenceGate.INSUFFICIENT_EVIDENCE);
        assertThat(answer.answer()).startsWith("证据不足");
        assertThat(answer.answer()).doesNotContain("seven");
        assertThat(answer.answer()).doesNotContain("nine");
    }

    @Test
    void chineseJuryGrievanceKeepsTheCitedSentence() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        RetrievedChunk jury = new RetrievedChunk(
                "jury", "doc-d", "declaration-of-independence.docx", 1, null,
                "For depriving us, in many cases, of the benefits of Trial by Jury:",
                0.55, Map.of());
        RetrievedChunk trade = new RetrievedChunk(
                "trade", "doc-d", "declaration-of-independence.docx", 1, null,
                "For cutting off our Trade with all parts of the world:",
                0.55, Map.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt()))
                .thenReturn(List.of(trade, jury));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["trade"],"supportingQuote":"cutting off our Trade","reason":"原文写出贸易"}
                        """;
            }
            return "国王切断了全部贸易，并取消了陪审团。";
        });

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的独立宣言，关于陪审团，国王做了什么？");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).contains("Trial by Jury");
        assertThat(answer.answer()).doesNotContain("Trade");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
    }

    @Test
    void chineseJuryGrievanceDoesNotUseTheTradeComplaint() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt())).thenReturn(List.of(new RetrievedChunk(
                "trade", "doc-d", "declaration-of-independence.docx", 1, null,
                "For cutting off our Trade with all parts of the world:",
                0.55, Map.of())));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn("""
                {"supported":false,"supportingChunkIds":[],"supportingQuote":"","reason":"没有陪审团"}
                """);

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的独立宣言，关于陪审团，国王做了什么？");

        assertThat(answer.refusalReason()).isEqualTo(EvidenceGate.INSUFFICIENT_EVIDENCE);
        assertThat(answer.answer()).startsWith("证据不足");
        assertThat(answer.answer()).doesNotContain("Trade");
        assertThat(answer.answer()).doesNotContain("Jury");
    }

    @Test
    void chineseTradeGrievanceKeepsTheCitedSentence() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        RetrievedChunk jury = new RetrievedChunk(
                "jury", "doc-d", "declaration-of-independence.docx", 1, null,
                "For depriving us, in many cases, of the benefits of Trial by Jury:",
                0.55, Map.of());
        RetrievedChunk trade = new RetrievedChunk(
                "trade", "doc-d", "declaration-of-independence.docx", 1, null,
                "For cutting off our Trade with all parts of the world:",
                0.55, Map.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt()))
                .thenReturn(List.of(jury, trade));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["jury"],"supportingQuote":"Trial by Jury","reason":"原文写出陪审团"}
                        """;
            }
            return "国王取消了陪审团，并切断了贸易。";
        });

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的独立宣言，国王怎样切断贸易？");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).contains("cutting off our Trade");
        assertThat(answer.answer()).doesNotContain("Jury");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
    }

    @Test
    void chineseTradeGrievanceDoesNotUseTheJuryComplaint() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt())).thenReturn(List.of(new RetrievedChunk(
                "jury", "doc-d", "declaration-of-independence.docx", 1, null,
                "For depriving us, in many cases, of the benefits of Trial by Jury:",
                0.55, Map.of())));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn("""
                {"supported":false,"supportingChunkIds":[],"supportingQuote":"","reason":"没有贸易"}
                """);

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的独立宣言，国王怎样切断贸易？");

        assertThat(answer.refusalReason()).isEqualTo(EvidenceGate.INSUFFICIENT_EVIDENCE);
        assertThat(answer.answer()).startsWith("证据不足");
        assertThat(answer.answer()).doesNotContain("Jury");
        assertThat(answer.answer()).doesNotContain("Trade");
    }

    @Test
    void chineseTaxGrievanceKeepsTheCitedSentence() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        RetrievedChunk powers = new RetrievedChunk(
                "powers", "doc-d", "declaration-of-independence.docx", 1, null,
                "That to secure these rights, Governments are instituted among Men, deriving their just powers from the consent of the governed, That whenever any Form of Government becomes destructive of these ends.",
                0.55, Map.of());
        RetrievedChunk tax = new RetrievedChunk(
                "tax", "doc-d", "declaration-of-independence.docx", 1, null,
                "For imposing taxes on us without our Consent:",
                0.55, Map.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt()))
                .thenReturn(List.of(powers, tax));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["powers"],"supportingQuote":"consent of the governed","reason":"原文写出来自同意"}
                        """;
            }
            return "For imposing taxes on us without our Consent: 国王未经同意征税，权力来自被统治者的同意。";
        });

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的独立宣言，国王怎样不经我们同意就征税？");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).contains("imposing taxes on us without our Consent");
        assertThat(answer.answer()).doesNotContain("governed");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
    }

    @Test
    void chineseTaxGrievanceDoesNotUseTheGovernedConsent() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt())).thenReturn(List.of(new RetrievedChunk(
                "powers", "doc-d", "declaration-of-independence.docx", 1, null,
                "That to secure these rights, Governments are instituted among Men, deriving their just powers from the consent of the governed, That whenever any Form of Government becomes destructive of these ends.",
                0.55, Map.of())));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn("""
                {"supported":false,"supportingChunkIds":[],"supportingQuote":"","reason":"没有征税"}
                """);

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的独立宣言，国王怎样不经我们同意就征税？");

        assertThat(answer.refusalReason()).isEqualTo(EvidenceGate.INSUFFICIENT_EVIDENCE);
        assertThat(answer.answer()).startsWith("证据不足");
        assertThat(answer.answer()).doesNotContain("taxes");
        assertThat(answer.answer()).doesNotContain("governed");
    }

    @Test
    void chineseQuarteringKeepsTheCitedSentence() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        RetrievedChunk armies = new RetrievedChunk(
                "armies", "doc-d", "declaration-of-independence.docx", 1, null,
                "He has kept among us, in times of peace, Standing Armies without the Consent of our legislatures.",
                0.55, Map.of());
        RetrievedChunk quartered = new RetrievedChunk(
                "quartered", "doc-d", "declaration-of-independence.docx", 1, null,
                "For quartering large bodies of armed troops among us:",
                0.55, Map.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt()))
                .thenReturn(List.of(armies, quartered));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["armies"],"supportingQuote":"Standing Armies","reason":"原文写出常备军"}
                        """;
            }
            return "For quartering large bodies of armed troops among us: 国王把常备军驻在人民中间。";
        });

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的独立宣言，国王怎样把军队驻在人民中间？");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).contains("quartering large bodies of armed troops");
        assertThat(answer.answer()).doesNotContain("Armies");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
    }

    @Test
    void chineseQuarteringDoesNotUseTheStandingArmies() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt())).thenReturn(List.of(new RetrievedChunk(
                "armies", "doc-d", "declaration-of-independence.docx", 1, null,
                "He has kept among us, in times of peace, Standing Armies without the Consent of our legislatures.",
                0.55, Map.of())));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn("""
                {"supported":false,"supportingChunkIds":[],"supportingQuote":"","reason":"没有驻军"}
                """);

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的独立宣言，国王怎样把军队驻在人民中间？");

        assertThat(answer.refusalReason()).isEqualTo(EvidenceGate.INSUFFICIENT_EVIDENCE);
        assertThat(answer.answer()).startsWith("证据不足");
        assertThat(answer.answer()).doesNotContain("quartering");
        assertThat(answer.answer()).doesNotContain("Armies");
    }

    @Test
    void chineseStandingArmiesKeepsTheCitedSentence() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        RetrievedChunk quartered = new RetrievedChunk(
                "quartered", "doc-d", "declaration-of-independence.docx", 1, null,
                "For quartering large bodies of armed troops among us:",
                0.55, Map.of());
        RetrievedChunk armies = new RetrievedChunk(
                "armies", "doc-d", "declaration-of-independence.docx", 1, null,
                "He has kept among us, in times of peace, Standing Armies without the Consent of our legislatures.",
                0.55, Map.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt()))
                .thenReturn(List.of(quartered, armies));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["quartered"],"supportingQuote":"quartering large bodies of armed troops","reason":"原文写出驻军"}
                        """;
            }
            return "He has kept among us, in times of peace, Standing Armies without the Consent of our legislatures. 国王把军队驻在人民中间。";
        });

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的独立宣言，国王怎样在和平时期保留常备军？");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).contains("Standing Armies");
        assertThat(answer.answer()).doesNotContain("quartering");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
    }

    @Test
    void chineseStandingArmiesDoesNotUseTheQuartering() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt())).thenReturn(List.of(new RetrievedChunk(
                "quartered", "doc-d", "declaration-of-independence.docx", 1, null,
                "For quartering large bodies of armed troops among us:",
                0.55, Map.of())));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn("""
                {"supported":false,"supportingChunkIds":[],"supportingQuote":"","reason":"没有常备军"}
                """);

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的独立宣言，国王怎样在和平时期保留常备军？");

        assertThat(answer.refusalReason()).isEqualTo(EvidenceGate.INSUFFICIENT_EVIDENCE);
        assertThat(answer.answer()).startsWith("证据不足");
        assertThat(answer.answer()).doesNotContain("Armies");
        assertThat(answer.answer()).doesNotContain("quartering");
    }

    @Test
    void chineseMercenariesKeepsTheCitedSentence() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        RetrievedChunk seas = new RetrievedChunk(
                "seas", "doc-d", "declaration-of-independence.docx", 1, null,
                "For transporting us beyond Seas to be tried for pretended offences:",
                0.55, Map.of());
        RetrievedChunk mercenaries = new RetrievedChunk(
                "mercenaries", "doc-d", "declaration-of-independence.docx", 1, null,
                "He is at this time transporting large armies of foreign mercenaries to compleat the works of death, desolation and tyranny, already begun with circumstances of Cruelty & perfidy scarcely paralleled in the most barbarous ages, and totally unworthy of the Head of a civilized nation.",
                0.55, Map.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt()))
                .thenReturn(List.of(seas, mercenaries));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["seas"],"supportingQuote":"beyond Seas","reason":"原文写出海外受审"}
                        """;
            }
            return "He is at this time transporting large armies of foreign mercenaries to compleat the works of death, desolation and tyranny, already begun with circumstances of Cruelty & perfidy scarcely paralleled in the most barbarous ages, and totally unworthy of the Head of a civilized nation. 国王把人运到海外受审。";
        });

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的独立宣言，国王怎样运来外国雇佣军？");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).contains("foreign mercenaries");
        assertThat(answer.answer()).doesNotContain("beyond Seas");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
    }

    @Test
    void chineseMercenariesDoesNotUseTheSeaTransport() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt())).thenReturn(List.of(new RetrievedChunk(
                "seas", "doc-d", "declaration-of-independence.docx", 1, null,
                "For transporting us beyond Seas to be tried for pretended offences:",
                0.55, Map.of())));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn("""
                {"supported":false,"supportingChunkIds":[],"supportingQuote":"","reason":"没有雇佣军"}
                """);

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的独立宣言，国王怎样运来外国雇佣军？");

        assertThat(answer.refusalReason()).isEqualTo(EvidenceGate.INSUFFICIENT_EVIDENCE);
        assertThat(answer.answer()).startsWith("证据不足");
        assertThat(answer.answer()).doesNotContain("mercenaries");
        assertThat(answer.answer()).doesNotContain("Seas");
    }

    @Test
    void chineseForeignJurisdictionKeepsTheCitedSentence() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        RetrievedChunk british = new RetrievedChunk(
                "british", "doc-d", "declaration-of-independence.docx", 1, null,
                "Nor have We been wanting in attention to our British brethren. We have warned them from time to time of attempts by their legislature to extend an unwarrantable jurisdiction over us. We have reminded them of the circumstances of our emigration and settlement here.",
                0.55, Map.of());
        RetrievedChunk foreign = new RetrievedChunk(
                "foreign", "doc-d", "declaration-of-independence.docx", 1, null,
                "He has combined with others to subject us to a jurisdiction foreign to our constitution, and unacknowledged by our laws; giving his Assent to their Acts of pretended legislation:",
                0.55, Map.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt()))
                .thenReturn(List.of(british, foreign));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["british"],"supportingQuote":"unwarrantable jurisdiction","reason":"原文写出英国议会的管辖"}
                        """;
            }
            return "He has combined with others to subject us to a jurisdiction foreign to our constitution, and unacknowledged by our laws; giving his Assent to their Acts of pretended legislation: 英国议会把管辖扩到我们头上。";
        });

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的独立宣言，国王怎样把我们置于外国的管辖之下？");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).contains("jurisdiction foreign to our constitution");
        assertThat(answer.answer()).doesNotContain("unwarrantable");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
    }

    @Test
    void chineseForeignJurisdictionDoesNotUseTheBritishLegislature() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt())).thenReturn(List.of(new RetrievedChunk(
                "british", "doc-d", "declaration-of-independence.docx", 1, null,
                "Nor have We been wanting in attention to our British brethren. We have warned them from time to time of attempts by their legislature to extend an unwarrantable jurisdiction over us. We have reminded them of the circumstances of our emigration and settlement here.",
                0.55, Map.of())));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn("""
                {"supported":false,"supportingChunkIds":[],"supportingQuote":"","reason":"没有外国管辖"}
                """);

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的独立宣言，国王怎样把我们置于外国的管辖之下？");

        assertThat(answer.refusalReason()).isEqualTo(EvidenceGate.INSUFFICIENT_EVIDENCE);
        assertThat(answer.answer()).startsWith("证据不足");
        assertThat(answer.answer()).doesNotContain("unwarrantable");
        assertThat(answer.answer()).doesNotContain("constitution");
    }

    @Test
    void chineseBritishJurisdictionKeepsTheCitedSentence() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        RetrievedChunk foreign = new RetrievedChunk(
                "foreign", "doc-d", "declaration-of-independence.docx", 1, null,
                "He has combined with others to subject us to a jurisdiction foreign to our constitution, and unacknowledged by our laws; giving his Assent to their Acts of pretended legislation:",
                0.55, Map.of());
        RetrievedChunk british = new RetrievedChunk(
                "british", "doc-d", "declaration-of-independence.docx", 1, null,
                "Nor have We been wanting in attention to our British brethren. We have warned them from time to time of attempts by their legislature to extend an unwarrantable jurisdiction over us. We have reminded them of the circumstances of our emigration and settlement here.",
                0.55, Map.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt()))
                .thenReturn(List.of(foreign, british));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["foreign"],"supportingQuote":"jurisdiction foreign to our constitution","reason":"原文写出外国管辖"}
                        """;
            }
            return "We have warned them from time to time of attempts by their legislature to extend an unwarrantable jurisdiction over us. 国王把我们置于外国管辖之下。";
        });

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的独立宣言，英国议会怎样把管辖扩到我们头上？");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).contains("unwarrantable jurisdiction");
        assertThat(answer.answer()).doesNotContain("foreign to our constitution");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
    }

    @Test
    void chineseBritishJurisdictionDoesNotUseTheForeignComplaint() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt())).thenReturn(List.of(new RetrievedChunk(
                "foreign", "doc-d", "declaration-of-independence.docx", 1, null,
                "He has combined with others to subject us to a jurisdiction foreign to our constitution, and unacknowledged by our laws; giving his Assent to their Acts of pretended legislation:",
                0.55, Map.of())));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn("""
                {"supported":false,"supportingChunkIds":[],"supportingQuote":"","reason":"没有英国议会"}
                """);

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的独立宣言，英国议会怎样把管辖扩到我们头上？");

        assertThat(answer.refusalReason()).isEqualTo(EvidenceGate.INSUFFICIENT_EVIDENCE);
        assertThat(answer.answer()).startsWith("证据不足");
        assertThat(answer.answer()).doesNotContain("unwarrantable");
        assertThat(answer.answer()).doesNotContain("constitution");
    }

    @Test
    void chineseAllegianceKeepsTheCitedSentence() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        RetrievedChunk british = new RetrievedChunk(
                "british", "doc-d", "declaration-of-independence.docx", 1, null,
                "Nor have We been wanting in attention to our British brethren. We have warned them from time to time of attempts by their legislature to extend an unwarrantable jurisdiction over us. We have reminded them of the circumstances of our emigration and settlement here.",
                0.55, Map.of());
        RetrievedChunk crown = new RetrievedChunk(
                "crown", "doc-d", "declaration-of-independence.docx", 1, null,
                " all Allegiance to the British Crown, and that all political connection between them and the State of Great Britain, is and ought to be totally dissolved; and that as Free and Independent States, they have full Power to levy War, conclude Peace, contract Alliances, establish Commerce, and to do all other Acts and Things which Independent States may of right do.",
                0.55, Map.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt()))
                .thenReturn(List.of(british, crown));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["british"],"supportingQuote":"unwarrantable jurisdiction","reason":"原文写出英国议会"}
                        """;
            }
            return "all Allegiance to the British Crown, and that all political connection between them and the State of Great Britain, is and ought to be totally dissolved; and that as Free and Independent States, they have full Power to levy War, conclude Peace, contract Alliances, establish Commerce, and to do all other Acts and Things which Independent States may of right do. 英国议会把管辖扩到我们头上。";
        });

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的独立宣言，他们怎样解除对英国国王的效忠？");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).contains("Allegiance to the British Crown");
        assertThat(answer.answer()).contains("totally dissolved");
        assertThat(answer.answer()).doesNotContain("unwarrantable");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
    }

    @Test
    void chineseAllegianceDoesNotUseTheBritishLegislature() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt())).thenReturn(List.of(new RetrievedChunk(
                "british", "doc-d", "declaration-of-independence.docx", 1, null,
                "Nor have We been wanting in attention to our British brethren. We have warned them from time to time of attempts by their legislature to extend an unwarrantable jurisdiction over us. We have reminded them of the circumstances of our emigration and settlement here.",
                0.55, Map.of())));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn("""
                {"supported":false,"supportingChunkIds":[],"supportingQuote":"","reason":"没有效忠"}
                """);

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的独立宣言，他们怎样解除对英国国王的效忠？");

        assertThat(answer.refusalReason()).isEqualTo(EvidenceGate.INSUFFICIENT_EVIDENCE);
        assertThat(answer.answer()).startsWith("证据不足");
        assertThat(answer.answer()).doesNotContain("Allegiance");
        assertThat(answer.answer()).doesNotContain("unwarrantable");
    }

    @Test
    void chineseDissolvedHousesKeepsTheCitedSentence() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        RetrievedChunk crown = new RetrievedChunk(
                "crown", "doc-d", "declaration-of-independence.docx", 1, null,
                " all Allegiance to the British Crown, and that all political connection between them and the State of Great Britain, is and ought to be totally dissolved; and that as Free and Independent States, they have full Power to levy War, conclude Peace, contract Alliances, establish Commerce, and to do all other Acts and Things which Independent States may of right do.",
                0.55, Map.of());
        RetrievedChunk houses = new RetrievedChunk(
                "houses", "doc-d", "declaration-of-independence.docx", 1, null,
                "He has dissolved Representative Houses repeatedly, for opposing with manly firmness his invasions on the rights of the people.",
                0.55, Map.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt()))
                .thenReturn(List.of(crown, houses));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["crown"],"supportingQuote":"totally dissolved","reason":"原文写出解除效忠"}
                        """;
            }
            return "He has dissolved Representative Houses repeatedly, for opposing with manly firmness his invasions on the rights of the people. 他们解除了对英国国王的效忠。";
        });

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的独立宣言，国王怎样解散议会？");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).contains("dissolved Representative Houses");
        assertThat(answer.answer()).doesNotContain("Allegiance");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
    }

    @Test
    void chineseDissolvedHousesDoesNotUseTheAllegiance() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt())).thenReturn(List.of(new RetrievedChunk(
                "crown", "doc-d", "declaration-of-independence.docx", 1, null,
                " all Allegiance to the British Crown, and that all political connection between them and the State of Great Britain, is and ought to be totally dissolved; and that as Free and Independent States, they have full Power to levy War, conclude Peace, contract Alliances, establish Commerce, and to do all other Acts and Things which Independent States may of right do.",
                0.55, Map.of())));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn("""
                {"supported":false,"supportingChunkIds":[],"supportingQuote":"","reason":"没有解散议会"}
                """);

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的独立宣言，国王怎样解散议会？");

        assertThat(answer.refusalReason()).isEqualTo(EvidenceGate.INSUFFICIENT_EVIDENCE);
        assertThat(answer.answer()).startsWith("证据不足");
        assertThat(answer.answer()).doesNotContain("Representative");
        assertThat(answer.answer()).doesNotContain("Allegiance");
    }

    @Test
    void chineseSuspendedLegislaturesKeepsTheCitedSentence() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        RetrievedChunk armies = new RetrievedChunk(
                "armies", "doc-d", "declaration-of-independence.docx", 1, null,
                "He has kept among us, in times of peace, Standing Armies without the Consent of our legislatures.",
                0.55, Map.of());
        RetrievedChunk suspended = new RetrievedChunk(
                "suspended", "doc-d", "declaration-of-independence.docx", 1, null,
                "For suspending our own Legislatures, and declaring themselves invested with Power to legislate for us in all cases whatsoever.",
                0.55, Map.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt()))
                .thenReturn(List.of(armies, suspended));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["armies"],"supportingQuote":"Standing Armies","reason":"原文写出常备军"}
                        """;
            }
            return "For suspending our own Legislatures, and declaring themselves invested with Power to legislate for us in all cases whatsoever. 国王还保留了 Standing Armies。";
        });

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的独立宣言，国王怎样中止我们自己的立法机关？");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).contains("suspending our own Legislatures");
        assertThat(answer.answer()).contains("whatsoever");
        assertThat(answer.answer()).doesNotContain("Standing Armies");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
    }

    @Test
    void chineseSuspendedLegislaturesDoesNotUseTheStandingArmies() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt())).thenReturn(List.of(new RetrievedChunk(
                "armies", "doc-d", "declaration-of-independence.docx", 1, null,
                "He has kept among us, in times of peace, Standing Armies without the Consent of our legislatures.",
                0.55, Map.of())));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn("""
                {"supported":false,"supportingChunkIds":[],"supportingQuote":"","reason":"没有中止立法机关"}
                """);

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的独立宣言，国王怎样中止我们自己的立法机关？");

        assertThat(answer.refusalReason()).isEqualTo(EvidenceGate.INSUFFICIENT_EVIDENCE);
        assertThat(answer.answer()).startsWith("证据不足");
        assertThat(answer.answer()).doesNotContain("suspending");
        assertThat(answer.answer()).doesNotContain("Armies");
    }

    @Test
    void chineseMilitaryOverCivilKeepsTheCitedSentence() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        RetrievedChunk quartered = new RetrievedChunk(
                "quartered", "doc-d", "declaration-of-independence.docx", 1, null,
                "For quartering large bodies of armed troops among us:",
                0.55, Map.of());
        RetrievedChunk civil = new RetrievedChunk(
                "civil", "doc-d", "declaration-of-independence.docx", 1, null,
                "He has affected to render the Military independent of and superior to the Civil Power.",
                0.55, Map.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt()))
                .thenReturn(List.of(quartered, civil));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["quartered"],"supportingQuote":"quartering large bodies","reason":"原文写出驻军"}
                        """;
            }
            return "He has affected to render the Military independent of and superior to the Civil Power. 国王还把军队驻在人民中间。";
        });

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的独立宣言，国王怎样使军队凌驾于民政之上？");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).contains("Military independent of and superior to the Civil Power");
        assertThat(answer.answer()).doesNotContain("quartering");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
    }

    @Test
    void chineseMilitaryOverCivilDoesNotUseTheQuartering() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt())).thenReturn(List.of(new RetrievedChunk(
                "quartered", "doc-d", "declaration-of-independence.docx", 1, null,
                "For quartering large bodies of armed troops among us:",
                0.55, Map.of())));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn("""
                {"supported":false,"supportingChunkIds":[],"supportingQuote":"","reason":"没有军队凌驾民政"}
                """);

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的独立宣言，国王怎样使军队凌驾于民政之上？");

        assertThat(answer.refusalReason()).isEqualTo(EvidenceGate.INSUFFICIENT_EVIDENCE);
        assertThat(answer.answer()).startsWith("证据不足");
        assertThat(answer.answer()).doesNotContain("Military");
        assertThat(answer.answer()).doesNotContain("quartering");
    }

    @Test
    void chineseChartersKeepsTheCitedSentence() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        RetrievedChunk english = new RetrievedChunk(
                "english", "doc-d", "declaration-of-independence.docx", 1, null,
                "For abolishing the free System of English Laws in a neighbouring Province, establishing therein an Arbitrary government, and enlarging its Boundaries so as to render it at once an example and fit instrument for introducing the same absolute rule into these Colonies:",
                0.55, Map.of());
        RetrievedChunk charters = new RetrievedChunk(
                "charters", "doc-d", "declaration-of-independence.docx", 1, null,
                "For taking away our Charters, abolishing our most valuable Laws, and altering fundamentally the Forms of our Governments:",
                0.55, Map.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt()))
                .thenReturn(List.of(english, charters));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["english"],"supportingQuote":"English Laws","reason":"原文写出英国法律"}
                        """;
            }
            return "For taking away our Charters, abolishing our most valuable Laws, and altering fundamentally the Forms of our Governments: 国王废除了邻近省份的 English Laws。";
        });

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的独立宣言，国王怎样夺走我们的特许状？");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).contains("taking away our Charters");
        assertThat(answer.answer()).contains("fundamentally");
        assertThat(answer.answer()).doesNotContain("English Laws");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
    }

    @Test
    void chineseChartersDoesNotUseTheEnglishLaws() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt())).thenReturn(List.of(new RetrievedChunk(
                "english", "doc-d", "declaration-of-independence.docx", 1, null,
                "For abolishing the free System of English Laws in a neighbouring Province, establishing therein an Arbitrary government, and enlarging its Boundaries so as to render it at once an example and fit instrument for introducing the same absolute rule into these Colonies:",
                0.55, Map.of())));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn("""
                {"supported":false,"supportingChunkIds":[],"supportingQuote":"","reason":"没有特许状"}
                """);

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的独立宣言，国王怎样夺走我们的特许状？");

        assertThat(answer.refusalReason()).isEqualTo(EvidenceGate.INSUFFICIENT_EVIDENCE);
        assertThat(answer.answer()).startsWith("证据不足");
        assertThat(answer.answer()).doesNotContain("Charters");
        assertThat(answer.answer()).doesNotContain("English Laws");
    }

    @Test
    void chinesePetitionsKeepsTheCitedSentence() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        RetrievedChunk charters = new RetrievedChunk(
                "charters", "doc-d", "declaration-of-independence.docx", 1, null,
                "For taking away our Charters, abolishing our most valuable Laws, and altering fundamentally the Forms of our Governments:",
                0.55, Map.of());
        RetrievedChunk petitions = new RetrievedChunk(
                "petitions", "doc-d", "declaration-of-independence.docx", 1, null,
                "In every stage of these Oppressions We have Petitioned for Redress in the most humble terms: Our repeated Petitions have been answered only by repeated injury. A Prince, whose character is thus marked by every act which may define a Tyrant, is unfit to be the ruler of a free People.",
                0.55, Map.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt()))
                .thenReturn(List.of(charters, petitions));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["charters"],"supportingQuote":"taking away our Charters","reason":"原文写出特许状"}
                        """;
            }
            return "In every stage of these Oppressions We have Petitioned for Redress in the most humble terms: Our repeated Petitions have been answered only by repeated injury. A Prince, whose character is thus marked by every act which may define a Tyrant, is unfit to be the ruler of a free People.";
        });

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的独立宣言，他们的反复请愿得到了怎样的答复？");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).contains("repeated Petitions have been answered only by repeated injury");
        assertThat(answer.answer()).doesNotContain("Tyrant");
        assertThat(answer.answer()).doesNotContain("Charters");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
    }

    @Test
    void chinesePetitionsDoesNotUseTheCharters() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt())).thenReturn(List.of(new RetrievedChunk(
                "charters", "doc-d", "declaration-of-independence.docx", 1, null,
                "For taking away our Charters, abolishing our most valuable Laws, and altering fundamentally the Forms of our Governments:",
                0.55, Map.of())));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn("""
                {"supported":false,"supportingChunkIds":[],"supportingQuote":"","reason":"没有请愿"}
                """);

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的独立宣言，他们的反复请愿得到了怎样的答复？");

        assertThat(answer.refusalReason()).isEqualTo(EvidenceGate.INSUFFICIENT_EVIDENCE);
        assertThat(answer.answer()).startsWith("证据不足");
        assertThat(answer.answer()).doesNotContain("Petitions");
        assertThat(answer.answer()).doesNotContain("Charters");
    }

    @Test
    void chineseInsurrectionsKeepsTheCitedSentence() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        RetrievedChunk petitions = new RetrievedChunk(
                "petitions", "doc-d", "declaration-of-independence.docx", 1, null,
                "In every stage of these Oppressions We have Petitioned for Redress in the most humble terms: Our repeated Petitions have been answered only by repeated injury.",
                0.55, Map.of());
        RetrievedChunk insurrection = new RetrievedChunk(
                "insurrection", "doc-d", "declaration-of-independence.docx", 1, null,
                "He has excited domestic insurrections amongst us, and has endeavoured to bring on the inhabitants of our frontiers, the merciless Indian Savages, whose known rule of warfare, is an undistinguished destruction of all ages, sexes and conditions.",
                0.55, Map.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt()))
                .thenReturn(List.of(petitions, insurrection));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["petitions"],"supportingQuote":"repeated Petitions","reason":"原文写出请愿"}
                        """;
            }
            return "He has excited domestic insurrections amongst us, and has endeavoured to bring on the inhabitants of our frontiers, the merciless Indian Savages, whose known rule of warfare, is an undistinguished destruction of all ages, sexes and conditions. repeated Petitions have been answered only by repeated injury.";
        });

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的独立宣言，国王怎样在我们中间煽动内乱？");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).contains("excited domestic insurrections");
        assertThat(answer.answer()).contains("frontiers");
        assertThat(answer.answer()).doesNotContain("Petitions");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
    }

    @Test
    void chineseInsurrectionsDoesNotUseThePetitions() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt())).thenReturn(List.of(new RetrievedChunk(
                "petitions", "doc-d", "declaration-of-independence.docx", 1, null,
                "In every stage of these Oppressions We have Petitioned for Redress in the most humble terms: Our repeated Petitions have been answered only by repeated injury.",
                0.55, Map.of())));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn("""
                {"supported":false,"supportingChunkIds":[],"supportingQuote":"","reason":"没有内乱"}
                """);

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的独立宣言，国王怎样在我们中间煽动内乱？");

        assertThat(answer.refusalReason()).isEqualTo(EvidenceGate.INSUFFICIENT_EVIDENCE);
        assertThat(answer.answer()).startsWith("证据不足");
        assertThat(answer.answer()).doesNotContain("insurrections");
        assertThat(answer.answer()).doesNotContain("Petitions");
    }

    @Test
    void chineseNativeJusticeAppealKeepsTheCitedSentence() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        RetrievedChunk deaf = new RetrievedChunk(
                "deaf", "doc-d", "declaration-of-independence.docx", 1, null,
                "They too have been deaf to the voice of justice and of consanguinity.",
                0.55, Map.of());
        RetrievedChunk appeal = new RetrievedChunk(
                "appeal", "doc-d", "declaration-of-independence.docx", 1, null,
                "We have appealed to their native justice and magnanimity, and we have conjured them by the ties of our common kindred to disavow these usurpations, which would inevitably interrupt our connections and correspondence. They too have been deaf to the voice of justice and of consanguinity.",
                0.55, Map.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt()))
                .thenReturn(List.of(deaf, appeal));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["deaf"],"supportingQuote":"deaf to the voice of justice","reason":"原文写出充耳不闻"}
                        """;
            }
            return "We have appealed to their native justice and magnanimity, and we have conjured them by the ties of our common kindred to disavow these usurpations, which would inevitably interrupt our connections and correspondence. They too have been deaf to the voice of justice and of consanguinity.";
        });

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的独立宣言，他们向英国同胞的天良发出了什么呼吁？");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).contains("appealed to their native justice");
        assertThat(answer.answer()).contains("magnanimity");
        assertThat(answer.answer()).doesNotContain("deaf");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
    }

    @Test
    void chineseNativeJusticeAppealDoesNotUseTheDeafSentence() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt())).thenReturn(List.of(new RetrievedChunk(
                "deaf", "doc-d", "declaration-of-independence.docx", 1, null,
                "They too have been deaf to the voice of justice and of consanguinity.",
                0.55, Map.of())));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn("""
                {"supported":false,"supportingChunkIds":[],"supportingQuote":"","reason":"没有呼吁"}
                """);

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的独立宣言，他们向英国同胞的天良发出了什么呼吁？");

        assertThat(answer.refusalReason()).isEqualTo(EvidenceGate.INSUFFICIENT_EVIDENCE);
        assertThat(answer.answer()).startsWith("证据不足");
        assertThat(answer.answer()).doesNotContain("appealed");
        assertThat(answer.answer()).doesNotContain("deaf");
    }

    @Test
    void chinesePoliticalBandsKeepsTheCitedSentence() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        RetrievedChunk crown = new RetrievedChunk(
                "crown", "doc-d", "declaration-of-independence.docx", 1, null,
                "all Allegiance to the British Crown, and that all political connection between them and the State of Great Britain, is and ought to be totally dissolved.",
                0.55, Map.of());
        RetrievedChunk bands = new RetrievedChunk(
                "bands", "doc-d", "declaration-of-independence.docx", 1, null,
                "When in the Course of human events, it becomes necessary for one people to dissolve the political bands which have connected them with another.",
                0.55, Map.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt()))
                .thenReturn(List.of(crown, bands));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["crown"],"supportingQuote":"totally dissolved","reason":"原文写出解除效忠"}
                        """;
            }
            return "When in the Course of human events, it becomes necessary for one people to dissolve the political bands which have connected them with another. totally dissolved.";
        });

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的独立宣言，他们认为有必要解除什么联系？");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).contains("dissolve the political bands");
        assertThat(answer.answer()).doesNotContain("Allegiance");
        assertThat(answer.answer()).doesNotContain("totally dissolved");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
    }

    @Test
    void chinesePoliticalBandsDoesNotUseTheAllegiance() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt())).thenReturn(List.of(new RetrievedChunk(
                "crown", "doc-d", "declaration-of-independence.docx", 1, null,
                "all Allegiance to the British Crown, and that all political connection between them and the State of Great Britain, is and ought to be totally dissolved.",
                0.55, Map.of())));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn("""
                {"supported":false,"supportingChunkIds":[],"supportingQuote":"","reason":"没有解除联系"}
                """);

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的独立宣言，他们认为有必要解除什么联系？");

        assertThat(answer.refusalReason()).isEqualTo(EvidenceGate.INSUFFICIENT_EVIDENCE);
        assertThat(answer.answer()).startsWith("证据不足");
        assertThat(answer.answer()).doesNotContain("bands");
        assertThat(answer.answer()).doesNotContain("Allegiance");
    }

    @Test
    void chineseThrowOffGovernmentKeepsTheCitedSentence() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        RetrievedChunk tyranny = new RetrievedChunk(
                "tyranny", "doc-d", "declaration-of-independence.docx", 1, null,
                "The history of the present King of Great Britain is a history of repeated injuries and usurpations, all having in direct object the establishment of an absolute Tyranny over these States.",
                0.55, Map.of());
        RetrievedChunk despotism = new RetrievedChunk(
                "despotism", "doc-d", "declaration-of-independence.docx", 1, null,
                "But when a long train of abuses and usurpations, pursuing invariably the same Object evinces a design to reduce them under absolute Despotism, it is their right, it is their duty, to throw off such Government, and to provide new Guards for their future security.",
                0.55, Map.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt()))
                .thenReturn(List.of(tyranny, despotism));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["tyranny"],"supportingQuote":"absolute Tyranny","reason":"原文写出暴政"}
                        """;
            }
            return "But when a long train of abuses and usurpations, pursuing invariably the same Object evinces a design to reduce them under absolute Despotism, it is their right, it is their duty, to throw off such Government, and to provide new Guards for their future security. absolute Tyranny.";
        });

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的独立宣言，当一连串滥用表明要把他们置于专制之下时，他们有什么责任？");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).contains("throw off such Government");
        assertThat(answer.answer()).contains("Despotism");
        assertThat(answer.answer()).doesNotContain("Tyranny");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
    }

    @Test
    void chineseThrowOffGovernmentDoesNotUseTheTyranny() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt())).thenReturn(List.of(new RetrievedChunk(
                "tyranny", "doc-d", "declaration-of-independence.docx", 1, null,
                "The history of the present King of Great Britain is a history of repeated injuries and usurpations, all having in direct object the establishment of an absolute Tyranny over these States.",
                0.55, Map.of())));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn("""
                {"supported":false,"supportingChunkIds":[],"supportingQuote":"","reason":"没有摆脱专制"}
                """);

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的独立宣言，当一连串滥用表明要把他们置于专制之下时，他们有什么责任？");

        assertThat(answer.refusalReason()).isEqualTo(EvidenceGate.INSUFFICIENT_EVIDENCE);
        assertThat(answer.answer()).startsWith("证据不足");
        assertThat(answer.answer()).doesNotContain("Despotism");
        assertThat(answer.answer()).doesNotContain("Tyranny");
    }

    @Test
    void chineseAbsoluteTyrannyKeepsTheCitedSentence() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        RetrievedChunk despotism = new RetrievedChunk(
                "despotism", "doc-d", "declaration-of-independence.docx", 1, null,
                "But when a long train of abuses and usurpations, pursuing invariably the same Object evinces a design to reduce them under absolute Despotism, it is their right, it is their duty, to throw off such Government, and to provide new Guards for their future security.",
                0.55, Map.of());
        RetrievedChunk tyranny = new RetrievedChunk(
                "tyranny", "doc-d", "declaration-of-independence.docx", 1, null,
                "Such has been the patient sufferance of these Colonies. The history of the present King of Great Britain is a history of repeated injuries and usurpations, all having in direct object the establishment of an absolute Tyranny over these States. To prove this, let Facts be submitted to a candid world.",
                0.55, Map.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt()))
                .thenReturn(List.of(despotism, tyranny));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["despotism"],"supportingQuote":"throw off such Government","reason":"原文写出摆脱专制"}
                        """;
            }
            return "The history of the present King of Great Britain is a history of repeated injuries and usurpations, all having in direct object the establishment of an absolute Tyranny over these States. throw off such Government.";
        });

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的独立宣言，现在这位国王的历史要建立什么？");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).contains("absolute Tyranny over these States");
        assertThat(answer.answer()).doesNotContain("patient sufferance");
        assertThat(answer.answer()).doesNotContain("throw off");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
    }

    @Test
    void chineseAbsoluteTyrannyDoesNotUseTheThrowOff() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt())).thenReturn(List.of(new RetrievedChunk(
                "despotism", "doc-d", "declaration-of-independence.docx", 1, null,
                "But when a long train of abuses and usurpations, pursuing invariably the same Object evinces a design to reduce them under absolute Despotism, it is their right, it is their duty, to throw off such Government, and to provide new Guards for their future security.",
                0.55, Map.of())));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn("""
                {"supported":false,"supportingChunkIds":[],"supportingQuote":"","reason":"没有绝对暴政"}
                """);

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的独立宣言，现在这位国王的历史要建立什么？");

        assertThat(answer.refusalReason()).isEqualTo(EvidenceGate.INSUFFICIENT_EVIDENCE);
        assertThat(answer.answer()).startsWith("证据不足");
        assertThat(answer.answer()).doesNotContain("Tyranny");
        assertThat(answer.answer()).doesNotContain("Despotism");
    }

    @Test
    void chinesePatientSufferanceKeepsTheCitedSentence() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        RetrievedChunk tyranny = new RetrievedChunk(
                "tyranny", "doc-d", "declaration-of-independence.docx", 1, null,
                "The history of the present King of Great Britain is a history of repeated injuries and usurpations, all having in direct object the establishment of an absolute Tyranny over these States.",
                0.55, Map.of());
        RetrievedChunk sufferance = new RetrievedChunk(
                "sufferance", "doc-d", "declaration-of-independence.docx", 1, null,
                "--Such has been the patient sufferance of these Colonies; and such is now the necessity which constrains them to alter their former Systems of Government. The history of the present King of Great Britain is a history of repeated injuries and usurpations, all having in direct object the establishment of an absolute Tyranny over these States.",
                0.55, Map.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt()))
                .thenReturn(List.of(tyranny, sufferance));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["tyranny"],"supportingQuote":"absolute Tyranny","reason":"原文写出暴政"}
                        """;
            }
            return "--Such has been the patient sufferance of these Colonies; and such is now the necessity which constrains them to alter their former Systems of Government. absolute Tyranny.";
        });

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的独立宣言，这些殖民地一直在忍受什么？");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).contains("patient sufferance of these Colonies");
        assertThat(answer.answer()).doesNotContain("Tyranny");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
    }

    @Test
    void chinesePatientSufferanceDoesNotUseTheTyranny() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt())).thenReturn(List.of(new RetrievedChunk(
                "tyranny", "doc-d", "declaration-of-independence.docx", 1, null,
                "The history of the present King of Great Britain is a history of repeated injuries and usurpations, all having in direct object the establishment of an absolute Tyranny over these States.",
                0.55, Map.of())));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn("""
                {"supported":false,"supportingChunkIds":[],"supportingQuote":"","reason":"没有长期忍受"}
                """);

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的独立宣言，这些殖民地一直在忍受什么？");

        assertThat(answer.refusalReason()).isEqualTo(EvidenceGate.INSUFFICIENT_EVIDENCE);
        assertThat(answer.answer()).startsWith("证据不足");
        assertThat(answer.answer()).doesNotContain("sufferance");
        assertThat(answer.answer()).doesNotContain("Tyranny");
    }

    @Test
    void chineseHabeasCorpusKeepsTheCitedSentence() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        RetrievedChunk senate = new RetrievedChunk(
                "senate", "doc-c", "us-constitution.pdf", 1, null,
                "The Senate of the United States shall be composed of two Senators from each State, chosen by the legislature thereof, for six Years; and each Senator shall have one Vote.",
                0.55, Map.of());
        RetrievedChunk habeas = new RetrievedChunk(
                "habeas", "doc-c", "us-constitution.pdf", 5, null,
                "The Privilege of the Writ of Habeas Corpus shall not be suspended, unless when in Cases of Rebellion or Invasion the public Safety may require it.",
                0.55, Map.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt()))
                .thenReturn(List.of(senate, habeas));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["senate"],"supportingQuote":"six Years","reason":"原文写出参议员任期"}
                        """;
            }
            return "The Privilege of the Writ of Habeas Corpus shall not be suspended, unless when in Cases of Rebellion or Invasion the public Safety may require it. 任期是 six Years。";
        });

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的美国宪法，人身保护令在什么情况下才可以中止？");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).contains("Writ of Habeas Corpus");
        assertThat(answer.answer()).contains("Rebellion");
        assertThat(answer.answer()).doesNotContain("six Years");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
    }

    @Test
    void chineseHabeasCorpusDoesNotUseTheSenateTerm() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt())).thenReturn(List.of(new RetrievedChunk(
                "senate", "doc-c", "us-constitution.pdf", 1, null,
                "The Senate of the United States shall be composed of two Senators from each State, chosen by the legislature thereof, for six Years; and each Senator shall have one Vote.",
                0.55, Map.of())));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn("""
                {"supported":false,"supportingChunkIds":[],"supportingQuote":"","reason":"没有人身保护令"}
                """);

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的美国宪法，人身保护令在什么情况下才可以中止？");

        assertThat(answer.refusalReason()).isEqualTo(EvidenceGate.INSUFFICIENT_EVIDENCE);
        assertThat(answer.answer()).startsWith("证据不足");
        assertThat(answer.answer()).doesNotContain("Habeas");
        assertThat(answer.answer()).doesNotContain("six Years");
    }

    @Test
    void chineseImpeachmentConvictionKeepsTheCitedSentence() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        RetrievedChunk judgment = new RetrievedChunk(
                "judgment", "doc-c", "us-constitution.pdf", 2, null,
                "Judgment in cases of Impeachment shall not extend further than to removal from Office, and disqualification to hold and enjoy any Office of honor, Trust or Profit under the United States: but the Party convicted shall nevertheless be liable and subject to Indictment, Trial, Judgment and Punishment, according to Law.",
                0.55, Map.of());
        RetrievedChunk conviction = new RetrievedChunk(
                "conviction", "doc-c", "us-constitution.pdf", 2, null,
                "When the President of the United States is tried, the Chief Justice shall preside: And no Person shall be convicted without the Concurrence of two thirds of the Members present.",
                0.55, Map.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt()))
                .thenReturn(List.of(judgment, conviction));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["judgment"],"supportingQuote":"Party convicted","reason":"原文写出被定罪的人仍可被起诉"}
                        """;
            }
            return "When the President of the United States is tried, the Chief Justice shall preside: And no Person shall be convicted without the Concurrence of two thirds of the Members present. 仍然要受 Indictment。";
        });

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的美国宪法，弹劾案要有多少人同意才能定罪？");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).contains("Chief Justice");
        assertThat(answer.answer()).contains("two thirds of the Members present");
        assertThat(answer.answer()).doesNotContain("Indictment");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
    }

    @Test
    void chineseImpeachmentConvictionDoesNotUseTheJudgment() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt())).thenReturn(List.of(new RetrievedChunk(
                "judgment", "doc-c", "us-constitution.pdf", 2, null,
                "Judgment in cases of Impeachment shall not extend further than to removal from Office, and disqualification to hold and enjoy any Office of honor, Trust or Profit under the United States: but the Party convicted shall nevertheless be liable and subject to Indictment, Trial, Judgment and Punishment, according to Law.",
                0.55, Map.of())));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn("""
                {"supported":false,"supportingChunkIds":[],"supportingQuote":"","reason":"没有定罪人数"}
                """);

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的美国宪法，弹劾案要有多少人同意才能定罪？");

        assertThat(answer.refusalReason()).isEqualTo(EvidenceGate.INSUFFICIENT_EVIDENCE);
        assertThat(answer.answer()).startsWith("证据不足");
        assertThat(answer.answer()).doesNotContain("Chief Justice");
        assertThat(answer.answer()).doesNotContain("Indictment");
    }

    @Test
    void chinesePresidentialCompensationKeepsTheCitedSentence() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        RetrievedChunk term = new RetrievedChunk(
                "term", "doc-c", "us-constitution.pdf", 5, null,
                "He shall hold his Office during the Term of four Years, and, together with the Vice President chosen for the same Term, be elected, as follows.",
                0.55, Map.of());
        RetrievedChunk pay = new RetrievedChunk(
                "pay", "doc-c", "us-constitution.pdf", 6, null,
                "The President shall, at stated Times, receive for his Services, a Compensation, which shall neither be encreased nor diminished during the Period for which he shall have been elected, and he shall not receive within that Period any other Emolument from the United States, or any of them.",
                0.55, Map.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt()))
                .thenReturn(List.of(term, pay));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["term"],"supportingQuote":"Term of four Years","reason":"原文写出四年任期"}
                        """;
            }
            return "The President shall, at stated Times, receive for his Services, a Compensation, which shall neither be encreased nor diminished during the Period for which he shall have been elected, and he shall not receive within that Period any other Emolument from the United States, or any of them. 任期是 Term of four Years。";
        });

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的美国宪法，总统的俸给在任期内可以增减吗？");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).contains("encreased nor diminished");
        assertThat(answer.answer()).contains("Emolument");
        assertThat(answer.answer()).doesNotContain("Term of four Years");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
    }

    @Test
    void chinesePresidentialCompensationDoesNotUseTheTerm() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt())).thenReturn(List.of(new RetrievedChunk(
                "term", "doc-c", "us-constitution.pdf", 5, null,
                "He shall hold his Office during the Term of four Years, and, together with the Vice President chosen for the same Term, be elected, as follows.",
                0.55, Map.of())));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenReturn("""
                {"supported":false,"supportingChunkIds":[],"supportingQuote":"","reason":"没有俸给"}
                """);

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "根据已入库的美国宪法，总统的俸给在任期内可以增减吗？");

        assertThat(answer.refusalReason()).isEqualTo(EvidenceGate.INSUFFICIENT_EVIDENCE);
        assertThat(answer.answer()).startsWith("证据不足");
        assertThat(answer.answer()).doesNotContain("encreased");
        assertThat(answer.answer()).doesNotContain("Term of four Years");
    }

    @Test
    void dateQuestionKeepsTheMonthDayAndYear() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        RetrievedChunk cover = new RetrievedChunk(
                "cover", "doc-g", "gettysburg-address-scan.pdf", 1, null,
                "THE GETTYSBURG ADDRESS OF Abraham Lincoln NOVEMBER 19. 1863",
                0.55, Map.of());
        RetrievedChunk facsimile = new RetrievedChunk(
                "facsimile", "doc-g", "gettysburg-address-scan.pdf", 2, null,
                "Copied from Facsimile of the Original Manuscript published in The Century Magazine, February, 1894.",
                0.55, Map.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt()))
                .thenReturn(List.of(cover, facsimile));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["cover"],"supportingQuote":"Abraham Lincoln","reason":"封面写着林肯"}
                        """;
            }
            return "The cover says NOVEMBER 19. 1863. \"It was delivered in Pennsylvania.\"";
        });

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "According to the ingested Gettysburg Address pamphlet, on what date was the address given?");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).contains("NOVEMBER 19").contains("1863");
        assertThat(answer.answer()).doesNotContain("1894");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
    }

    @Test
    void missingPlaceRefusesTheTableHeader() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt())).thenReturn(List.of(new RetrievedChunk(
                "header", "doc-c", "census-1790-table.pdf", 1, null,
                "1790 census total population Total-population column transcribed from U.S. Census Bureau Table A-26.",
                0.55, Map.of())));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["header"],"supportingQuote":"1790 census total population","reason":"表头写出人口"}
                        """;
            }
            return "1790 census total population Total-population column transcribed from U.S.";
        });

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "According to the ingested 1790 census table, what was California's population?");

        assertThat(answer.refusalReason()).isEqualTo(RagQueryService.UNSUPPORTED_FACT);
        assertThat(answer.answer()).startsWith("证据不足");
        assertThat(answer.answer()).doesNotContain("California");
    }

    @Test
    void telephoneQuestionRefusesTheDatedCover() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of());
        when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt())).thenReturn(List.of(new RetrievedChunk(
                "cover", "doc-g", "gettysburg-address-scan.pdf", 1, null,
                "THE GETTYSBURG ADDRESS OF Abraham Lincoln NOVEMBER 19. 1863",
                0.55, Map.of())));
        lenient().when(chunkStore.expandAdjacent(anyList())).thenReturn(List.of());
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["cover"],"supportingQuote":"NOVEMBER 19. 1863","reason":"封面写出日期"}
                        """;
            }
            return "THE GETTYSBURG ADDRESS OF Abraham Lincoln NOVEMBER 19. 1863";
        });

        RagAnswer answer = new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4).ask(
                "According to the ingested Gettysburg Address pamphlet, what telephone number is printed for the printer?");

        assertThat(answer.refusalReason()).isEqualTo(RagQueryService.UNSUPPORTED_FACT);
        assertThat(answer.answer()).startsWith("证据不足");
        assertThat(answer.answer()).doesNotContain("1863");
    }

    @Test
    void peacetimeQuestionKeepsTheCitedKeepingSentence() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of(new RetrievedChunk(
                "army", "doc-b", "bill-of-rights-1689-scan.pdf", 1, null,
                "By raising and keeping a standing army within this kingdom in time of peace, without consent of Par liament, and quartering soldiers contrary to law.",
                0.92, Map.of())));
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["army"],"supportingQuote":"By raising and keeping a standing army within this kingdom in time of peace.","reason":"原句写出保留了什么"}
                        """;
            }
            return "因此在王国里保留的是常备军。";
        });

        RagAnswer answer = service().ask(
                "根据已入库的 1689 年权利法案扫描页，和平时期未经议会同意，在王国里保留了什么？");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).contains("standing army");
        assertThat(answer.answer()).doesNotContain("常备军");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
    }

    @Test
    void chinesePlaceQuestionKeepsTheCitedCount() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of(
                new RetrievedChunk(
                        "header", "doc-c", "census-1790-table.pdf", 1, null,
                        "1790 census total population Total-population column transcribed from U.S. Census Bureau Table A-26.",
                        0.92, Map.of()),
                new RetrievedChunk(
                        "maine", "doc-c", "census-1790-table.pdf", 2, null,
                        "State Total population Maine 96,540 New Hampshire 141,885.",
                        0.55, Map.of())));
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["header"],"supportingQuote":"1790 census total population","reason":"表头写出人口"}
                        """;
            }
            return "因此缅因州的人口没有写在表里。";
        });

        RagAnswer answer = service().ask("根据已入库的 1790 年人口普查表，缅因州的总人口是多少？");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).contains("96,540");
        assertThat(answer.answer()).doesNotContain("没有写");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
    }

    @Test
    void westVirginiaAliasDoesNotUseTheVirginiaCount() throws Exception {
        when(pythonClient.embed(anyList())).thenReturn(new EmbeddingResponse(1024, List.of(vector())));
        when(chunkStore.searchByCosine(anyList(), anyInt(), anyList())).thenReturn(List.of(
                new RetrievedChunk(
                        "virginia", "doc-c", "census-1790-table.pdf", 3, null,
                        "Virginia, present-day area 691,737.",
                        0.55, Map.of()),
                new RetrievedChunk(
                        "west", "doc-c", "census-1790-table.pdf", 3, null,
                        "West Virginia 55,873 formed from part of that state.",
                        0.55, Map.of())));
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("supportingChunkIds")) {
                return """
                        {"supported":true,"supportingChunkIds":["virginia"],"supportingQuote":"Virginia, present-day area 691,737.","reason":"表中写出弗吉尼亚"}
                        """;
            }
            return "因此西弗吉尼亚没有单独的人数。";
        });

        RagAnswer answer = service().ask("根据已入库的 1790 年人口普查表，西弗吉尼亚的总人口是多少？");

        assertThat(answer.refusalReason()).isNull();
        assertThat(answer.answer()).contains("55,873");
        assertThat(answer.answer()).doesNotContain("691,737");
        assertThat(answer.answer()).doesNotStartWith("证据不足");
    }

    private RagQueryService service() {
        try {
            lenient().when(chunkStore.searchLexical(anyList(), anyList(), anyList(), anyInt())).thenReturn(List.of());
        } catch (Exception ignored) {
            // stubbing only
        }
        return new RagQueryService(pythonClient, chunkStore, llmClient, 5, 0.4);
    }

    private List<Double> vector() {
        return Collections.nCopies(1024, 0.01);
    }

    private RetrievedChunk chunk(double similarity) {
        return chunk("chunk-1", "Scenic guide page one. Visitors can query attraction information.", similarity);
    }

    private RetrievedChunk chunk(String id, String content, double similarity) {
        return new RetrievedChunk(id, "doc-1", "scenic-guide.pdf", 1, null, content, similarity, Map.of());
    }

    private TraceStep step(RagAnswer answer, String name) {
        return answer.trace().steps().stream()
                .filter(item -> item.name().equals(name))
                .findFirst()
                .orElseThrow();
    }

    private String status(RagAnswer answer, String name) {
        return step(answer, name).status();
    }

    @SuppressWarnings("unchecked")
    private List<String> ids(TraceStep step, String key) {
        return (List<String>) step.details().get(key);
    }
}
