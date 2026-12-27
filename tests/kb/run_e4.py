"""Ingest the ten knowledge-base samples and score ten multi-document questions."""

import json
import mimetypes
import time
import uuid
import urllib.request
from pathlib import Path
import sys
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

ROOT = Path(__file__).resolve().parent
REPO = ROOT.parents[1]
SPEC = json.loads((ROOT / "e4-questions.json").read_text(encoding="utf-8"))
KB = REPO / "data" / "kb"
RESULTS = ROOT / "e4-results.json"


def normalize(text):
    return " ".join((text or "").replace("*", " ").split()).lower()


def post_json(url, payload):
    body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
    request = urllib.request.Request(
        url,
        data=body,
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    with urllib.request.urlopen(request, timeout=180) as response:
        return response.status, json.loads(response.read().decode("utf-8"))


def ingest(path):
    boundary = "----e4" + uuid.uuid4().hex
    filename = path.name
    content_type = mimetypes.guess_type(filename)[0] or "application/pdf"
    file_bytes = path.read_bytes()
    head = (
        f"--{boundary}\r\n"
        f'Content-Disposition: form-data; name="file"; filename="{filename}"\r\n'
        f"Content-Type: {content_type}\r\n\r\n"
    ).encode("utf-8")
    tail = f"\r\n--{boundary}--\r\n".encode("utf-8")
    request = urllib.request.Request(
        SPEC["ingestEndpoint"],
        data=head + file_bytes + tail,
        headers={"Content-Type": f"multipart/form-data; boundary={boundary}"},
        method="POST",
    )
    started = time.perf_counter()
    with urllib.request.urlopen(request, timeout=300) as response:
        payload = json.loads(response.read().decode("utf-8"))
        status = response.status
    elapsed_ms = round((time.perf_counter() - started) * 1000)
    return status, payload, elapsed_ms


def above_sources(sources):
    return [source for source in sources if source.get("aboveThreshold") is True]


def main():
    catalog = []
    by_file = {item["file"]: item for item in SPEC["documents"]}
    for item in SPEC["documents"]:
        path = KB / item["file"]
        status, payload, elapsed_ms = ingest(path)
        data = payload.get("data") or {}
        catalog.append(
            {
                "file": item["file"],
                "type": item["type"],
                "questionId": item["questionId"],
                "httpStatus": status,
                "ingested": status == 200 and payload.get("success") is True and data.get("status") == "STORED",
                "documentId": data.get("documentId"),
                "pageCount": data.get("pageCount"),
                "chunkCount": data.get("chunkCount"),
                "parseMs": data.get("parseMs"),
                "elapsedMs": elapsed_ms,
                "error": data.get("error"),
            }
        )
        print(f"ingest {item['file']} pages={data.get('pageCount')} chunks={data.get('chunkCount')} ms={elapsed_ms}")

    records = []
    for item in SPEC["questions"]:
        status, payload = post_json(SPEC["endpoint"], {"question": item["question"]})
        data = payload.get("data") or {}
        sources = data.get("sources") or []
        hits = [
            source
            for source in above_sources(sources)
            if source.get("documentName") == item["file"] and source.get("page") == item["expectedPage"]
        ]
        evidence_hit = any(normalize(item["evidence"]) in normalize(source.get("content")) for source in hits)
        answer = data.get("answer") or ""
        answer_hit = any(normalize(fact) in normalize(answer) for fact in item["answerFacts"])
        ok = status == 200 and payload.get("success") is True and evidence_hit and answer_hit
        retrieval = data.get("retrieval") or {}
        records.append(
            {
                "id": item["id"],
                "file": item["file"],
                "type": by_file[item["file"]]["type"],
                "question": item["question"],
                "expectedPage": item["expectedPage"],
                "expectedEvidence": item["evidence"],
                "httpStatus": status,
                "success": ok,
                "evidenceHit": evidence_hit,
                "answerHit": answer_hit,
                "answer": answer,
                "returnedCount": retrieval.get("returnedCount"),
                "topK": retrieval.get("topK"),
                "threshold": retrieval.get("threshold"),
                "aboveThreshold": [
                    {
                        "documentName": source.get("documentName"),
                        "page": source.get("page"),
                        "section": source.get("section"),
                        "similarity": source.get("similarity"),
                        "content": source.get("content"),
                    }
                    for source in above_sources(sources)
                ],
                "topDocumentName": sources[0].get("documentName") if sources else None,
                "topPage": sources[0].get("page") if sources else None,
                "topSimilarity": sources[0].get("similarity") if sources else None,
                "error": data.get("error"),
            }
        )
        print(f"{item['id']} success={ok} top={records[-1]['topDocumentName']} p{records[-1]['topPage']} sim={records[-1]['topSimilarity']}")

    correct = sum(1 for record in records if record["success"])
    files_hit = sorted({record["file"] for record in records if record["success"]})
    report = {
        "endpoint": SPEC["endpoint"],
        "documentCount": len(catalog),
        "ingestedCount": sum(1 for item in catalog if item["ingested"]),
        "questionCount": len(records),
        "correct": correct,
        "accuracy": correct / len(records) if records else 0,
        "filesWithACorrectQuestion": files_hit,
        "catalog": catalog,
        "records": records,
    }
    stamp(report, SPEC)
    RESULTS.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"correct {correct}/{len(records)}")


if __name__ == "__main__":
    main()
