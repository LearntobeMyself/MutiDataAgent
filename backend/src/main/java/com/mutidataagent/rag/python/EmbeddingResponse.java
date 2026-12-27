package com.mutidataagent.rag.python;

import java.util.List;

public record EmbeddingResponse(int dimension, List<List<Double>> embeddings) {
}
