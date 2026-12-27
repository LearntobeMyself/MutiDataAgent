package com.mutidataagent.rag.store;

import java.util.Map;

public record RetrievedChunk(
        String chunkId,
        String documentId,
        String documentName,
        int page,
        String section,
        String content,
        double similarity,
        Map<String, Object> metadata
) {
}
