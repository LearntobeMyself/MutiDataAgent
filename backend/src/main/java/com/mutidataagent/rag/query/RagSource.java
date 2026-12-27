package com.mutidataagent.rag.query;

import java.util.Map;

public record RagSource(
        String chunkId,
        String documentId,
        String documentName,
        int page,
        String section,
        double similarity,
        String content,
        Map<String, Object> metadata,
        boolean aboveThreshold
) {
}
