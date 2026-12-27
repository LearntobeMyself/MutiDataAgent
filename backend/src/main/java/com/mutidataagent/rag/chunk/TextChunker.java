package com.mutidataagent.rag.chunk;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Splits extracted page text into paragraphs, then into fixed-length pieces.
 * Section is left null because a plain text PDF does not identify chapters.
 */
public class TextChunker {

    private final int maxChars;
    private final int overlapChars;

    public TextChunker(int maxChars) {
        this(maxChars, 0);
    }

    public TextChunker(int maxChars, int overlapChars) {
        this.maxChars = maxChars;
        this.overlapChars = overlapChars;
    }

    public ChunkResult chunk(String documentId, String documentName, List<PageText> pages) {
        List<TextChunk> chunks = new ArrayList<>();
        Map<Integer, Integer> chunksPerPage = new LinkedHashMap<>();
        int chunkIndex = 0;
        for (PageText page : pages) {
            int pageChunks = 0;
            for (String paragraph : paragraphs(page.text())) {
                for (String piece : splitLong(paragraph)) {
                    chunkIndex++;
                    pageChunks++;
                    Map<String, Object> metadata = new LinkedHashMap<>();
                    metadata.put("chunkIndex", chunkIndex);
                    metadata.put("pageChunkIndex", pageChunks);
                    metadata.put("charCount", piece.length());
                    metadata.put("embeddingModel", "BAAI/bge-large-zh-v1.5");
                    chunks.add(new TextChunk(
                            UUID.randomUUID().toString(),
                            documentId,
                            documentName,
                            page.page(),
                            null,
                            piece,
                            metadata
                    ));
                }
            }
            chunksPerPage.put(page.page(), pageChunks);
        }
        return new ChunkResult(chunks, pages.size(), chunksPerPage);
    }

    private List<String> paragraphs(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        String normalized = text.replace("\r\n", "\n").replace('\r', '\n').trim();
        List<String> paragraphs = new ArrayList<>();
        for (String block : normalized.split("\\n\\s*\\n")) {
            String paragraph = block.replaceAll("\\s+", " ").trim();
            if (!paragraph.isEmpty()) {
                paragraphs.add(paragraph);
            }
        }
        return paragraphs;
    }

    private List<String> splitLong(String paragraph) {
        if (paragraph.length() <= maxChars) {
            return List.of(paragraph);
        }
        if (overlapChars > 0 && overlapChars < maxChars) {
            return slidingWindow(paragraph);
        }
        List<String> pieces = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String sentence : paragraph.split("(?<=[。！？.!?])")) {
            if (sentence.isEmpty()) {
                continue;
            }
            if (sentence.length() > maxChars) {
                flush(pieces, current);
                for (int start = 0; start < sentence.length(); start += maxChars) {
                    pieces.add(sentence.substring(start, Math.min(sentence.length(), start + maxChars)));
                }
                continue;
            }
            if (current.length() + sentence.length() > maxChars) {
                flush(pieces, current);
            }
            current.append(sentence);
        }
        flush(pieces, current);
        return pieces;
    }

    private void flush(List<String> pieces, StringBuilder current) {
        if (!current.isEmpty()) {
            pieces.add(current.toString());
            current.setLength(0);
        }
    }

    private List<String> slidingWindow(String paragraph) {
        List<String> pieces = new ArrayList<>();
        int step = maxChars - overlapChars;
        for (int start = 0; start < paragraph.length(); start += step) {
            pieces.add(paragraph.substring(start, Math.min(paragraph.length(), start + maxChars)));
        }
        return pieces;
    }
}
