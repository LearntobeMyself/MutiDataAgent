package com.mutidataagent.rag.store;

public record StoredDocumentSummary(
        String documentId,
        String documentName,
        int pageCount,
        int chunkCount
) {
}
