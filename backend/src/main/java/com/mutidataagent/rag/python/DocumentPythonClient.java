package com.mutidataagent.rag.python;

import com.mutidataagent.rag.embed.EmbeddingVectors;
import com.mutidataagent.rag.embed.QueryEmbeddingCache;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.List;
import java.util.Map;

@Component
public class DocumentPythonClient {

    private final RestClient documentPythonClient;
    private final QueryEmbeddingCache queryEmbeddingCache;

    public DocumentPythonClient(
            @Qualifier("documentPythonRestClient") RestClient documentPythonClient,
            QueryEmbeddingCache queryEmbeddingCache) {
        this.documentPythonClient = documentPythonClient;
        this.queryEmbeddingCache = queryEmbeddingCache;
    }

    public ParsedDocument parse(String filename, byte[] pdf) {
        MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
        body.add("file", new ByteArrayResource(pdf) {
            @Override
            public String getFilename() {
                return filename;
            }
        });
        return documentPythonClient.post()
                .uri("/documents/parse")
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .body(body)
                .retrieve()
                .body(ParsedDocument.class);
    }

    public EmbeddingResponse embed(List<String> texts) {
        // Single-text query path: reuse a short-lived vector when the exact string repeats.
        // Cold-path benches send X-MDA-Skip-Embed-Cache: 1 to force a real BGE call.
        if (texts != null && texts.size() == 1) {
            String key = texts.get(0);
            boolean skipCache = skipEmbedCache();
            if (!skipCache) {
                List<Double> cached = queryEmbeddingCache.get(key);
                if (cached != null) {
                    return new EmbeddingResponse(EmbeddingVectors.DIMENSION, List.of(cached));
                }
            }
            EmbeddingResponse response = documentPythonClient.post()
                    .uri("/api/embedding")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("texts", texts))
                    .retrieve()
                    .body(EmbeddingResponse.class);
            if (!skipCache
                    && response != null
                    && response.embeddings() != null
                    && response.embeddings().size() == 1) {
                queryEmbeddingCache.put(key, response.embeddings().get(0));
            }
            return response;
        }
        return documentPythonClient.post()
                .uri("/api/embedding")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("texts", texts))
                .retrieve()
                .body(EmbeddingResponse.class);
    }

    private static boolean skipEmbedCache() {
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        if (!(attrs instanceof ServletRequestAttributes servletAttrs)) {
            return false;
        }
        String header = servletAttrs.getRequest().getHeader("X-MDA-Skip-Embed-Cache");
        return header != null && (header.equals("1") || header.equalsIgnoreCase("true"));
    }
}
