package com.mutidataagent.rag.query;

/**
 * 一个从最终回答中拆出的、需要证据支撑的原子事实。
 */
public record AtomicClaim(
        String text,
        ClaimType type,
        String evidenceChunkId,
        String quote,
        ClaimStatus status
) {

    public enum ClaimType {
        NUMBER,
        DATE,
        ENTITY,
        QUOTED_SPAN,
        NEGATION,
        CONCLUSION
    }

    public enum ClaimStatus {
        SUPPORTED,
        UNSUPPORTED
    }
}