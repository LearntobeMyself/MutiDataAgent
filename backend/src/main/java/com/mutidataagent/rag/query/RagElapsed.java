package com.mutidataagent.rag.query;

public record RagElapsed(long embedding, long retrieval, long llm, long total) {
}
