package com.mutidataagent.rag.store;

public record StoredChunk(
        String id,
        String documentId,
        String documentName,
        int page,
        String section,
        String content,
        int embeddingDimension
) {
}
