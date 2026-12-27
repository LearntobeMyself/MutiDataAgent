package com.mutidataagent.rag.embed;

import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EmbeddingVectorsTest {

    @Test
    void rejectsWrongDimension() {
        assertThatThrownBy(() -> EmbeddingVectors.require(List.of(0.1, 0.2)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("1024");
    }

    @Test
    void rejectsNonFiniteValues() {
        List<Double> vector = new java.util.ArrayList<>(Collections.nCopies(1024, 0.1));
        vector.set(0, Double.NaN);
        assertThatThrownBy(() -> EmbeddingVectors.require(vector))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("non-finite");
    }
}
