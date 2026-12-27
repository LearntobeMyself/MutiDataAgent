package com.mutidataagent.rag.embed;

import java.util.List;

public final class EmbeddingVectors {

    public static final int DIMENSION = 1024;

    private EmbeddingVectors() {
    }

    public static void require(List<Double> vector) {
        if (vector == null || vector.size() != DIMENSION) {
            int size = vector == null ? 0 : vector.size();
            throw new IllegalArgumentException("embedding dimension must be 1024, got " + size);
        }
        for (Double value : vector) {
            if (value == null || !Double.isFinite(value)) {
                throw new IllegalArgumentException("embedding contains a non-finite value");
            }
        }
    }
}
