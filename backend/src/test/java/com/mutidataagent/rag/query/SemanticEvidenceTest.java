package com.mutidataagent.rag.query;

import com.mutidataagent.rag.store.RetrievedChunk;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class SemanticEvidenceTest {

    @Test
    void quoteMustComeFromTheCitedChunk() {
        List<RetrievedChunk> chunks = List.of(
                chunk("c1", "Bluetooth version: V5.0."),
                chunk("c2", "The north gate spare key code is KB03-GATE-4418."));
        SemanticEvidence.Verdict verdict = SemanticEvidence.verify("""
                {"supported":true,"supportingChunkIds":["c2"],"supportingQuote":"The north gate spare key code is KB03-GATE-4418.","reason":"code is stated"}
                """, chunks);

        assertThat(verdict.supported()).isTrue();
        assertThat(verdict.chunks()).extracting(RetrievedChunk::chunkId).containsExactly("c2");
    }

    @Test
    void translatedQuoteIsNotAccepted() {
        SemanticEvidence.Verdict verdict = SemanticEvidence.verify("""
                {"supported":true,"supportingChunkIds":["c2"],"supportingQuote":"北门备用钥匙密码是 KB03-GATE-4418。","reason":"translated"}
                """, List.of(chunk("c2", "The north gate spare key code is KB03-GATE-4418.")));

        assertThat(verdict.supported()).isFalse();
    }

    @Test
    void quoteFromAnotherChunkIsNotAccepted() {
        SemanticEvidence.Verdict verdict = SemanticEvidence.verify("""
                {"supported":true,"supportingChunkIds":["c1"],"supportingQuote":"The north gate spare key code is KB03-GATE-4418.","reason":"wrong id"}
                """, List.of(
                chunk("c1", "Bluetooth version: V5.0."),
                chunk("c2", "The north gate spare key code is KB03-GATE-4418.")));

        assertThat(verdict.supported()).isFalse();
    }

    @Test
    void fiveCharacterPoemLineIsASufficientQuote() {
        SemanticEvidence.Verdict verdict = SemanticEvidence.verify("""
                {"supported":true,"supportingChunkIds":["c1"],"supportingQuote":"处处闻啼鸟","reason":"line answers the question"}
                """, List.of(chunk("c1", "春眠不觉晓，处处闻啼鸟。夜来风雨声，花落知多少。")));

        assertThat(verdict.supported()).isTrue();
        assertThat(verdict.supportingQuote()).isEqualTo("处处闻啼鸟");
    }

    @Test
    void threeCharacterQuoteExpandsToTheSentenceAroundIt() {
        SemanticEvidence.Verdict verdict = SemanticEvidence.verify("""
                {"supported":true,"supportingChunkIds":["c1"],"supportingQuote":"闻啼鸟","reason":"short quote inside the line"}
                """, List.of(chunk("c1", "春眠不觉晓，处处闻啼鸟。")));

        assertThat(verdict.supported()).isTrue();
        assertThat(verdict.supportingQuote()).contains("闻啼鸟");
        assertThat(verdict.supportingQuote().length()).isGreaterThan(3);
    }

    @Test
    void punctuationAndTraditionalDifferencesStillMatchTheChunk() {
        SemanticEvidence.Verdict punctuated = SemanticEvidence.verify("""
                {"supported":true,"supportingChunkIds":["c1"],"supportingQuote":"三人行,必有我师焉","reason":"same sentence"}
                """, List.of(chunk("c1", "三人行，必有我师焉。")));
        assertThat(punctuated.supported()).isTrue();
        assertThat(punctuated.supportingQuote()).contains("三人行");

        SemanticEvidence.Verdict traditional = SemanticEvidence.verify("""
                {"supported":true,"supportingChunkIds":["c1"],"supportingQuote":"不亦乐乎","reason":"simplified citation"}
                """, List.of(chunk("c1", "有朋自遠方來，不亦樂乎？")));
        assertThat(traditional.supported()).isTrue();
        assertThat(traditional.supportingQuote()).contains("乐乎");
    }

    @Test
    void missingAttributeStaysUnsupported() {
        SemanticEvidence.Verdict verdict = SemanticEvidence.verify("""
                {"supported":false,"supportingChunkIds":[],"supportingQuote":"","reason":"no insurance amount"}
                """, List.of(chunk("c1", "二楼西侧接待室访客登记册编号 KB01-VISITOR-7301")));

        assertThat(verdict.supported()).isFalse();
        assertThat(verdict.chunks()).isEmpty();
    }

    private static RetrievedChunk chunk(String id, String content) {
        return new RetrievedChunk(id, "d", "doc.pdf", 1, null, content, 0.7, Map.of());
    }
}
