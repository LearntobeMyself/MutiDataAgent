"""Ingest the licensed Gettysburg scan and ask one question through /api/ask."""

import json
import time
import uuid
import urllib.request
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

ROOT = Path(__file__).resolve().parents[2]
PDF = ROOT / "data" / "kb" / "real" / "gettysburg-address-scan.pdf"
RESULTS = Path(__file__).resolve().parent / "licensed-gettysburg-results.json"
UPLOAD = "http://localhost:8080/api/documents"
ASK = "http://localhost:8080/api/ask"
QUESTION = (
    "According to the Gettysburg Address pamphlet, how long before the speech "
    "had the fathers brought forth a new nation?"
)


def ingest(path):
    boundary = "----gettysburg" + uuid.uuid4().hex
    head = (
        f"--{boundary}\r\n"
        f'Content-Disposition: form-data; name="file"; filename="{path.name}"\r\n'
        "Content-Type: application/pdf\r\n\r\n"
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


def ask(question):
    body = json.dumps(
        {"question": question, "sessionId": "gettysburg-" + uuid.uuid4().hex},
        ensure_ascii=False,
    ).encode("utf-8")
    request = urllib.request.Request(
        ASK, data=body, headers={"Content-Type": "application/json"}, method="POST"
    )
    started = time.perf_counter()
    with urllib.request.urlopen(request, timeout=180) as response:
        payload = json.loads(response.read().decode("utf-8"))
        status = response.status
    return status, payload, round((time.perf_counter() - started) * 1000)


def main():
    upload_status, upload, upload_ms = ingest(PDF)
    data = upload.get("data") or {}
    status, payload, ask_ms = ask(QUESTION)
    answer = ((payload.get("data") or {}).get("answer") or "")
    lower = answer.lower()
    fact = "four score" in lower or "87" in answer
    result = (payload.get("data") or {}).get("result") or {}
    sources = result.get("sources") or [] if isinstance(result, dict) else []
    named = any(
        "gettysburg-address-scan.pdf" in str(source.get("documentName")) for source in sources
    )
    report = {
        "uploadEndpoint": UPLOAD,
        "askEndpoint": ASK,
        "file": "data/kb/real/gettysburg-address-scan.pdf",
        "uploadStatus": upload_status,
        "documentId": data.get("documentId"),
        "pageCount": data.get("pageCount"),
        "chunkCount": data.get("chunkCount"),
        "embeddingCount": data.get("embeddingCount"),
        "ingestStatus": data.get("status"),
        "ingestError": data.get("error"),
        "uploadMs": upload_ms,
        "question": QUESTION,
        "askStatus": status,
        "intent": (payload.get("data") or {}).get("intent"),
        "factMatch": fact,
        "sourceNamed": named,
        "answer": answer[:800],
        "sources": [
            {
                "documentName": source.get("documentName"),
                "page": source.get("page"),
                "section": source.get("section"),
                "similarity": source.get("similarity"),
                "aboveThreshold": source.get("aboveThreshold"),
            }
            for source in sources[:5]
        ],
        "askMs": ask_ms,
    }
    stamp(report, {"split": "dev"})
    RESULTS.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(
        f"ingest={report['ingestStatus']} id={report['documentId']} "
        f"pages={report['pageCount']} chunks={report['chunkCount']} "
        f"fact={fact} source={named} intent={report['intent']}"
    )


if __name__ == "__main__":
    main()
