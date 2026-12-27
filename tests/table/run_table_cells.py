"""Ask three cell-only table questions through /api/rag/ask.

The document is a docx table. Answers are not repeated under the table.
The parser must keep the row label and the header path on each cell.
Rows created by this run are deleted by document id.
"""

import json
import sys
import time
import uuid
import urllib.request
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "ai-service"))
from result_meta import stamp
from test_pdf_parse import table_docx_bytes
from app.pdf_parse import parse_document

ROOT = Path(__file__).resolve().parent
OUT = ROOT / "cell-results.json"
UPLOAD = "http://localhost:8080/api/documents"
ASK = "http://localhost:8080/api/rag/ask"
FILE_NAME = "store-quarters.docx"
QUESTIONS = [
    {
        "id": "CELL-ROW",
        "kind": "cross-row",
        "question": "华南区域的线上销售额是多少？",
        "answer": "14210",
    },
    {
        "id": "CELL-COL",
        "kind": "cross-column",
        "question": "华东区域的线下销售额是多少？",
        "answer": "9600",
    },
    {
        "id": "CELL-HEAD",
        "kind": "multi-level-header",
        "question": "华东区域的退货额合计是多少？",
        "answer": "310",
    },
]


def norm(text):
    return "".join(ch.lower() for ch in str(text or "") if ch.isalnum())


def post_json(url, payload, timeout):
    body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
    request = urllib.request.Request(
        url,
        data=body,
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    with urllib.request.urlopen(request, timeout=timeout) as response:
        return response.status, json.loads(response.read().decode("utf-8"))


def upload(file_name, payload):
    boundary = "----mdatbl" + uuid.uuid4().hex
    head = (
        f"--{boundary}\r\n"
        f'Content-Disposition: form-data; name="file"; filename="{file_name}"\r\n'
        "Content-Type: application/vnd.openxmlformats-officedocument.wordprocessingml.document\r\n\r\n"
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
    document = table_docx_bytes()
    parsed = parse_document(document, FILE_NAME)[0]["text"]
    for item in QUESTIONS:
        if parsed.count(item["answer"]) != 1:
            raise SystemExit(f"{item['answer']} appears {parsed.count(item['answer'])} times")
        if item["answer"] in parsed.split("华东 |")[0]:
            raise SystemExit(f"{item['answer']} leaked into the prose above the table")
    created = []
    report = {
        "benchmark": "table cell relation",
        "endpoint": ASK,
        "topK": 5,
        "threshold": 0.4,
        "parsedText": parsed,
        "questions": [],
    }
    try:
        status, payload = upload(FILE_NAME, document)
        data = payload.get("data") or {}
        report["ingest"] = {
            "httpStatus": status,
            "success": payload.get("success"),
            "status": data.get("status"),
            "documentId": data.get("documentId"),
            "error": data.get("error") or payload.get("message"),
        }
        if data.get("documentId") and data.get("status") in {"STORED", "ALREADY_STORED"}:
            created.append(data["documentId"])
        print("ingest", data.get("status"), data.get("documentId"), flush=True)
        for item in QUESTIONS:
            status, payload = post_json(ASK, {"question": item["question"]}, 180)
            data = payload.get("data") or {}
            answer = data.get("answer")
            retrieval = data.get("retrieval") or {}
            hit = bool(norm(item["answer"])) and norm(item["answer"]) in norm(answer)
            record = {
                "id": item["id"],
                "kind": item["kind"],
                "question": item["question"],
                "expectedAnswer": item["answer"],
                "httpStatus": status,
                "apiSuccess": payload.get("success"),
                "answer": answer,
                "answerHit": hit,
                "topK": retrieval.get("topK"),
                "threshold": retrieval.get("threshold"),
                "sources": [
                    {
                        "documentName": source.get("documentName"),
                        "page": source.get("page"),
                        "similarity": source.get("similarity"),
                        "aboveThreshold": source.get("aboveThreshold"),
                    }
                    for source in data.get("sources") or []
                ],
            }
            report["questions"].append(record)
            print(item["id"], hit, flush=True)
    finally:
        for document_id in created:
            delete_document(document_id)
            print("deleted", document_id, flush=True)
        hits = sum(1 for item in report["questions"] if item["answerHit"])
        total = len(report["questions"])
        report["answerHit"] = hits
        report["questionsTotal"] = total
        report["answerRate"] = round(hits / total, 4) if total else None
        report["deletedDocumentIds"] = created
        stamp(report)
        OUT.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
        print(f"table cells {hits}/{total}", flush=True)


if __name__ == "__main__":
    main()
