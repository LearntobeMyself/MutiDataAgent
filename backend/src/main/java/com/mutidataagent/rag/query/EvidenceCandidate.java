package com.mutidataagent.rag.query;

import com.mutidataagent.rag.store.RetrievedChunk;

/**
 * 统一候选结构：一个检索命中块，不再用同一个 similarity 字段同时表示
 * 向量相似度、词法固定分和邻块分。向量命中与词法命中分别记录各自的分数。
 */
public record EvidenceCandidate(
        RetrievedChunk chunk,
        double vectorSimilarity,
        Double lexicalScore,
        boolean adjacent,
        boolean thresholdPassed,
        GateDecision gateDecision,
        String supportingQuote
) {

    public enum GateDecision {
        PENDING,
        ADMITTED,
        ADJACENT_CONTEXT
    }

    public static EvidenceCandidate vector(RetrievedChunk chunk) {
        return new EvidenceCandidate(chunk, chunk.similarity(), null, false, false, GateDecision.PENDING, "");
    }

    public static EvidenceCandidate lexical(RetrievedChunk chunk) {
        return new EvidenceCandidate(chunk, Double.NaN, chunk.similarity(), false, false, GateDecision.PENDING, "");
    }

    public static EvidenceCandidate adjacent(RetrievedChunk chunk) {
        return new EvidenceCandidate(chunk, Double.NaN, null, true, false, GateDecision.PENDING, "");
    }

    public String chunkId() {
        return chunk.chunkId();
    }

    public EvidenceCandidate withThresholdPassed(boolean passed) {
        return new EvidenceCandidate(chunk, vectorSimilarity, lexicalScore, adjacent, passed, gateDecision, supportingQuote);
    }

    public EvidenceCandidate withGateDecision(GateDecision decision) {
        return new EvidenceCandidate(chunk, vectorSimilarity, lexicalScore, adjacent, thresholdPassed, decision, supportingQuote);
    }

    public EvidenceCandidate withSupportingQuote(String quote) {
        return new EvidenceCandidate(chunk, vectorSimilarity, lexicalScore, adjacent, thresholdPassed, gateDecision, quote);
    }
}