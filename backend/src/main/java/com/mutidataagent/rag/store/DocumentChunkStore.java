package com.mutidataagent.rag.store;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mutidataagent.rag.chunk.TextChunk;
import com.mutidataagent.rag.embed.EmbeddingVectors;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Component
public class DocumentChunkStore {

    private static final String SCHEMA = """
            CREATE EXTENSION IF NOT EXISTS vector;
            CREATE TABLE IF NOT EXISTS document_chunk (
                id UUID PRIMARY KEY,
                document_id UUID NOT NULL,
                document_name TEXT NOT NULL,
                page INTEGER NOT NULL,
                section TEXT,
                content TEXT NOT NULL,
                embedding vector(1024) NOT NULL,
                metadata JSONB NOT NULL,
                created_at TIMESTAMPTZ NOT NULL DEFAULT now()
            );
            CREATE INDEX IF NOT EXISTS document_chunk_document_id_idx ON document_chunk (document_id);
            ALTER TABLE document_chunk ADD COLUMN IF NOT EXISTS content_sha256 TEXT;
            CREATE INDEX IF NOT EXISTS document_chunk_content_sha256_idx ON document_chunk (content_sha256);
            CREATE TABLE IF NOT EXISTS document_version (
                id UUID PRIMARY KEY,
                document_name TEXT NOT NULL,
                content_sha256 TEXT NOT NULL,
                is_active BOOLEAN NOT NULL DEFAULT FALSE,
                created_at TIMESTAMPTZ NOT NULL DEFAULT now()
            );
            CREATE UNIQUE INDEX IF NOT EXISTS document_version_active_name_idx ON document_version (document_name) WHERE is_active;
            """;

    private final DataSource postgresDataSource;
    private final ObjectMapper objectMapper;

    public DocumentChunkStore(
            @Qualifier("postgresDataSource") DataSource postgresDataSource,
            ObjectMapper objectMapper) {
        this.postgresDataSource = postgresDataSource;
        this.objectMapper = objectMapper;
    }

    static String withoutNull(String value) {
        if (value == null || value.indexOf('\u0000') < 0) {
            return value;
        }
        return value.replace("\u0000", "");
    }

    public void ensureSchema() throws Exception {
        try (Connection connection = postgresDataSource.getConnection();
             Statement statement = connection.createStatement()) {
            for (String sql : SCHEMA.split(";")) {
                String trimmed = sql.trim();
                if (!trimmed.isEmpty()) {
                    statement.execute(trimmed);
                }
            }
        }
    }

    public void insert(List<TextChunk> chunks, List<List<Double>> embeddings, String contentSha256) throws Exception {
        if (chunks.size() != embeddings.size()) {
            throw new IllegalArgumentException("chunk count and embedding count differ");
        }
        if (contentSha256 == null || contentSha256.isBlank()) {
            throw new IllegalArgumentException("content hash is required");
        }
        ensureSchema();
        String documentName = chunks.get(0).documentName();
        String documentId = chunks.get(0).documentId();
        String idempotentLockSql = "SELECT pg_advisory_xact_lock(hashtext(?))";
        String deactivateSql = "UPDATE document_version SET is_active = FALSE WHERE document_name = ? AND is_active AND id <> ?::uuid";
        String deleteChunksSql = "DELETE FROM document_chunk WHERE document_name = ? AND document_id <> ?::uuid";
        String insertVersionSql = """
                INSERT INTO document_version (id, document_name, content_sha256, is_active)
                VALUES (?::uuid, ?, ?, TRUE)
                """;
        String insertChunkSql = """
                INSERT INTO document_chunk
                    (id, document_id, document_name, page, section, content, embedding, metadata, content_sha256)
                VALUES (?::uuid, ?::uuid, ?, ?, ?, ?, ?::vector, ?::jsonb, ?)
                """;
        try (Connection connection = postgresDataSource.getConnection()) {
            connection.setAutoCommit(false);
            // 同名上传串行化，避免两个事务各自删旧插新后留下两个 active 版本。
            try (PreparedStatement lock = connection.prepareStatement(idempotentLockSql)) {
                lock.setString(1, documentName);
                lock.executeQuery().close();
            }
            try (PreparedStatement deactivate = connection.prepareStatement(deactivateSql)) {
                deactivate.setString(1, documentName);
                deactivate.setString(2, documentId);
                deactivate.executeUpdate();
            }
            try (PreparedStatement deleteChunks = connection.prepareStatement(deleteChunksSql)) {
                deleteChunks.setString(1, documentName);
                deleteChunks.setString(2, documentId);
                deleteChunks.executeUpdate();
            }
            try (PreparedStatement version = connection.prepareStatement(insertVersionSql)) {
                version.setString(1, documentId);
                version.setString(2, documentName);
                version.setString(3, contentSha256);
                version.executeUpdate();
            }
            try (PreparedStatement statement = connection.prepareStatement(insertChunkSql)) {
                for (int i = 0; i < chunks.size(); i++) {
                    TextChunk chunk = chunks.get(i);
                    List<Double> embedding = embeddings.get(i);
                    EmbeddingVectors.require(embedding);
                    statement.setString(1, chunk.id());
                    statement.setString(2, chunk.documentId());
                    statement.setString(3, chunk.documentName());
                    statement.setInt(4, chunk.page());
                    statement.setString(5, withoutNull(chunk.section()));
                    statement.setString(6, withoutNull(chunk.content()));
                    statement.setString(7, toVectorLiteral(embedding));
                    statement.setString(8, objectMapper.writeValueAsString(chunk.metadata()));
                    statement.setString(9, contentSha256);
                    statement.addBatch();
                }
                statement.executeBatch();
            }
            connection.commit();
        }
    }

