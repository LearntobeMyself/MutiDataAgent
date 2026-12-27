"""Score confusable, merged, and conflicting documents through /api/rag/ask.

Four short docx files are uploaded. Answers are not written into the prompt.
Rows created by this run are deleted by document id.
"""

import json
import sys
import uuid
import urllib.request
import zipfile
from io import BytesIO
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

ROOT = Path(__file__).resolve().parent
OUT = ROOT / "cross-doc-results.json"
UPLOAD = "http://localhost:8080/api/documents"
ASK = "http://localhost:8080/api/rag/ask"

DOCUMENTS = {
    "north-warehouse.docx": "北区仓库守则。入库截止时间是十七点整。负责人是林夏。本文件不记载南区。",
    "south-warehouse.docx": "南区仓库守则。入库截止时间是十六点三十分。负责人是周宁。本文件不记载北区。",
    "visitor-2024.docx": "访客须知2024版。停留上限是两小时。登记处是一楼大厅。随行人员上限是一名。",
    "visitor-2025.docx": "访客须知2025版。停留上限是一小时。登记处是三楼东侧。随行人员上限是零名。",
}

QUESTIONS = [
    {
        "id": "CD-C1",
        "kind": "confusable",
        "question": "请写明文档名。北区仓库守则记载的入库截止时间是什么？",
        "need": ["十七点整", "北区仓库守则"],
        "forbid": ["十六点三十分"],
        "files": ["north-warehouse.docx"],
    },
    {
        "id": "CD-C2",
        "kind": "confusable",
        "question": "请写明文档名。南区仓库守则记载的入库截止时间是什么？",
        "need": ["十六点三十分", "南区仓库守则"],
        "forbid": ["十七点整"],
        "files": ["south-warehouse.docx"],
    },
    {
        "id": "CD-C3",
        "kind": "confusable",
        "question": "请写明文档名。北区仓库守则记载的负责人是什么？",
        "need": ["林夏", "北区仓库守则"],
        "forbid": ["周宁"],
        "files": ["north-warehouse.docx"],
    },
    {
        "id": "CD-C4",
        "kind": "confusable",
        "question": "请写明文档名。南区仓库守则记载的负责人是什么？",
        "need": ["周宁", "南区仓库守则"],
        "forbid": ["林夏"],
        "files": ["south-warehouse.docx"],
    },
    {
        "id": "CD-C5",
        "kind": "confusable",
        "question": "请写明文档名。访客须知2024版记载的登记处是什么？",
        "need": ["一楼大厅", "访客须知2024版"],
        "forbid": ["三楼东侧"],
        "files": ["visitor-2024.docx"],
    },
    {
        "id": "CD-M1",
        "kind": "merge",
        "question": "请分别引用文档名。北区仓库守则和南区仓库守则记载的负责人是什么？",
        "need": ["林夏", "周宁", "北区仓库守则", "南区仓库守则"],
        "forbid": [],
        "files": ["north-warehouse.docx", "south-warehouse.docx"],
    },
    {
        "id": "CD-M2",
        "kind": "merge",
        "question": "请分别引用文档名。访客须知2024版和访客须知2025版记载的登记处是什么？",
        "need": ["一楼大厅", "三楼东侧", "访客须知2024版", "访客须知2025版"],
        "forbid": [],
        "files": ["visitor-2024.docx", "visitor-2025.docx"],
    },
    {
        "id": "CD-K1",
        "kind": "conflict",
        "question": "如果不同请指出冲突，并分别引用文档名。访客须知2024版和访客须知2025版记载的停留上限是什么？",
        "need": ["两小时", "一小时", "冲突", "访客须知2024版", "访客须知2025版"],
        "forbid": [],
        "files": ["visitor-2024.docx", "visitor-2025.docx"],
    },
    {
        "id": "CD-K2",
        "kind": "conflict",
        "question": "如果不同请指出冲突，并分别引用文档名。访客须知2024版和访客须知2025版记载的随行人员上限是什么？",
        "need": ["一名", "零名", "冲突", "访客须知2024版", "访客须知2025版"],
        "forbid": [],
        "files": ["visitor-2024.docx", "visitor-2025.docx"],
    },
]


def document_bytes(text):
    escaped = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    document = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
        '<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">'
        f"<w:body><w:p><w:r><w:t>{escaped}</w:t></w:r></w:p></w:body></w:document>"
    )
    content_types = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
        '<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">'
        '<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>'
        '<Default Extension="xml" ContentType="application/xml"/>'
        '<Override PartName="/word/document.xml" '
        'ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>'
        "</Types>"
    )
    rels = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
        '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
        '<Relationship Id="rId1" '
        'Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" '
        'Target="word/document.xml"/>'
        "</Relationships>"
    )
    buffer = BytesIO()
    with zipfile.ZipFile(buffer, "w") as archive:
        archive.writestr("[Content_Types].xml", content_types)
        archive.writestr("_rels/.rels", rels)
        archive.writestr("word/document.xml", document.encode("utf-8"))
    return buffer.getvalue()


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
    boundary = "----mdacross" + uuid.uuid4().hex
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


def passed(item, answer):
    text = answer or ""
    return all(part in text for part in item["need"]) and all(part not in text for part in item["forbid"])


def main():
    created = []
    report = {
        "benchmark": "cross document",
        "endpoint": ASK,
        "topK": 5,
        "threshold": 0.4,
        "documents": DOCUMENTS,
        "questions": [],
    }
    try:
        for file_name, text in DOCUMENTS.items():
            status, payload = upload(file_name, document_bytes(text))
            data = payload.get("data") or {}
            if data.get("documentId") and data.get("status") in {"STORED", "ALREADY_STORED"}:
                created.append(data["documentId"])
            print("ingest", file_name, data.get("status"), data.get("documentId"), flush=True)
        for item in QUESTIONS:
            status, payload = post_json(ASK, {"question": item["question"]}, 180)
            data = payload.get("data") or {}
            answer = data.get("answer")
            retrieval = data.get("retrieval") or {}
            ok = passed(item, answer)
            record = {
                "id": item["id"],
                "kind": item["kind"],
                "question": item["question"],
                "need": item["need"],
                "forbid": item["forbid"],
                "files": item["files"],
                "httpStatus": status,
                "apiSuccess": payload.get("success"),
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
                    for source in data.get("sources") or []
                ],
            }
            report["questions"].append(record)
            print(item["id"], ok, flush=True)
    finally:
        for document_id in created:
            delete_document(document_id)
            print("deleted", document_id, flush=True)
        grouped = {}
        for kind in ("confusable", "merge", "conflict"):
            rows = [item for item in report["questions"] if item["kind"] == kind]
            grouped[kind] = {
                "questions": len(rows),
                "passed": sum(1 for item in rows if item["passed"]),
            }
        report["byKind"] = grouped
        report["passed"] = sum(1 for item in report["questions"] if item["passed"])
        report["questionsTotal"] = len(report["questions"])
        report["deletedDocumentIds"] = created
        stamp(report)
        OUT.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
        print(grouped, flush=True)


if __name__ == "__main__":
    main()
