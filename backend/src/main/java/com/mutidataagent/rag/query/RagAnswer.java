package com.mutidataagent.rag.query;

import com.mutidataagent.trace.ExecutionTrace;

import java.util.List;

public record RagAnswer(
        String question,
        String answer,
        List<RagSource> sources,
        RagRetrieval retrieval,
        RagElapsed elapsedMs,
        String error,
        ExecutionTrace trace,
        String refusalReason,
        GroundingReport grounding
) {
    public RagAnswer(
            String question,
            String answer,
            List<RagSource> sources,
            RagRetrieval retrieval,
            RagElapsed elapsedMs,
            String error,
            ExecutionTrace trace) {
        this(question, answer, sources, retrieval, elapsedMs, error, trace, null, null);
    }

    public RagAnswer(
            String question,
            String answer,
            List<RagSource> sources,
            RagRetrieval retrieval,
            RagElapsed elapsedMs,
            String error,
            ExecutionTrace trace,
            String refusalReason) {
        this(question, answer, sources, retrieval, elapsedMs, error, trace, refusalReason, null);
    }
}
