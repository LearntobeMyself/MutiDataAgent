package com.mutidataagent.rag.store;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DocumentChunkStoreTextTest {

    @Test
    void nullBytesAreRemovedBeforeStorage() {
        assertThat(DocumentChunkStore.withoutNull("Xiaomi\u0000 Ltd.")).isEqualTo("Xiaomi Ltd.");
        assertThat(DocumentChunkStore.withoutNull(null)).isNull();
    }
}
