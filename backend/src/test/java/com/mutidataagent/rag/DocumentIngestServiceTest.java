package com.mutidataagent.rag;

import com.mutidataagent.rag.python.DocumentPythonClient;
import com.mutidataagent.rag.python.ParsedDocument;
import com.mutidataagent.rag.python.ParsedPage;
import com.mutidataagent.rag.store.DocumentChunkStore;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DocumentIngestServiceTest {

    @Test
    void emptyParseDoesNotActivateNewVersion() throws Exception {
        DocumentPythonClient python = mock(DocumentPythonClient.class);
        DocumentChunkStore store = mock(DocumentChunkStore.class);
        when(python.parse(anyString(), any(byte[].class))).thenReturn(new ParsedDocument(
                "blank.docx",
                2,
                List.of(
                        new ParsedPage(1, "  \n", List.of()),
                        new ParsedPage(2, "", List.of())
                )
        ));

        DocumentIngestService service = new DocumentIngestService(python, store, 400, 0, 8);
        DocumentIngestResponse response = service.ingest("blank.docx", "dummy".getBytes(StandardCharsets.UTF_8));

        // 空解析不激活新版本：不写入任何块，也不覆盖既有 active 版本。
        verify(store, never()).insert(any(), any(), any());
        verify(store).ensureSchema();
        assertThat(response.status()).isEqualTo("STORED");
        assertThat(response.chunkCount()).isZero();
    }
}