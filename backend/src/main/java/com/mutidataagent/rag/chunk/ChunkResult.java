package com.mutidataagent.rag.chunk;

import java.util.List;
import java.util.Map;

public record ChunkResult(
        List<TextChunk> chunks,
        int pageCount,
        Map<Integer, Integer> chunksPerPage
) {
}
