package com.mutidataagent.controller;

import com.mutidataagent.common.api.ApiResponse;
import com.mutidataagent.rag.DocumentIngestResponse;
import com.mutidataagent.rag.DocumentIngestService;
import com.mutidataagent.rag.store.StoredDocumentSummary;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Locale;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class DocumentController {

    private final DocumentIngestService documentIngestService;

    public DocumentController(DocumentIngestService documentIngestService) {
        this.documentIngestService = documentIngestService;
    }

    @GetMapping("/documents")
    public ApiResponse<List<StoredDocumentSummary>> list() throws Exception {
        return ApiResponse.ok(documentIngestService.list());
    }

    @DeleteMapping("/documents/{documentId}")
    public ApiResponse<Map<String, Object>> delete(@PathVariable("documentId") String documentId) throws Exception {
        boolean removed = documentIngestService.delete(documentId);
        if (!removed) {
            return ApiResponse.fail("文档不存在或已删除", Map.of("documentId", documentId, "deleted", false));
        }
        return ApiResponse.ok(Map.of("documentId", documentId, "deleted", true));
    }

    @PostMapping("/documents")
    public ApiResponse<DocumentIngestResponse> upload(@RequestParam("file") MultipartFile file) throws Exception {
        String name = file == null ? null : file.getOriginalFilename();
        String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
        boolean pdf = lower.endsWith(".pdf");
        boolean image = lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg");
        boolean docx = lower.endsWith(".docx");
        boolean legacyDoc = lower.endsWith(".doc") && !docx;
        if (!pdf && !image && !docx) {
            String message = legacyDoc
                    ? "旧版 .doc 还不能入库"
                    : "only PDF, PNG, JPEG and DOCX files are accepted";
            DocumentIngestResponse failed = new DocumentIngestResponse(
                    null, name, 0, 0, 0, Map.of(), 0, 0, 0, 0, 0, 0, "FAILED", message);
            return ApiResponse.fail(failed.error(), failed);
        }
        DocumentIngestResponse response = documentIngestService.ingest(name, file.getBytes());
        if (response.error() != null) {
            return ApiResponse.fail(response.error(), response);
        }
        return ApiResponse.ok(response);
    }
}
