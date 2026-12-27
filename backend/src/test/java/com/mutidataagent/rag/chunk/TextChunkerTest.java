package com.mutidataagent.rag.chunk;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TextChunkerTest {

    @Test
    void keepsPageAndSkipsBlankText() {
        TextChunker chunker = new TextChunker(400);
        ChunkResult result = chunker.chunk("doc-1", "guide.pdf", List.of(
                new PageText(1, "Scenic guide.\n\nVisitors query attractions."),
                new PageText(2, "   \n"),
                new PageText(3, "Database systems support SQL.")
        ));
        assertThat(result.pageCount()).isEqualTo(3);
        assertThat(result.chunksPerPage()).containsEntry(1, 2).containsEntry(2, 0).containsEntry(3, 1);
        assertThat(result.chunks()).extracting(TextChunk::page).containsExactly(1, 1, 3);
        assertThat(result.chunks()).allMatch(chunk -> chunk.section() == null);
        assertThat(result.chunks().get(0).content()).isEqualTo("Scenic guide.");
        assertThat(result.chunks().get(0).metadata()).containsEntry("embeddingModel", "BAAI/bge-large-zh-v1.5");
        assertThat(result.chunks().get(0).documentName()).isEqualTo("guide.pdf");
    }

    @Test
    void splitsTextLongerThanTheLimit() {
        TextChunker chunker = new TextChunker(20);
        ChunkResult result = chunker.chunk("doc-2", "long.pdf", List.of(
                new PageText(1, "AAAA.BBBB.CCCC.DDDD.EEEE.")
        ));
        assertThat(result.chunks()).extracting(TextChunk::content)
                .containsExactly("AAAA.BBBB.CCCC.DDDD.", "EEEE.");
        assertThat(result.chunks()).allMatch(chunk -> chunk.page() == 1);
    }

    @Test
    void overlapKeepsEveryCharacterAndStaysWithinLimit() {
        TextChunker chunker = new TextChunker(10, 3);
        ChunkResult result = chunker.chunk("doc-3", "o.pdf", List.of(
                new PageText(1, "abcdefghijklmnopqrstuvwxyz")
        ));
        assertThat(result.chunks()).extracting(TextChunk::content)
                .containsExactly("abcdefghij", "hijklmnopq", "opqrstuvwx", "vwxyz");
        assertThat(result.chunks()).allMatch(chunk -> chunk.content().length() <= 10);
    }

    @Test
    void superLongUnpunctuatedTextIsNotLost() {
        TextChunker chunker = new TextChunker(400);
        String body = "字".repeat(900);
        ChunkResult result = chunker.chunk("doc-4", "long.txt", List.of(new PageText(1, body)));
        String joined = String.join("", result.chunks().stream().map(TextChunk::content).toList());
        assertThat(joined).isEqualTo(body);
        assertThat(result.chunks()).allMatch(chunk -> chunk.content().length() <= 400);
        assertThat(result.chunks().get(0).content()).hasSize(400);
        assertThat(result.chunks().get(result.chunks().size() - 1).content()).hasSize(100);
    }
}
