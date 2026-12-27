package com.mutidataagent.rag.store;

import java.util.Map;

public record StoredDocument(
        String documentId,
        String documentName,
        int pageCount,
        int chunkCount,
        Map<Integer, Integer> chunksPerPage
) {
}
