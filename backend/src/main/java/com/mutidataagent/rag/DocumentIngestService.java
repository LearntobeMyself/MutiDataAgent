package com.mutidataagent.rag;

import com.mutidataagent.common.api.PublicError;
import com.mutidataagent.rag.chunk.ChunkResult;
import com.mutidataagent.rag.chunk.PageText;
import com.mutidataagent.rag.chunk.TextChunk;
import com.mutidataagent.rag.chunk.HeadingTextChunker;
import com.mutidataagent.rag.embed.EmbeddingVectors;
import com.mutidataagent.rag.python.DocumentPythonClient;
import com.mutidataagent.rag.python.EmbeddingResponse;
import com.mutidataagent.rag.python.ParsedDocument;
import com.mutidataagent.rag.python.ParsedHeading;
import com.mutidataagent.rag.python.ParsedPage;
import com.mutidataagent.rag.store.DocumentChunkStore;
import com.mutidataagent.rag.store.StoredChunk;
import com.mutidataagent.rag.store.StoredDocument;
import com.mutidataagent.rag.store.StoredDocumentSummary;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class DocumentIngestService {

    private static final Logger log = LoggerFactory.getLogger(DocumentIngestService.class);

    private final DocumentPythonClient pythonClient;
    private final DocumentChunkStore chunkStore;
    private final HeadingTextChunker chunker;
    private final int batchSize;

    public DocumentIngestService(
            DocumentPythonClient pythonClient,
            DocumentChunkStore chunkStore,
            @Value("${app.rag.chunk-max-chars}") int chunkMaxChars,
            @Value("${app.rag.chunk-overlap-chars:0}") int overlapChars,
            @Value("${app.rag.embedding-batch-size}") int batchSize) {
        this.pythonClient = pythonClient;
        this.chunkStore = chunkStore;
        this.chunker = new HeadingTextChunker(chunkMaxChars, overlapChars);
        this.batchSize = batchSize;
    }

    public List<StoredDocumentSummary> list() throws Exception {
        return chunkStore.listDocuments();
    }

    public boolean delete(String documentId) throws Exception {
        if (documentId == null || documentId.isBlank()) {
            throw new IllegalArgumentException("documentId is required");
        }
        String id = documentId.trim();
        boolean found = chunkStore.listDocuments().stream()
                .anyMatch(doc -> id.equals(doc.documentId()));
        if (!found) {
            return false;
        }
        chunkStore.deleteDocument(id);
        return true;
    }

    public DocumentIngestResponse ingest(String filename, byte[] pdf) {
        long started = System.nanoTime();
        String documentId = UUID.randomUUID().toString();
        String documentName = cleanName(filename);
        try {
            if (pdf == null || pdf.length == 0) {
                throw new IllegalArgumentException("PDF is empty");
            }
            String contentSha256 = ContentSha256.hex(pdf);
            StoredDocument existing = chunkStore.findByContentHash(contentSha256);
            if (existing != null && !storedTextIsGlued(existing.documentId())) {
                return new DocumentIngestResponse(
                        existing.documentId(),
                        existing.documentName(),
                        existing.pageCount(),
                        existing.chunkCount(),
                        existing.chunkCount(),
                        existing.chunksPerPage(),
                        0,
                        0,
                        0,
                        0,
                        elapsed(started),
                        elapsed(started),
                        "ALREADY_STORED",
                        null
                );
            }

            long parseStart = System.nanoTime();
            ParsedDocument parsed = pythonClient.parse(documentName, pdf);
            long parseMs = elapsed(parseStart);
            if (parsed == null || parsed.pages() == null) {
                throw new IllegalStateException("PDF parse returned no pages");
            }

            long chunkStart = System.nanoTime();
            List<PageText> pages = parsed.pages().stream()
                    .map(page -> new PageText(page.page(), page.text()))
                    .toList();
            List<ParsedHeading> headings = parsed.pages().stream()
                    .filter(page -> page.headings() != null)
                    .flatMap(page -> page.headings().stream())
                    .toList();
            ChunkResult chunked = chunker.chunk(documentId, documentName, pages, headings);
            List<TextChunk> chunks = stampPageCount(chunked.chunks(), parsed.pageCount());
            long chunkMs = elapsed(chunkStart);

            long embedStart = System.nanoTime();
            List<List<Double>> embeddings = embedAll(chunks);
            long embeddingMs = elapsed(embedStart);

            long storeStart = System.nanoTime();
            if (!chunks.isEmpty()) {
                chunkStore.insert(chunks, embeddings, contentSha256);
            } else {
                chunkStore.ensureSchema();
            }
            long storeMs = elapsed(storeStart);

            return new DocumentIngestResponse(
                    documentId,
                    documentName,
                    parsed.pageCount(),
                    chunked.chunks().size(),
                    embeddings.size(),
                    chunked.chunksPerPage(),
                    parseMs,
                    chunkMs,
                    embeddingMs,
                    storeMs,
                    elapsed(started),
                    elapsed(started),
                    "STORED",
                    null
            );
        } catch (Exception ex) {
            log.warn("document ingest failed name={}", documentName, ex);
            return new DocumentIngestResponse(
                    documentId,
                    documentName,
                    0,
                    0,
                    0,
                    Map.of(),
                    0,
                    0,
                    0,
                    0,
                    elapsed(started),
                    elapsed(started),
                    "FAILED",
                    PublicError.of(ex).message()
            );
        }
    }

    private List<List<Double>> embedAll(List<TextChunk> chunks) {
        List<List<Double>> embeddings = new ArrayList<>();
        for (int start = 0; start < chunks.size(); start += batchSize) {
            int end = Math.min(chunks.size(), start + batchSize);
            List<String> texts = chunks.subList(start, end).stream().map(TextChunk::content).toList();
            EmbeddingResponse response = pythonClient.embed(texts);
            if (response == null || response.embeddings() == null || response.embeddings().size() != texts.size()) {
                throw new IllegalStateException("embedding response does not match the chunk batch");
            }
            if (response.dimension() != EmbeddingVectors.DIMENSION) {
                throw new IllegalStateException("embedding dimension must be 1024");
            }
            for (List<Double> vector : response.embeddings()) {
                EmbeddingVectors.require(vector);
                embeddings.add(vector);
            }
        }
        return embeddings;
    }

    private List<TextChunk> stampPageCount(List<TextChunk> chunks, int pageCount) {
        List<TextChunk> stamped = new ArrayList<>();
        for (TextChunk chunk : chunks) {
            Map<String, Object> metadata = new LinkedHashMap<>(chunk.metadata());
            metadata.put("pageCount", pageCount);
            stamped.add(new TextChunk(
                    chunk.id(),
                    chunk.documentId(),
                    chunk.documentName(),
                    chunk.page(),
                    chunk.section(),
                    chunk.content(),
                    metadata
            ));
        }
        return stamped;
    }

    private boolean storedTextIsGlued(String documentId) throws Exception {
        for (StoredChunk chunk : chunkStore.findByDocument(documentId)) {
            if (GluedLatinRun.contains(chunk.content())) {
                return true;
            }
        }
        return false;
    }

    private String cleanName(String filename) {
        if (filename == null || filename.isBlank()) {
            return "document.pdf";
        }
        String name = filename.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        return slash >= 0 ? name.substring(slash + 1) : name;
    }

    private long elapsed(long started) {
        return (System.nanoTime() - started) / 1_000_000L;
    }
}
