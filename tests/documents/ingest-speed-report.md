# Document ingest speed & delete

## Format benchmark (against :8080 + :8000)

| format | file | result | wall | parse | embed | notes |
|---|---|---|---:|---:|---:|---|
| PDF text | speed-tiny.pdf | STORED | 1130 ms | 251 | 680 | 1 chunk |
| PDF again | same | ALREADY_STORED | 209 ms | 0 | 0 | hash skip |
| DOCX | speed-tiny.docx | STORED | 428 ms | 44 | 315 | 1 chunk |
| DOCX again | same | ALREADY_STORED | 40 ms | 0 | 0 | |
| JPG OCR | speed-tiny.jpg | STORED | 2543 ms | 2150 | 306 | OCR dominates |
| PNG OCR | speed-ocr.png | STORED | 4689 ms | 4149 | 434 | OCR dominates |
| PNG 1x1 | speed-tiny.png | FAILED | 78 ms | - | - | PaddleOCR cannot read tiny image |
| PDF existing | discount-note.pdf | ALREADY_STORED | 57 ms | 0 | 0 | |
| DOCX existing | word-loading-dock.docx | ALREADY_STORED | 29 ms | 0 | 0 | |
| PNG existing | image-east-door.png | ALREADY_STORED | 45 ms | 0 | 0 | |
| TXT | speed-tiny.txt | FAILED (reject) | 18 ms | - | - | unsupported as designed |

Raw JSON: `tests/documents/ingest-speed-results.json`

## Root cause of slowness

1. Upload API is **fully synchronous**: HTTP waits for parse → chunk → embed (BGE :8000) → Postgres insert.
2. **OCR** (PNG/JPEG/scan PDF pages) dominates `parseMs` (2–5+ s even for tiny images; large scans much longer).
3. Multi-chunk docs pay multiple embedding round-trips; batch was 4, FastAPI max 8.

## Changes made (this turn)

### Delete track
- `DELETE /api/documents/{documentId}` on DocumentController
- `DocumentIngestService.delete`
- Documents.vue: 删除 button + confirm dialog
- documents.js: `deleteDocument`
- Deleted ingested file「屏幕截图 2026-09-14 110129.png」(`b51b5acf-...`) — verified gone

### Speed / response-time track
- `app.rag.embedding-batch-size`: 4 → **8** (fewer embed HTTP calls)
- Frontend upload: **180s AbortController timeout** + Chinese timeout message; **elapsed seconds** while waiting; **取消** button
- Result panel shows parseMs / embeddingMs when present
- Did **not** rewrite to full async job queue (would need job store + poll UI); controlled hang via client timeout + progress instead

## Restart
- Spring Boot restarted (pid was 27132 → new ~35120). FastAPI :8000 left running.

## Retest for user
1. Hard refresh Documents page (Ctrl+Shift+R)
2. Upload a small PDF/DOCX — should finish in ~0.5–2s and show timings
3. Upload a screenshot PNG — expect several seconds (OCR); watch “已等待 N 秒”; can cancel
4. List row → 删除 → confirm; screenshot already removed from store
