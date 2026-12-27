package com.mutidataagent.rag.chunk;

import com.mutidataagent.rag.python.ParsedHeading;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 依据标题（编号或 Python 元数据）把文档切块，并在 chunk 上保留章节路径。
 *
 * <p>无标题元数据的页面回退到纯段落切块（section 为 null）；有元数据时按章节栈切块。</p>
 */
public class HeadingTextChunker {

    private static final Pattern HEADING = Pattern.compile(
            "(?<=^|[。！？\\n])\\s*(\\d+(?:\\.\\d+)*)\\s+([\\u4e00-\\u9fff]{2,12})");

    private final int maxChars;
    private final int overlapChars;
    private final TextChunker plain;

    public HeadingTextChunker(int maxChars) {
        this(maxChars, 0);
    }

    public HeadingTextChunker(int maxChars, int overlapChars) {
        this.maxChars = maxChars;
        this.overlapChars = overlapChars;
        this.plain = new TextChunker(maxChars, overlapChars);
    }

    public ChunkResult chunk(String documentId, String documentName, List<PageText> pages) {
        return assemble(documentId, documentName, pages, List.of());
    }

    public ChunkResult chunk(String documentId, String documentName, List<PageText> pages,
                             List<ParsedHeading> headings) {
        return assemble(documentId, documentName, pages, headings == null ? List.of() : headings);
    }

    private ChunkResult assemble(String documentId, String documentName, List<PageText> pages,
                                 List<ParsedHeading> headings) {
        HeadingPathResolver resolver = new HeadingPathResolver();
        Map<Integer, List<ParsedHeading>> headingsByPage = groupHeadingsByPage(headings);
        List<TextChunk> chunks = new ArrayList<>();
        Map<Integer, Integer> chunksPerPage = new LinkedHashMap<>();
        int chunkIndex = 0;
        for (PageText page : pages) {
            List<Slice> slices = slices(page.text(), resolver,
                    headingsByPage.getOrDefault(page.page(), List.of()));
            int pageChunks = 0;
            if (slices.isEmpty()) {
                ChunkResult plainResult = plain.chunk(documentId, documentName, List.of(page));
                for (TextChunk chunk : plainResult.chunks()) {
                    chunkIndex++;
                    pageChunks++;
                    chunks.add(reindex(chunk, chunkIndex, pageChunks));
                }
            } else {
                for (Slice slice : slices) {
                    for (String piece : splitLong(slice.content())) {
                        chunkIndex++;
                        pageChunks++;
                        chunks.add(newChunk(documentId, documentName, page.page(),
                                slice.section(), slice.headingId(), piece, chunkIndex, pageChunks));
                    }
                }
            }
            chunksPerPage.put(page.page(), pageChunks);
        }
        return new ChunkResult(chunks, pages.size(), chunksPerPage);
    }

