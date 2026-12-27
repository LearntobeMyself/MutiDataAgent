"""Upload two different PDFs under one file name and check that the old vectors are gone."""

import json
import subprocess
import sys
import uuid
import urllib.request
from io import BytesIO
from pathlib import Path

from reportlab.pdfbase import pdfmetrics
from reportlab.pdfbase.ttfonts import TTFont
from reportlab.pdfgen import canvas

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

OUT = Path(__file__).resolve().parent / "reparse-results.json"
UPLOAD = "http://localhost:8080/api/documents"
FILE_NAME = "reparse-shelf.pdf"
OLD = "重解析旧稿。货架编号是甲旧九九。"
NEW = "重解析新稿。货架编号是乙新八八。"


def text_pdf(text):
    if "SimHei" not in pdfmetrics.getRegisteredFontNames():
        pdfmetrics.registerFont(TTFont("SimHei", r"C:\Windows\Fonts\simhei.ttf"))
    buffer = BytesIO()
    sheet = canvas.Canvas(buffer)
    sheet.setFont("SimHei", 16)
    sheet.drawString(72, 720, text)
    sheet.save()
    return buffer.getvalue()


def upload(payload):
    boundary = "----reparse" + uuid.uuid4().hex
    head = (
        f"--{boundary}\r\n"
        f'Content-Disposition: form-data; name="file"; filename="{FILE_NAME}"\r\n'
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


def rows_for_name():
    sql = (
        "SELECT document_id::text, content FROM document_chunk "
        "WHERE document_name = '" + FILE_NAME + "' ORDER BY content"
    )
    completed = subprocess.run(
        ["docker", "exec", "mda-postgres", "psql", "-U", "postgres", "-d", "mda_vector", "-A", "-F", "\t", "-c", sql],
        check=True,
        capture_output=True,
        text=True,
        encoding="utf-8",
    )
    lines = [line for line in completed.stdout.splitlines() if line and not line.startswith("(")]
    body = [line for line in lines if line != "document_id\tcontent"]
    return body


def delete_ids(document_ids):
    for document_id in document_ids:
        sql = "DELETE FROM document_chunk WHERE document_id = '" + str(uuid.UUID(document_id)) + "'::uuid"
        subprocess.run(
            ["docker", "exec", "mda-postgres", "psql", "-U", "postgres", "-d", "mda_vector", "-c", sql],
            check=True,
            capture_output=True,
            text=True,
        )


def main():
    created = []
    report = {}
    try:
        _, first = upload(text_pdf(OLD))
        _, second = upload(text_pdf(NEW))
        first_data = first.get("data") or {}
        second_data = second.get("data") or {}
        for item in (first_data, second_data):
            if item.get("documentId"):
                created.append(item["documentId"])
        print("ingest", first_data.get("status"), first_data.get("documentId"), second_data.get("status"), second_data.get("documentId"), flush=True)
        stored = rows_for_name()
        contents = [line.split("\t", 1)[1] if "\t" in line else line for line in stored]
        old_gone = not any("甲旧九九" in text for text in contents)
        new_kept = any("乙新八八" in text for text in contents)
        report = stamp({
            "endpoint": UPLOAD,
            "fileName": FILE_NAME,
            "firstStatus": first_data.get("status"),
            "firstDocumentId": first_data.get("documentId"),
            "secondStatus": second_data.get("status"),
            "secondDocumentId": second_data.get("documentId"),
            "rowsAfterSecondUpload": stored,
            "oldVectorGone": old_gone,
            "newVectorKept": new_kept,
            "passed": old_gone and new_kept and first_data.get("status") == "STORED" and second_data.get("status") == "STORED",
        })
        print(json.dumps({k: report[k] for k in ("firstStatus", "secondStatus", "oldVectorGone", "newVectorKept", "passed")}, ensure_ascii=False), flush=True)
    finally:
        delete_ids(created)
        leftover = rows_for_name()
        report["deletedDocumentIds"] = created
        report["rowsAfterDelete"] = leftover
        OUT.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
        print("leftover", leftover, flush=True)


if __name__ == "__main__":
    main()
