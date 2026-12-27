package com.mutidataagent.rag.store;

import com.mutidataagent.rag.chunk.TextChunk;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@Tag("integration")
class DocumentChunkStoreTest {

    @Autowired
    private DocumentChunkStore store;

    @Test
    void writesAndReadsA1024Vector() throws Exception {
        String documentId = UUID.randomUUID().toString();
        TextChunk chunk = new TextChunk(
                UUID.randomUUID().toString(),
                documentId,
                "shape-check.pdf",
                1,
                null,
                "shape check text",
                Map.of("chunkIndex", 1)
        );
        try {
            store.insert(List.of(chunk), List.of(java.util.Collections.nCopies(1024, 0.01)), documentId);
            List<StoredChunk> rows = store.findByDocument(documentId);
            assertThat(rows).hasSize(1);
            assertThat(rows.get(0).content()).isEqualTo("shape check text");
            assertThat(rows.get(0).page()).isEqualTo(1);
            assertThat(rows.get(0).section()).isNull();
            assertThat(rows.get(0).embeddingDimension()).isEqualTo(1024);
            assertThat(rows.get(0).documentName()).isEqualTo("shape-check.pdf");
        } finally {
            store.deleteDocument(documentId);
        }
    }

    @Test
    void cosineSearchRanksTheMatchingVectorFirst() throws Exception {
        String documentId = UUID.randomUUID().toString();
        TextChunk matching = chunk(documentId, 1, "matching attraction text");
        TextChunk other = chunk(documentId, 2, "unrelated database text");
        try {
            store.insert(List.of(matching, other), List.of(uniform(1.0), splitDirection()), documentId);
            List<RetrievedChunk> hits = store.searchByCosine(uniform(1.0), 5);
            assertThat(hits).isNotEmpty();
            assertThat(hits.get(0).content()).isEqualTo("matching attraction text");
            assertThat(hits.get(0).page()).isEqualTo(1);
            assertThat(hits.get(0).similarity()).isGreaterThan(0.99);
            assertThat(hits.get(0).chunkId()).isEqualTo(matching.id());
            assertThat(hits.get(0).documentName()).isEqualTo("cosine-check.pdf");
        } finally {
            store.deleteDocument(documentId);
        }
    }

    @Test
    void sameContentHashPointsAtTheExistingDocument() throws Exception {
        String documentId = UUID.randomUUID().toString();
        String hash = "hash-" + documentId;
        TextChunk chunk = chunk(documentId, 1, "same bytes should not be stored twice");
        try {
            store.insert(List.of(chunk), List.of(uniform(1.0)), hash);
            StoredDocument found = store.findByContentHash(hash);
            assertThat(found).isNotNull();
            assertThat(found.documentId()).isEqualTo(documentId);
            assertThat(found.documentName()).isEqualTo("cosine-check.pdf");
            assertThat(found.chunkCount()).isEqualTo(1);
            assertThat(found.chunksPerPage()).containsEntry(1, 1);
            assertThat(store.findByContentHash("missing-" + documentId)).isNull();
        } finally {
            store.deleteDocument(documentId);
        }
    }

    @Test
    void replacesOlderVectorsWhenTheSameFileNameIsStoredAgain() throws Exception {
        String olderId = UUID.randomUUID().toString();
        String newerId = UUID.randomUUID().toString();
        String otherId = UUID.randomUUID().toString();
        try {
            store.insert(List.of(named(olderId, "reparse-shelf.pdf", "旧向量甲旧九九")), List.of(uniform(0.2)), "old-" + olderId);
            store.insert(List.of(named(otherId, "reparse-other.pdf", "旁支文件应保留")), List.of(uniform(0.3)), "other-" + otherId);
            store.insert(List.of(named(newerId, "reparse-shelf.pdf", "新向量乙新八八")), List.of(uniform(0.4)), "new-" + newerId);
            assertThat(store.findByDocument(olderId)).isEmpty();
            assertThat(store.findByDocument(newerId)).extracting(StoredChunk::content).containsExactly("新向量乙新八八");
            assertThat(store.findByContentHash("old-" + olderId)).isNull();
            assertThat(store.findByContentHash("new-" + newerId).documentId()).isEqualTo(newerId);
            assertThat(store.findByDocument(otherId)).extracting(StoredChunk::content).containsExactly("旁支文件应保留");
        } finally {
            store.deleteDocument(olderId);
            store.deleteDocument(newerId);
            store.deleteDocument(otherId);
        }
    }

    @Test
    void cosineSearchCanStayInsideOneDocumentName() throws Exception {
        String leftId = UUID.randomUUID().toString();
        String rightId = UUID.randomUUID().toString();
        String leftName = "scope-left-" + leftId + ".pdf";
        String rightName = "scope-right-" + rightId + ".pdf";
        try {
            store.insert(List.of(named(leftId, leftName, "left scope text")), List.of(uniform(1.0)), "scope-l-" + leftId);
            store.insert(List.of(named(rightId, rightName, "right scope text")), List.of(splitDirection()), "scope-r-" + rightId);
            List<RetrievedChunk> onlyLeft = store.searchByCosine(uniform(1.0), 5, List.of(leftName));
            assertThat(onlyLeft).isNotEmpty();
            assertThat(onlyLeft).extracting(RetrievedChunk::documentName).containsOnly(leftName);
            assertThat(store.searchByCosine(uniform(1.0), 5, List.of("missing-" + leftId + ".pdf"))).isEmpty();
        } finally {
            store.deleteDocument(leftId);
            store.deleteDocument(rightId);
        }
    }

