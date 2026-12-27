"""Re-submit the ten licensed files and compare them with the manifest.

This does not empty the vector store and does not delete an existing document.
A file whose bytes are already stored comes back ALREADY_STORED. SHA-256 is
computed on the file before upload. Page, chunk and embedding counts come from
the ingest response. Threshold and Top-K are not involved.
"""

import hashlib
import json
import mimetypes
import time
import uuid
import urllib.request
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

ROOT = Path(__file__).resolve().parents[2]
MANIFEST = ROOT / "data" / "kb" / "manifest.yaml"
KB = ROOT / "data" / "kb"
RESULTS = Path(__file__).resolve().parent / "licensed-inventory-results.json"
UPLOAD = "http://localhost:8080/api/documents"


def submittable(text):
    rows = []
    current = None
    for line in text.splitlines():
        if line.startswith("  - file:"):
            if current and current.get("submittable") is True:
                rows.append(current)
            current = {"file": line.split(":", 1)[1].strip()}
            continue
        if current is None or not line.startswith("    "):
            continue
        key, _, value = line.strip().partition(":")
        value = value.strip()
        if key in {"sha256", "documentId"}:
            current[key] = value
        elif key in {"pages", "chunks", "vectors", "bytes"} and value.isdigit():
            current[key] = int(value)
        elif key == "submittable":
            current[key] = value == "true"
    if current and current.get("submittable") is True:
        rows.append(current)
    return rows


def upload(path):
    boundary = "----inv" + uuid.uuid4().hex
    content_type = mimetypes.guess_type(path.name)[0] or "application/octet-stream"
    head = (
        f"--{boundary}\r\n"
        f'Content-Disposition: form-data; name="file"; filename="{path.name}"\r\n'
        f"Content-Type: {content_type}\r\n\r\n"
    ).encode("utf-8")
    tail = f"\r\n--{boundary}--\r\n".encode("utf-8")
    request = urllib.request.Request(
        UPLOAD,
        data=head + path.read_bytes() + tail,
        headers={"Content-Type": f"multipart/form-data; boundary={boundary}"},
        method="POST",
    )
    started = time.perf_counter()
    with urllib.request.urlopen(request, timeout=300) as response:
        payload = json.loads(response.read().decode("utf-8"))
        status = response.status
    return status, payload, round((time.perf_counter() - started) * 1000)


def listed():
    with urllib.request.urlopen(UPLOAD, timeout=60) as response:
        payload = json.loads(response.read().decode("utf-8"))
    return payload.get("data") or []


def main():
    specs = submittable(MANIFEST.read_text(encoding="utf-8"))
    before = {item.get("documentId") for item in listed()}
    rows = []
    for spec in specs:
        path = KB / spec["file"]
        digest = hashlib.sha256(path.read_bytes()).hexdigest()
        status, payload, elapsed_ms = upload(path)
        data = payload.get("data") or {}
        same = (
            digest == spec["sha256"]
            and data.get("pageCount") == spec["pages"]
            and data.get("chunkCount") == spec["chunks"]
            and data.get("embeddingCount") == spec["vectors"]
            and data.get("documentId") == spec["documentId"]
            and data.get("status") == "ALREADY_STORED"
        )
        rows.append(
            {
                "file": spec["file"],
                "httpStatus": status,
                "ingestStatus": data.get("status"),
                "shaMatchesFile": digest == spec["sha256"],
                "documentId": data.get("documentId"),
                "manifestDocumentId": spec["documentId"],
                "pageCount": data.get("pageCount"),
                "manifestPages": spec["pages"],
                "chunkCount": data.get("chunkCount"),
                "manifestChunks": spec["chunks"],
                "embeddingCount": data.get("embeddingCount"),
                "manifestVectors": spec["vectors"],
                "matchesManifest": same,
                "error": data.get("error"),
                "uploadMs": elapsed_ms,
            }
        )
        print(spec["file"], data.get("status"), "match", same, elapsed_ms, flush=True)
    after = listed()
    after_ids = {item.get("documentId") for item in after}
    report = {
        "endpoint": UPLOAD,
        "scope": "ten licensed files re-submitted to the live store; the store was not emptied",
        "emptyLibrary": False,
        "files": len(rows),
        "shaMatches": sum(row["shaMatchesFile"] for row in rows),
        "alreadyStored": sum(row["ingestStatus"] == "ALREADY_STORED" for row in rows),
        "matchesManifest": sum(row["matchesManifest"] for row in rows),
        "previousDocumentsKept": before <= after_ids,
        "questions": rows,
    }
    stamp(report, {"split": "dev"})
    RESULTS.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(
        f"sha {report['shaMatches']}/{report['files']} "
        f"already {report['alreadyStored']} match {report['matchesManifest']} "
        f"kept {report['previousDocumentsKept']}"
    )


if __name__ == "__main__":
    main()
