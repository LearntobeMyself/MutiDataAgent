package com.mutidataagent.rag.chunk;

import java.util.Map;

public record TextChunk(
        String id,
        String documentId,
        String documentName,
        int page,
        String section,
        String content,
        Map<String, Object> metadata
) {
}
