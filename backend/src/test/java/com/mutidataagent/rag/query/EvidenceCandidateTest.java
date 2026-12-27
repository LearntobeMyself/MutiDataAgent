package com.mutidataagent.rag.query;

import com.mutidataagent.rag.store.RetrievedChunk;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class EvidenceCandidateTest {

    private static RetrievedChunk chunk(String id, double similarity) {
        return new RetrievedChunk(id, "d-1", "doc.pdf", 1, null, "content", similarity, Map.of());
    }

    @Test
    void vectorCandidateKeepsCosineScoreAndHasNoLexicalScore() {
        EvidenceCandidate candidate = EvidenceCandidate.vector(chunk("c1", 0.82));
        assertThat(candidate.vectorSimilarity()).isEqualTo(0.82);
        assertThat(candidate.lexicalScore()).isNull();
        assertThat(candidate.adjacent()).isFalse();
    }

    @Test
    void lexicalCandidateKeepsFixedLexicalScoreAndNoVectorScore() {
        EvidenceCandidate candidate = EvidenceCandidate.lexical(chunk("c2", 0.92));
        assertThat(candidate.lexicalScore()).isEqualTo(0.92);
        assertThat(Double.isNaN(candidate.vectorSimilarity())).isTrue();
        assertThat(candidate.adjacent()).isFalse();
    }

    @Test
    void adjacentCandidateHasNeitherScoreAndIsFlagged() {
        EvidenceCandidate candidate = EvidenceCandidate.adjacent(chunk("c3", 0.0));
        assertThat(candidate.adjacent()).isTrue();
        assertThat(candidate.lexicalScore()).isNull();
        assertThat(Double.isNaN(candidate.vectorSimilarity())).isTrue();
    }

    @Test
    void withMethodsAreImmutableAndPreserveOtherFields() {
        EvidenceCandidate original = EvidenceCandidate.vector(chunk("c1", 0.82));
        EvidenceCandidate updated = original.withThresholdPassed(true)
                .withGateDecision(EvidenceCandidate.GateDecision.ADMITTED)
                .withSupportingQuote("quote");
        assertThat(original.thresholdPassed()).isFalse();
        assertThat(updated.thresholdPassed()).isTrue();
        assertThat(updated.gateDecision()).isEqualTo(EvidenceCandidate.GateDecision.ADMITTED);
        assertThat(updated.supportingQuote()).isEqualTo("quote");
        assertThat(updated.vectorSimilarity()).isEqualTo(0.82);
    }
}