package com.mutidataagent.rag;

import java.util.Map;

public record DocumentIngestResponse(
        String documentId,
        String documentName,
        int pageCount,
        int chunkCount,
        int embeddingCount,
        Map<Integer, Integer> chunksPerPage,
        long parseMs,
        long chunkMs,
        long embeddingMs,
        long storeMs,
        long totalMs,
        long elapsedTime,
        String status,
        String error
) {
}