    private List<Slice> slices(String text, HeadingPathResolver resolver,
                               List<ParsedHeading> pageHeadings) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        String normalized = text.replace("\r\n", "\n").replace('\r', '\n');
        List<Marker> markers = pageHeadings.isEmpty()
                ? regexMarkers(normalized)
                : metadataMarkers(normalized, pageHeadings);
        if (markers.isEmpty()) {
            return List.of();
        }
        markers.sort(Comparator.comparingInt(Marker::offset));
        List<Marker> distinct = dedupe(markers);
        List<Slice> slices = new ArrayList<>();
        for (int i = 0; i < distinct.size(); i++) {
            Marker marker = distinct.get(i);
            String section = resolver.advance(marker.label(), marker.numbering(), marker.level());
            int end = i + 1 < distinct.size() ? distinct.get(i + 1).offset() : normalized.length();
            String content = normalized.substring(marker.offset(), end).replaceAll("\\s+", " ").trim();
            if (!content.isEmpty()) {
                slices.add(new Slice(section, marker.headingId(), content));
            }
        }
        return slices;
    }

    private List<Marker> regexMarkers(String normalized) {
        List<Marker> markers = new ArrayList<>();
        Matcher matcher = HEADING.matcher(normalized);
        while (matcher.find()) {
            if (HeadingPathResolver.isTocLine(lineAt(normalized, matcher.start()))) {
                continue;
            }
            String number = matcher.group(1);
            String title = matcher.group(2);
            markers.add(new Marker(matcher.start(), number + " " + title, number, 0, null));
        }
        return markers;
    }

    private static String lineAt(String text, int index) {
        int start = text.lastIndexOf('\n', index - 1) + 1;
        int end = text.indexOf('\n', index);
        if (end < 0) {
            end = text.length();
        }
        return text.substring(start, end);
    }

    private List<Marker> metadataMarkers(String normalized, List<ParsedHeading> pageHeadings) {
        List<Marker> markers = new ArrayList<>();
        for (ParsedHeading heading : pageHeadings) {
            String label = heading.text() == null ? "" : heading.text().strip();
            if (label.isEmpty() || HeadingPathResolver.isTocLine(label)) {
                continue;
            }
            int offset = normalized.indexOf(label);
            if (offset < 0) {
                continue;
            }
            markers.add(new Marker(offset, label, heading.numbering(), explicitLevel(heading), heading.id()));
        }
        if (markers.isEmpty()) {
            // 元数据定位失败时回退到编号正则，保证数字标题仍可切块。
            return regexMarkers(normalized);
        }
        return markers;
    }

    private static int explicitLevel(ParsedHeading heading) {
        int wordLevel = HeadingPathResolver.wordHeadingLevel(heading.wordHeading());
        if (wordLevel > 0) {
            return wordLevel;
        }
        if (heading.outlineLevel() != null && heading.outlineLevel() >= 0) {
            return heading.outlineLevel() + 1;
        }
        return 0;
    }

    private static List<Marker> dedupe(List<Marker> markers) {
        List<Marker> result = new ArrayList<>();
        Integer lastOffset = null;
        for (Marker marker : markers) {
            if (lastOffset != null && lastOffset == marker.offset()) {
                continue;
            }
            result.add(marker);
            lastOffset = marker.offset();
        }
        return result;
    }

    private static Map<Integer, List<ParsedHeading>> groupHeadingsByPage(List<ParsedHeading> headings) {
        Map<Integer, List<ParsedHeading>> result = new LinkedHashMap<>();
        for (ParsedHeading heading : headings) {
            if (heading == null || heading.page() == null) {
                continue;
            }
            result.computeIfAbsent(heading.page(), k -> new ArrayList<>()).add(heading);
        }
        return result;
    }

    private TextChunk newChunk(String documentId, String documentName, int page, String section,
                               String headingId, String piece, int chunkIndex, int pageChunkIndex) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("chunkIndex", chunkIndex);
        metadata.put("pageChunkIndex", pageChunkIndex);
        metadata.put("charCount", piece.length());
        metadata.put("embeddingModel", "BAAI/bge-large-zh-v1.5");
        if (headingId != null && !headingId.isBlank()) {
            metadata.put("headingId", headingId);
        }
        return new TextChunk(UUID.randomUUID().toString(), documentId, documentName, page,
                section, piece, metadata);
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
            if (current.length() + sentence.length() > maxChars && !current.isEmpty()) {
                pieces.add(current.toString());
                current.setLength(0);
            }
            current.append(sentence);
        }
        if (!current.isEmpty()) {
            pieces.add(current.toString());
        }
        return pieces;
    }

    private List<String> slidingWindow(String paragraph) {
        List<String> pieces = new ArrayList<>();
        int step = maxChars - overlapChars;
        for (int start = 0; start < paragraph.length(); start += step) {
            pieces.add(paragraph.substring(start, Math.min(paragraph.length(), start + maxChars)));
        }
        return pieces;
    }

    private TextChunk reindex(TextChunk chunk, int chunkIndex, int pageChunkIndex) {
        Map<String, Object> metadata = new LinkedHashMap<>(chunk.metadata());
        metadata.put("chunkIndex", chunkIndex);
        metadata.put("pageChunkIndex", pageChunkIndex);
        return new TextChunk(
                chunk.id(),
                chunk.documentId(),
                chunk.documentName(),
                chunk.page(),
                chunk.section(),
                chunk.content(),
                metadata
        );
    }

    private record Marker(int offset, String label, String numbering, int level, String headingId) {
    }

    private record Slice(String section, String headingId, String content) {
    }
}