    public List<StoredChunk> findByDocument(String documentId) throws Exception {
        String sql = """
                SELECT id::text, document_id::text, document_name, page, section, content,
                       vector_dims(embedding)
                FROM document_chunk
                WHERE document_id = ?::uuid
                ORDER BY page, id
                """;
        List<StoredChunk> rows = new ArrayList<>();
        try (Connection connection = postgresDataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, documentId);
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    rows.add(new StoredChunk(
                            resultSet.getString(1),
                            resultSet.getString(2),
                            resultSet.getString(3),
                            resultSet.getInt(4),
                            resultSet.getString(5),
                            resultSet.getString(6),
                            resultSet.getInt(7)
                    ));
                }
            }
        }
        return rows;
    }

    public StoredDocument findByContentHash(String contentSha256) throws Exception {
        if (contentSha256 == null || contentSha256.isBlank()) {
            return null;
        }
        ensureSchema();
        String sql = """
                SELECT document_id::text, document_name, page, metadata::text
                FROM document_chunk
                WHERE content_sha256 = ?
                ORDER BY created_at, page, id
                """;
        String documentId = null;
        String documentName = null;
        int pageCount = 0;
        int chunkCount = 0;
        Map<Integer, Integer> chunksPerPage = new java.util.LinkedHashMap<>();
        try (Connection connection = postgresDataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, contentSha256);
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    String rowDocumentId = resultSet.getString(1);
                    if (documentId == null) {
                        documentId = rowDocumentId;
                        documentName = resultSet.getString(2);
                    }
                    if (!documentId.equals(rowDocumentId)) {
                        continue;
                    }
                    int page = resultSet.getInt(3);
                    chunkCount++;
                    chunksPerPage.merge(page, 1, Integer::sum);
                    pageCount = Math.max(pageCount, page);
                    pageCount = Math.max(pageCount, pageCountFrom(resultSet.getString(4)));
                }
            }
        }
        if (documentId == null) {
            return null;
        }
        return new StoredDocument(documentId, documentName, pageCount, chunkCount, chunksPerPage);
    }

    public void deleteDocument(String documentId) throws Exception {
        try (Connection connection = postgresDataSource.getConnection()) {
            connection.setAutoCommit(false);
            try (PreparedStatement chunks = connection.prepareStatement(
                    "DELETE FROM document_chunk WHERE document_id = ?::uuid")) {
                chunks.setString(1, documentId);
                chunks.executeUpdate();
            }
            try (PreparedStatement version = connection.prepareStatement(
                    "DELETE FROM document_version WHERE id = ?::uuid")) {
                version.setString(1, documentId);
                version.executeUpdate();
            }
            connection.commit();
        }
    }

    public String activeVersionId(String documentName) throws Exception {
        ensureSchema();
        String sql = """
                SELECT id::text
                FROM document_version
                WHERE document_name = ? AND is_active
                """;
        try (Connection connection = postgresDataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, documentName);
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next() ? resultSet.getString(1) : null;
            }
        }
    }

    public List<RetrievedChunk> searchByCosine(List<Double> query, int topK) throws Exception {
        return searchByCosine(query, topK, List.of());
    }

    public List<RetrievedChunk> searchByCosine(List<Double> query, int topK, List<String> documentNames) throws Exception {
        EmbeddingVectors.require(query);
        if (topK < 1) {
            throw new IllegalArgumentException("topK must be positive");
        }
        List<String> names = new ArrayList<>();
        if (documentNames != null) {
            for (String name : documentNames) {
                if (name != null && !name.isBlank()) {
                    names.add(name);
                }
            }
        }
        ensureSchema();
        String literal = toVectorLiteral(query);
        String sql = names.isEmpty()
                ? """
                SELECT id::text, document_id::text, document_name, page, section, content,
                       metadata::text, 1 - (embedding <=> ?::vector) AS similarity
                FROM document_chunk
                ORDER BY embedding <=> ?::vector
                LIMIT ?
                """
                : """
                SELECT id::text, document_id::text, document_name, page, section, content,
                       metadata::text, 1 - (embedding <=> ?::vector) AS similarity
                FROM document_chunk
                WHERE document_name = ANY (?)
                ORDER BY embedding <=> ?::vector
                LIMIT ?
                """;
        List<RetrievedChunk> rows = new ArrayList<>();
        try (Connection connection = postgresDataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            if (names.isEmpty()) {
                statement.setString(1, literal);
                statement.setString(2, literal);
                statement.setInt(3, topK);
            } else {
                statement.setString(1, literal);
                statement.setArray(2, connection.createArrayOf("text", names.toArray(String[]::new)));
                statement.setString(3, literal);
                statement.setInt(4, topK);
            }
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    rows.add(new RetrievedChunk(
                            resultSet.getString(1),
                            resultSet.getString(2),
                            resultSet.getString(3),
                            resultSet.getInt(4),
                            resultSet.getString(5),
                            resultSet.getString(6),
                            resultSet.getDouble(8),
                            metadata(resultSet.getString(7))
                    ));
                }
            }
        }
        return rows;
    }

    /**
     * Adds nearby chunk context without increasing the
     * vector-search Top-K. Narrative answers frequently sit one chunk before or
     * after the sentence that best matches the question.
     */
    public List<RetrievedChunk> expandAdjacent(List<RetrievedChunk> hits) throws Exception {
        if (hits == null || hits.isEmpty()) {
            return List.of();
        }
        LinkedHashMap<String, RetrievedChunk> expanded = new LinkedHashMap<>();
        hits.forEach(hit -> expanded.put(hit.chunkId(), hit));
        String sql = """
                SELECT id::text, document_id::text, document_name, page, section, content, metadata::text
                FROM document_chunk
                WHERE document_id = ?::uuid
                  AND (metadata->>'chunkIndex')::int BETWEEN ? AND ?
                ORDER BY (metadata->>'chunkIndex')::int
                """;
        try (Connection connection = postgresDataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            LinkedHashSet<String> lookedUp = new LinkedHashSet<>();
            for (RetrievedChunk hit : hits) {
                Object rawIndex = hit.metadata() == null ? null : hit.metadata().get("chunkIndex");
                if (!(rawIndex instanceof Number number)) {
                    continue;
                }
                int index = number.intValue();
                String lookup = hit.documentId() + ":" + index;
                if (!lookedUp.add(lookup)) {
                    continue;
                }
                statement.setString(1, hit.documentId());
                statement.setInt(2, Math.max(0, index - 2));
                statement.setInt(3, index + 2);
                try (ResultSet resultSet = statement.executeQuery()) {
                    while (resultSet.next()) {
                        String id = resultSet.getString(1);
                        if (expanded.containsKey(id)) {
                            continue;
                        }
                        Map<String, Object> neighborMetadata =
                                new LinkedHashMap<>(metadata(resultSet.getString(7)));
                        neighborMetadata.put("contextExpansion", true);
                        expanded.put(id, new RetrievedChunk(
                                id,
                                resultSet.getString(2),
                                resultSet.getString(3),
                                resultSet.getInt(4),
                                resultSet.getString(5),
                                resultSet.getString(6),
                                0.0,
                                Map.copyOf(neighborMetadata)));
                    }
                }
            }
        }
        return List.copyOf(expanded.values());
    }


    /**
     * Lexical fallback for distinctive phrases and work-title aliases that
     * pure vector search often ranks below unrelated paraphrases.
     */
    public List<RetrievedChunk> searchLexical(
            List<String> phrases,
            List<String> keywords,
            List<String> documentNames,
            int limit) throws Exception {
        if (limit < 1) {
            throw new IllegalArgumentException("limit must be positive");
        }
        List<String> needles = new ArrayList<>();
        if (phrases != null) {
            for (String phrase : phrases) {
                if (phrase != null && !phrase.isBlank() && phrase.length() <= 80) {
                    needles.add(phrase.trim());
                }
            }
        }
        if (keywords != null) {
            for (String keyword : keywords) {
                if (keyword != null && !keyword.isBlank() && keyword.length() <= 40) {
                    needles.add(keyword.trim());
                }
            }
        }
        List<String> names = new ArrayList<>();
        if (documentNames != null) {
            for (String name : documentNames) {
                if (name != null && !name.isBlank()) {
                    names.add(name);
                }
            }
        }
        if (needles.isEmpty() && names.isEmpty()) {
            return List.of();
        }
        ensureSchema();
        LinkedHashMap<String, RetrievedChunk> ranked = new LinkedHashMap<>();
        try (Connection connection = postgresDataSource.getConnection()) {
            if (!needles.isEmpty()) {
                StringBuilder sql = new StringBuilder("""
                        SELECT id::text, document_id::text, document_name, page, section, content,
                               metadata::text, 0.92 AS similarity
                        FROM document_chunk
                        WHERE (
                        """);
                for (int i = 0; i < needles.size(); i++) {
                    if (i > 0) {
                        sql.append(" OR ");
                    }
                    sql.append("position(lower(?) in lower(content)) > 0");
                }
                sql.append(')');
                if (!names.isEmpty()) {
                    sql.append(" AND document_name = ANY (?)");
                }
                sql.append(" ORDER BY (");
                for (int i = 0; i < needles.size(); i++) {
                    if (i > 0) {
                        sql.append(" + ");
                    }
                    sql.append("(CASE WHEN position(lower(?) in lower(content)) > 0 THEN 1 ELSE 0 END)");
                }
                sql.append(") DESC, char_length(content) ASC LIMIT ?");
                try (PreparedStatement statement = connection.prepareStatement(sql.toString())) {
                    int index = 1;
                    for (String needle : needles) {
                        statement.setString(index++, needle.toLowerCase(Locale.ROOT));
                    }
                    if (!names.isEmpty()) {
                        statement.setArray(index++, connection.createArrayOf("text", names.toArray(String[]::new)));
                    }
                    for (String needle : needles) {
                        statement.setString(index++, needle.toLowerCase(Locale.ROOT));
                    }
                    statement.setInt(index, Math.max(limit, needles.size() * 2));
                    addRows(ranked, statement);
                }
            }
            if (!names.isEmpty() && ranked.size() < limit) {
                String sql = """
                        SELECT id::text, document_id::text, document_name, page, section, content,
                               metadata::text, 0.55 AS similarity
                        FROM document_chunk
                        WHERE document_name = ANY (?)
                          AND (
                            char_length(content) >= 40
                            OR content ~ '(^|[^0-9])(1[5-9][0-9]{2}|20[0-9]{2})([^0-9]|$)'
                          )
                        ORDER BY page, id
                        LIMIT ?
                        """;
                try (PreparedStatement statement = connection.prepareStatement(sql)) {
                    statement.setArray(1, connection.createArrayOf("text", names.toArray(String[]::new)));
                    statement.setInt(2, limit);
                    addRows(ranked, statement);
                }
            }
        }
        List<RetrievedChunk> rows = new ArrayList<>(ranked.values());
        if (rows.size() > limit) {
            return List.copyOf(rows.subList(0, limit));
        }
        return List.copyOf(rows);
    }

    private void addRows(LinkedHashMap<String, RetrievedChunk> ranked, PreparedStatement statement)
            throws Exception {
        try (ResultSet resultSet = statement.executeQuery()) {
            while (resultSet.next()) {
                String id = resultSet.getString(1);
                if (ranked.containsKey(id)) {
                    continue;
                }
                String content = resultSet.getString(6);
                if (content != null && content.trim().length() < 24) {
                    continue;
                }
                ranked.put(id, new RetrievedChunk(
                        id,
                        resultSet.getString(2),
                        resultSet.getString(3),
                        resultSet.getInt(4),
                        resultSet.getString(5),
                        content,
                        resultSet.getDouble(8),
                        metadata(resultSet.getString(7))
                ));
            }
        }
    }

    public List<StoredDocumentSummary> listDocuments() throws Exception {
        ensureSchema();
        String sql = """
                SELECT document_id::text, document_name, MAX(page), COUNT(*)
                FROM document_chunk
                GROUP BY document_id, document_name
                ORDER BY document_name, document_id
                """;
        List<StoredDocumentSummary> rows = new ArrayList<>();
        try (Connection connection = postgresDataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet resultSet = statement.executeQuery()) {
            while (resultSet.next()) {
                rows.add(new StoredDocumentSummary(
                        resultSet.getString(1),
                        resultSet.getString(2),
                        resultSet.getInt(3),
                        resultSet.getInt(4)
                ));
            }
        }
        return rows;
    }

    public int count() throws Exception {
        ensureSchema();
        try (Connection connection = postgresDataSource.getConnection();
             Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery("SELECT COUNT(*) FROM document_chunk")) {
            resultSet.next();
            return resultSet.getInt(1);
        }
    }

    private int pageCountFrom(String json) throws Exception {
        Object value = metadata(json).get("pageCount");
        if (value instanceof Number number) {
            return number.intValue();
        }
        return 0;
    }

    private Map<String, Object> metadata(String json) throws Exception {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        return objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {
        });
    }

    private String toVectorLiteral(List<Double> values) {
        StringBuilder literal = new StringBuilder("[");
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                literal.append(',');
            }
            literal.append(String.format(Locale.US, "%.8f", values.get(i)));
        }
        literal.append(']');
        return literal.toString();
    }
}
