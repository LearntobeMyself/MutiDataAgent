"""Ask five questions against one upright Chinese scan page, then delete it."""

import json
import sys
import uuid
import urllib.request
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

ROOT = Path(__file__).resolve().parents[2]
SPEC = Path(__file__).resolve().parent / "zh-scan-questions.json"
OUT = Path(__file__).resolve().parent / "zh-scan-results.json"
UPLOAD = "http://localhost:8080/api/documents"
ASK = "http://localhost:8080/api/rag/ask"


def upload(file_name, payload):
    boundary = "----zhscan" + uuid.uuid4().hex
    head = (
        f"--{boundary}\r\n"
        f'Content-Disposition: form-data; name="file"; filename="{file_name}"\r\n'
        "Content-Type: application/pdf\r\n\r\n"
    ).encode("utf-8")
    tail = f"\r\n--{boundary}--\r\n".encode("utf-8")
    request = urllib.request.Request(
        UPLOAD,
        data=head + payload + tail,
        headers={"Content-Type": f"multipart/form-data; boundary={boundary}"},
        method="POST",
    )
    with urllib.request.urlopen(request, timeout=180) as response:
        return response.status, json.loads(response.read().decode("utf-8"))


def ask(question):
    body = json.dumps({"question": question}, ensure_ascii=False).encode("utf-8")
    request = urllib.request.Request(
        ASK,
        data=body,
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    with urllib.request.urlopen(request, timeout=180) as response:
        return response.status, json.loads(response.read().decode("utf-8"))


def delete_document(document_id):
    import subprocess

    sql = "DELETE FROM document_chunk WHERE document_id = '" + str(uuid.UUID(document_id)) + "'::uuid"
    subprocess.run(
        ["docker", "exec", "mda-postgres", "psql", "-U", "postgres", "-d", "mda_vector", "-c", sql],
        check=True,
        capture_output=True,
        text=True,
    )


def main():
    spec = json.loads(SPEC.read_text(encoding="utf-8"))
    path = ROOT / spec["file"]
    file_name = path.name
    created = []
    rows = []
    try:
        status, payload = upload(file_name, path.read_bytes())
        data = payload.get("data") or {}
        document_id = data.get("documentId")
        if document_id and data.get("status") in {"STORED", "ALREADY_STORED"}:
            created.append(document_id)
        print("ingest", data.get("status"), document_id, flush=True)
        for item in spec["questions"]:
            http, body = ask(item["question"])
            answer_data = body.get("data") or {}
            answer = answer_data.get("answer") or ""
            retrieval = answer_data.get("retrieval") or {}
            ok = all(part in answer for part in item["need"])
            rows.append({
                "id": item["id"],
                "question": item["question"],
                "need": item["need"],
                "httpStatus": http,
                "apiSuccess": body.get("success"),
                "answer": answer,
                "passed": ok,
                "topK": retrieval.get("topK"),
                "threshold": retrieval.get("threshold"),
                "sources": [
                    {
                        "documentName": source.get("documentName"),
                        "similarity": source.get("similarity"),
                        "aboveThreshold": source.get("aboveThreshold"),
                    }
                    for source in answer_data.get("sources") or []
                ],
            })
            print(item["id"], ok, flush=True)
    finally:
        for document_id in created:
            delete_document(document_id)
            print("deleted", document_id, flush=True)
    passed = sum(1 for row in rows if row["passed"])
    report = stamp({
        "endpoint": ASK,
        "file": spec["file"],
        "topK": 5,
        "threshold": 0.4,
        "passed": f"{passed}/{len(rows)}",
        "deletedDocumentIds": created,
        "questions": rows,
    })
    OUT.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"passed={passed}/{len(rows)}", flush=True)


if __name__ == "__main__":
    main()
