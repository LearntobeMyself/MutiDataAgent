package com.mutidataagent.rag.chunk;

import com.mutidataagent.rag.python.ParsedHeading;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class HeadingTextChunkerMetadataTest {

    @Test
    void wordHeadingStylesAssignSections() {
        HeadingTextChunker chunker = new HeadingTextChunker(400);
        List<PageText> pages = List.of(new PageText(1,
                "1 概述\n\n正文内容甲。\n\n1.1 背景\n\n正文内容乙。"));
        List<ParsedHeading> headings = List.of(
                new ParsedHeading("p1-h1", "1 概述", 1, 18.0, true, "Heading1", 0, "1", null, null),
                new ParsedHeading("p1-h2", "1.1 背景", 1, 14.0, true, "Heading2", 1, "1.1", null, null)
        );
        ChunkResult result = chunker.chunk("doc", "word.docx", pages, headings);
        assertThat(sectionOf(result, "正文内容甲")).isEqualTo("1 概述");
        assertThat(sectionOf(result, "正文内容乙")).isEqualTo("1 概述 / 1.1 背景");
    }

    @Test
    void legalNumberingUsesMetadata() {
        HeadingTextChunker chunker = new HeadingTextChunker(400);
        List<PageText> pages = List.of(new PageText(1,
                "Article I Scope\n\nThis is scope.\n\nSection 2 Terms\n\nThis is terms."));
        List<ParsedHeading> headings = List.of(
                new ParsedHeading("p1-h1", "Article I Scope", 1, null, null, null, null, "Article I", null, null),
                new ParsedHeading("p1-h2", "Section 2 Terms", 1, null, null, null, null, "Section 2", null, null)
        );
        ChunkResult result = chunker.chunk("doc", "legal.docx", pages, headings);
        assertThat(sectionOf(result, "This is scope.")).isEqualTo("Article I Scope");
        assertThat(sectionOf(result, "This is terms.")).isEqualTo("Article I Scope / Section 2 Terms");
    }

    @Test
    void tocDotLeaderHeadingIsSkipped() {
        HeadingTextChunker chunker = new HeadingTextChunker(400);
        List<PageText> pages = List.of(new PageText(1, "1 概述……3\n\n正文内容。"));
        List<ParsedHeading> headings = List.of(
                new ParsedHeading("p1-h1", "1 概述……3", 1, null, null, null, null, "1", null, null)
        );
        ChunkResult result = chunker.chunk("doc", "toc.docx", pages, headings);
        assertThat(result.chunks()).allMatch(chunk -> chunk.section() == null);
    }

    @Test
    void headingIdIsPreservedInMetadata() {
        HeadingTextChunker chunker = new HeadingTextChunker(400);
        List<PageText> pages = List.of(new PageText(1, "1 概述\n\n正文内容。"));
        List<ParsedHeading> headings = List.of(
                new ParsedHeading("p1-h1", "1 概述", 1, 18.0, true, "Heading1", 0, "1", null, null)
        );
        ChunkResult result = chunker.chunk("doc", "w.docx", pages, headings);
        assertThat(result.chunks()).hasSize(1);
        assertThat(result.chunks().get(0).metadata()).containsEntry("headingId", "p1-h1");
    }

    @Test
    void overlapKeepsEveryCharacterUnderHeading() {
        HeadingTextChunker chunker = new HeadingTextChunker(10, 3);
        List<PageText> pages = List.of(new PageText(1, "1 概述 abcdefghijklmnopqrstuvwxyz"));
        List<ParsedHeading> headings = List.of(
                new ParsedHeading("p1-h1", "1 概述", 1, 18.0, true, "Heading1", 0, "1", null, null)
        );
        ChunkResult result = chunker.chunk("doc", "o.docx", pages, headings);
        assertThat(result.chunks()).isNotEmpty();
        assertThat(result.chunks()).allMatch(chunk -> chunk.content().length() <= 10);
        assertThat(result.chunks()).allMatch(chunk -> "p1-h1".equals(chunk.metadata().get("headingId")));
        // 滑动窗口覆盖整段内容，不丢字符。
        assertThat(result.chunks().get(0).content()).startsWith("1 概述 abc");
        String joined = result.chunks().stream().map(TextChunk::content).reduce("", String::concat);
        assertThat(joined).contains("vwxyz");
    }

    private String sectionOf(ChunkResult result, String evidence) {
        for (TextChunk chunk : result.chunks()) {
            if (chunk.content().contains(evidence)) {
                return chunk.section();
            }
        }
        return null;
    }
}