    @Test
    void activeVersionPointsAtLatestSequentialVersion() throws Exception {
        String olderId = UUID.randomUUID().toString();
        String newerId = UUID.randomUUID().toString();
        try {
            store.insert(List.of(named(olderId, "version-track.pdf", "第一版超过二十四字符的内容用于检测旧")),
                    List.of(uniform(0.2)), "t-old-" + olderId);
            assertThat(store.activeVersionId("version-track.pdf")).isEqualTo(olderId);

            store.insert(List.of(named(newerId, "version-track.pdf", "第二版超过二十四字符的内容用于检测新")),
                    List.of(uniform(0.4)), "t-new-" + newerId);
            assertThat(store.activeVersionId("version-track.pdf")).isEqualTo(newerId);
            assertThat(store.activeVersionId("missing.pdf")).isNull();
        } finally {
            store.deleteDocument(olderId);
            store.deleteDocument(newerId);
        }
    }

    @Test
    void concurrentSameNameUploadsLeaveOneActiveVersion() throws Exception {
        String name = "concurrent-shelf.pdf";
        int threads = 20;
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            ids.add(UUID.randomUUID().toString());
        }
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                final int idx = i;
                futures.add(pool.submit(() -> {
                    try {
                        ready.countDown();
                        go.await();
                        store.insert(
                                List.of(new TextChunk(UUID.randomUUID().toString(), ids.get(idx), name, 1, null,
                                        "并发版本内容第" + idx + "号超过二十四字符用于检测", Map.of("chunkIndex", 1))),
                                List.of(uniform(0.1 * (idx + 1))),
                                "c-" + ids.get(idx));
                    } catch (Exception ex) {
                        throw new RuntimeException(ex);
                    }
                }));
            }
            ready.await();
            go.countDown();
            for (Future<?> future : futures) {
                future.get(30, TimeUnit.SECONDS);
            }
            String active = store.activeVersionId(name);
            assertThat(active).isNotNull().isIn(ids);
            int versionsWithChunks = 0;
            for (String id : ids) {
                if (!store.findByDocument(id).isEmpty()) {
                    versionsWithChunks++;
                }
            }
            assertThat(versionsWithChunks).isEqualTo(1);
            assertThat(store.findByDocument(active)).hasSize(1);
        } finally {
            pool.shutdownNow();
            for (String id : ids) {
                store.deleteDocument(id);
            }
        }
    }

    @Test
    void afterUpdateOldLiteralIsNotRetrieved() throws Exception {
        String oldId = UUID.randomUUID().toString();
        String newId = UUID.randomUUID().toString();
        String oldText = "旧版本特征词甲九九这是旧文档内容超过二十四字符用于检测";
        String newText = "新版本特征词乙八八这是新文档内容超过二十四字符用于检测";
        try {
            store.insert(List.of(named(oldId, "versioned-shelf.pdf", oldText)), List.of(uniform(0.2)), "v-old-" + oldId);
            assertThat(store.searchLexical(List.of("旧版本特征词甲九九"), List.of(), List.of(), 5))
                    .extracting(RetrievedChunk::content).contains(oldText);

            store.insert(List.of(named(newId, "versioned-shelf.pdf", newText)), List.of(uniform(0.4)), "v-new-" + newId);

            assertThat(store.searchLexical(List.of("旧版本特征词甲九九"), List.of(), List.of(), 10))
                    .extracting(RetrievedChunk::content).isEmpty();
            assertThat(store.searchLexical(List.of("新版本特征词乙八八"), List.of(), List.of(), 10))
                    .extracting(RetrievedChunk::content).contains(newText);
        } finally {
            store.deleteDocument(oldId);
            store.deleteDocument(newId);
        }
    }

    private TextChunk named(String documentId, String documentName, String content) {
        return new TextChunk(
                UUID.randomUUID().toString(),
                documentId,
                documentName,
                1,
                null,
                content,
                Map.of("chunkIndex", 1)
        );
    }

    private TextChunk chunk(String documentId, int page, String content) {
        return new TextChunk(
                UUID.randomUUID().toString(),
                documentId,
                "cosine-check.pdf",
                page,
                null,
                content,
                Map.of("chunkIndex", page)
        );
    }

    private List<Double> uniform(double value) {
        return Collections.nCopies(1024, value);
    }

    private List<Double> splitDirection() {
        List<Double> values = new ArrayList<>(1024);
        for (int i = 0; i < 1024; i++) {
            values.add(i < 512 ? 1.0 : -1.0);
        }
        return values;
    }
}
