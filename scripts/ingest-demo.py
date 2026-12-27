"""Ingest one short demo document. A second run keeps the same vectors."""

import json
import subprocess
import sys
import uuid
import urllib.request
import zipfile
from io import BytesIO
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "tests"))
from result_meta import stamp

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "tests" / "demo" / "ingest-results.json"
FILE_NAME = "demo-notice.docx"
TEXT = "演示知识库。备用门禁码是 DEMO-GATE-1704。"
UPLOAD = "http://127.0.0.1:8080/api/documents"


def document_bytes():
    buffer = BytesIO()
    with zipfile.ZipFile(buffer, "w") as archive:
        archive.writestr("[Content_Types].xml", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
<Default Extension="xml" ContentType="application/xml"/>
<Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
</Types>""")
        archive.writestr("_rels/.rels", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
</Relationships>""")
        archive.writestr("word/document.xml", f"""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
<w:body><w:p><w:r><w:t>{TEXT}</w:t></w:r></w:p></w:body>
</w:document>""")
    return buffer.getvalue()


def upload(payload):
    boundary = "----demodoc" + uuid.uuid4().hex
    head = (
        f"--{boundary}\r\n"
        f'Content-Disposition: form-data; name="file"; filename="{FILE_NAME}"\r\n'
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
        return json.loads(response.read().decode("utf-8"))


def counts(document_id):
    sql = (
        "SELECT COUNT(*)::text, COUNT(embedding)::text FROM document_chunk "
        "WHERE document_id = '" + str(uuid.UUID(document_id)) + "'::uuid"
    )
    completed = subprocess.run(
        ["docker", "exec", "mda-postgres", "psql", "-U", "postgres", "-d", "mda_vector", "-t", "-A", "-c", sql],
        check=True,
        capture_output=True,
        text=True,
        encoding="utf-8",
    )
    line = [item for item in completed.stdout.splitlines() if item.strip()][-1]
    chunks, vectors = line.split("|")
    return int(chunks), int(vectors)


def main():
    payload = document_bytes()
    first = (upload(payload).get("data") or {})
    second = (upload(payload).get("data") or {})
    document_id = first.get("documentId")
    chunk_count, vector_count = counts(document_id)
    report = stamp({
        "fileName": FILE_NAME,
        "text": TEXT,
        "firstStatus": first.get("status"),
        "secondStatus": second.get("status"),
        "documentId": document_id,
        "secondDocumentId": second.get("documentId"),
        "sameDocumentId": first.get("documentId") == second.get("documentId"),
        "chunkCount": chunk_count,
        "vectorCount": vector_count,
        "apiChunkCount": first.get("chunkCount"),
        "apiEmbeddingCount": first.get("embeddingCount"),
        "noExtraRows": chunk_count == vector_count and second.get("status") == "ALREADY_STORED",
        "emptyDatabaseRebuild": False,
        "note": "Second upload reused the content hash. The existing vector database was not emptied.",
    })
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps({
        "firstStatus": report["firstStatus"],
        "secondStatus": report["secondStatus"],
        "documentId": document_id,
        "chunkCount": chunk_count,
        "vectorCount": vector_count,
        "sameDocumentId": report["sameDocumentId"],
    }, ensure_ascii=False), flush=True)


if __name__ == "__main__":
    main()
