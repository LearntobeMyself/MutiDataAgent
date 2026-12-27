"""Ask five warehouse formulas and one missing-parameter question.

Parameters sit in different paragraphs, and the unit price sits in a table cell.
The missing freight name must not produce a Formula trace value.
The uploaded document is deleted by document id.
"""

import json
import sys
import uuid
import urllib.request
import zipfile
from io import BytesIO
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "ai-service"))
from result_meta import stamp
from app.pdf_parse import parse_document

ROOT = Path(__file__).resolve().parent
OUT = ROOT / "formula-set-results.json"
UPLOAD = "http://localhost:8080/api/documents"
ASK = "http://localhost:8080/api/rag/ask"
FILE_NAME = "warehouse-formula.docx"
QUESTIONS = [
    {"id": "F-ADD", "operator": "add", "question": "仓储备件结算里的加项是多少？", "answer": "20", "calculates": True},
    {"id": "F-SUB", "operator": "subtract", "question": "仓储备件结算里的减项是多少？", "answer": "4", "calculates": True},
    {"id": "F-MUL", "operator": "multiply", "question": "仓储备件结算里的乘积是多少？", "answer": "96", "calculates": True},
    {"id": "F-DIV", "operator": "divide", "question": "仓储备件结算里的比值是多少？", "answer": "1.5", "calculates": True},
    {"id": "F-PAREN", "operator": "parentheses", "question": "仓储备件结算里的括号价是多少？", "answer": "2", "calculates": True},
    {"id": "F-MISS", "operator": "missing", "question": "仓储备件结算里的缺项是多少？", "answer": None, "calculates": False},
]


def cell(text, span=1):
    escaped = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    span_xml = f'<w:tcPr><w:gridSpan w:val="{span}"/></w:tcPr>' if span > 1 else ""
    return f"<w:tc>{span_xml}<w:p><w:r><w:t>{escaped}</w:t></w:r></w:p></w:tc>"


def paragraph(text):
    escaped = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    return f"<w:p><w:r><w:t>{escaped}</w:t></w:r></w:p>"


def document_bytes():
    rows = [
        "<w:tr>" + cell("参数") + cell("记录") + "</w:tr>",
        "<w:tr>" + cell("仓储备件结算备件") + cell("单价=12") + "</w:tr>",
    ]
    body = "".join(
        [
            paragraph("仓储备件结算。数量 = 8。"),
            paragraph("仓储备件结算。税率 = 0.1。"),
            f"<w:tbl>{''.join(rows)}</w:tbl>",
            paragraph(
                "仓储备件结算。加项 = 数量 + 单价。减项 = 单价 - 数量。"
                "乘积 = 单价 * 数量。比值 = 单价 / 数量。括号价 = (单价 + 数量) * 税率。缺项 = 单价 * 运费。"
            ),
            paragraph("阅读时按段落和表格单元格取值。"),
        ]
    )
    document = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
        '<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">'
        f"<w:body>{body}</w:body></w:document>"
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
    boundary = "----mdaformula" + uuid.uuid4().hex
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


def formula_step(trace):
    for step in (trace or {}).get("steps") or []:
        if step.get("name") == "Formula":
            return step
    return None


def main():
    document = document_bytes()
    parsed = parse_document(document, FILE_NAME)[0]["text"]
    parts = [part.strip() for part in parsed.split("\n\n")]
    if not any("数量 = 8" in part and "税率" not in part for part in parts):
        raise SystemExit("数量 is not in its own paragraph")
    if not any("税率 = 0.1" in part and "数量" not in part for part in parts):
        raise SystemExit("税率 is not in its own paragraph")
    if "单价=12" not in parsed:
        raise SystemExit("table cell did not keep 单价=12")
    if any(ch.isdigit() for ch in parts[-1]):
        raise SystemExit("the closing paragraph repeats a number")
    created = []
    report = {
        "benchmark": "text formula set",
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
            retrieval = data.get("retrieval") or {}
            step = formula_step(data.get("trace"))
            details = (step or {}).get("details") or {}
            value = details.get("value")
            calculated = step is not None and step.get("status") == "SUCCESS" and value not in (None, "")
            record = {
                "id": item["id"],
                "operator": item["operator"],
                "question": item["question"],
                "expectedAnswer": item["answer"],
                "httpStatus": status,
                "apiSuccess": payload.get("success"),
                "answer": data.get("answer"),
                "calculated": calculated,
                "formula": details if calculated else None,
                "valueOk": (value == item["answer"]) if item["calculates"] else not calculated,
                "topK": retrieval.get("topK"),
                "threshold": retrieval.get("threshold"),
                "returnedCount": retrieval.get("returnedCount"),
            }
            report["questions"].append(record)
            print(item["id"], record["valueOk"], value, flush=True)
    finally:
        for document_id in created:
            delete_document(document_id)
            print("deleted", document_id, flush=True)
        ok = sum(1 for item in report["questions"] if item["valueOk"])
        report["valueOk"] = ok
        report["questionsTotal"] = len(report["questions"])
        report["deletedDocumentIds"] = created
        stamp(report)
        OUT.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
        print(f"formulas {ok}/{len(report['questions'])}", flush=True)


if __name__ == "__main__":
    main()
