"""Ingest original OHR-Bench PDF pages and score the frozen subset.

QA text and evidence_context are not uploaded. Only the original PDF page
from pdfs.zip is uploaded. Rows created by this run are deleted by document id.
"""

import io
import json
import os
import subprocess
import time
import urllib.error
import urllib.request
import uuid
from collections import defaultdict
from pathlib import Path
import sys
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

from pypdf import PdfReader, PdfWriter

ROOT = Path(__file__).resolve().parent
QUESTIONS = ROOT / "questions.json"
RESULTS = ROOT / "results.json"
PDF_ZIP = ROOT.parents[1] / "data" / "ohr-bench" / "official" / "pdfs.zip"


def call_with_retry(action):
    last = None
    for attempt in range(6):
        try:
            return action()
        except urllib.error.HTTPError as ex:
            last = ex
            if ex.code not in (502, 503, 504):
                raise
        except (urllib.error.URLError, TimeoutError) as ex:
            last = ex
        time.sleep(min(30, 5 * (attempt + 1)))
    raise last


def wait_for_ask(base="http://localhost:8080"):
    for _ in range(30):
        try:
            request = urllib.request.Request(base + "/api/health")
            with urllib.request.urlopen(request, timeout=5) as response:
                payload = json.loads(response.read().decode("utf-8"))
            if payload.get("success") is True:
                return
        except Exception:
            pass
        time.sleep(2)
    raise RuntimeError("backend is not answering /api/health")


def stored_ids(file_names):
    names = ",".join("'" + name.replace("'", "''") + "'" for name in file_names)
    sql = (
        "SELECT DISTINCT document_id::text, document_name FROM document_chunk "
        "WHERE document_name IN (" + names + ");"
    )
    completed = subprocess.run(
        ["docker", "exec", "mda-postgres", "psql", "-U", "postgres", "-d", "mda_vector", "-At", "-F", ",", "-c", sql],
        check=True,
        capture_output=True,
        text=True,
    )
    found = {}
    for line in completed.stdout.splitlines():
        if not line.strip() or "," not in line:
            continue
        document_id, name = line.strip().split(",", 1)
        found[name] = document_id
    return found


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


def upload(url, file_name, pdf_bytes, timeout):
    boundary = "----mdaohr" + uuid.uuid4().hex
    head = (
        f"--{boundary}\r\n"
        f'Content-Disposition: form-data; name="file"; filename="{file_name}"\r\n'
        "Content-Type: application/pdf\r\n\r\n"
    ).encode("utf-8")
    tail = f"\r\n--{boundary}--\r\n".encode("utf-8")
    request = urllib.request.Request(
        url,
        data=head + pdf_bytes + tail,
        headers={"Content-Type": f"multipart/form-data; boundary={boundary}"},
        method="POST",
    )
    with urllib.request.urlopen(request, timeout=timeout) as response:
        return response.status, json.loads(response.read().decode("utf-8"))


def extract_page(archive, entry, page_index):
    reader = PdfReader(io.BytesIO(archive.read(entry)))
    if page_index < 0 or page_index >= len(reader.pages):
        raise IndexError(f"page {page_index} outside {len(reader.pages)}")
    writer = PdfWriter()
    writer.add_page(reader.pages[page_index])
    output = io.BytesIO()
    writer.write(output)
    return output.getvalue()


def norm(text):
    return "".join(ch.lower() for ch in str(text or "") if ch.isalnum())


def contains_answer(expected, answer):
    needle = norm(expected)
    return bool(needle) and needle in norm(answer)


def names_of(sources):
    return [source.get("documentName") for source in sources]


def delete_document(document_id):
    sql = "DELETE FROM document_chunk WHERE document_id = '" + str(uuid.UUID(document_id)) + "'::uuid"
    subprocess.run(
        ["docker", "exec", "mda-postgres", "psql", "-U", "postgres", "-d", "mda_vector", "-c", sql],
        check=True,
        capture_output=True,
        text=True,
    )


def score_question(item, sources, answer):
    if item["evidenceSource"] == "cross-document":
        parts = item["parts"]
        recall = all(part["fileName"] in names_of(sources) for part in parts)
        answer_ok = all(contains_answer(part["answer"], answer) for part in parts)
        return recall, answer_ok
    recall = item["fileName"] in names_of(sources)
    return recall, contains_answer(item["answer"], answer)


def blank_summary(spec):
    return {
        "benchmark": spec["benchmark"],
        "source": spec["source"],
        "notOfficialFullSet": True,
        "officialClaim": "这是本地 OHR-Bench.parquet 的子集，不是完整官方评测，也不是主办方成绩。",
        "gaps": [
            {
                "evidenceSource": "chart",
                "status": "GAP",
                "reason": "下载里没有 qas_v2.json，OHR-Bench.parquet 的题目没有 chart。",
            },
            {
                "evidenceSource": "reading-order",
                "status": "GAP",
                "reason": "下载里没有 qas_v2.json，OHR-Bench.parquet 的题目没有 reading order。",
            },
        ],
        "topK": spec["topK"],
        "threshold": spec["threshold"],
        "byEvidence": {},
        "questions": [],
    }


def summarize(records):
    grouped = defaultdict(lambda: {"questions": 0, "recall": 0, "answer": 0, "both": 0})
    for record in records:
        bucket = grouped[record["evidenceSource"]]
        bucket["questions"] += 1
        bucket["recall"] += 1 if record["recallAtK"] else 0
        bucket["answer"] += 1 if record["answerHit"] else 0
        bucket["both"] += 1 if record["recallAtK"] and record["answerHit"] else 0
    rendered = {}
    for name, bucket in grouped.items():
        total = bucket["questions"]
        rendered[name] = {
            "questions": total,
            "recallAt5": bucket["recall"],
            "answerHit": bucket["answer"],
            "both": bucket["both"],
            "recallAt5Rate": round(bucket["recall"] / total, 4) if total else None,
            "answerRate": round(bucket["answer"] / total, 4) if total else None,
        }
    return rendered


def main():
    spec = json.loads(QUESTIONS.read_text(encoding="utf-8"))
    report = blank_summary(spec)
    created = []
    pages = {}
    import zipfile

    archive = zipfile.ZipFile(PDF_ZIP)
    needed = {}
    for item in spec["questions"]:
        if item["evidenceSource"] == "cross-document":
            for part in item["parts"]:
                needed[part["fileName"]] = None
        else:
            needed[item["fileName"]] = item
    lookup = {}
    for item in spec["questions"]:
        if "fileName" in item:
            lookup[item["fileName"]] = item
    skip_ingest = os.environ.get("OHR_SKIP_INGEST") == "1"
    try:
        if skip_ingest:
            found = stored_ids(lookup)
            for file_name in lookup:
                document_id = found.get(file_name)
                pages[file_name] = {
                    "success": document_id is not None,
                    "status": "ALREADY_STORED" if document_id else "MISSING",
                    "documentId": document_id,
                }
                if document_id:
                    created.append(document_id)
                print("reuse", file_name, pages[file_name]["status"], flush=True)
        else:
            for file_name, item in lookup.items():
                try:
                    pdf_bytes = extract_page(archive, item["zipEntry"], item["sourcePage"])
                    status, payload = call_with_retry(
                        lambda: upload(spec["uploadEndpoint"], file_name, pdf_bytes, 300)
                    )
                    data = payload.get("data") or {}
                    pages[file_name] = {
                        "httpStatus": status,
                        "success": payload.get("success"),
                        "status": data.get("status"),
                        "documentId": data.get("documentId"),
                        "error": data.get("error") or payload.get("message"),
                        "pageCount": data.get("pageCount"),
                    }
                    if data.get("documentId") and data.get("status") in {"STORED", "ALREADY_STORED"}:
                        created.append(data["documentId"])
                    print("ingest", file_name, data.get("status"), data.get("error"), flush=True)
                except Exception as ex:
                    pages[file_name] = {"success": False, "error": str(ex)}
                    print("ingest-failed", file_name, ex, flush=True)

        wait_for_ask()
        for item in spec["questions"]:
            started = time.perf_counter()
            record = {
                "id": item["id"],
                "evidenceSource": item["evidenceSource"],
                "question": item["question"],
                "expectedAnswer": item.get("answer")
                or [part["answer"] for part in item.get("parts", [])],
                "tableCellOnly": item.get("tableCellOnly", False),
                "recallAtK": False,
                "answerHit": False,
            }
            try:
                status, payload = call_with_retry(
                    lambda: post_json(spec["endpoint"], {"question": item["question"]}, 180)
                )
                data = payload.get("data") or {}
                sources = data.get("sources") or []
                answer = data.get("answer")
                retrieval = data.get("retrieval") or {}
                recall, answer_ok = score_question(item, sources, answer)
                record.update(
                    {
                        "httpStatus": status,
                        "apiSuccess": payload.get("success"),
                        "error": data.get("error"),
                        "answer": answer,
                        "topK": retrieval.get("topK"),
                        "threshold": retrieval.get("threshold"),
                        "returnedCount": retrieval.get("returnedCount"),
                        "recallAtK": recall,
                        "answerHit": answer_ok,
                        "sources": [
                            {
                                "documentName": source.get("documentName"),
                                "page": source.get("page"),
                                "similarity": source.get("similarity"),
                                "aboveThreshold": source.get("aboveThreshold"),
                            }
                            for source in sources
                        ],
                        "elapsedMs": round((time.perf_counter() - started) * 1000),
                    }
                )
            except Exception as ex:
                record["error"] = str(ex)
                record["elapsedMs"] = round((time.perf_counter() - started) * 1000)
            report["questions"].append(record)
            report["byEvidence"] = summarize(report["questions"])
            stamp(report, spec)
            RESULTS.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
            print(item["id"], record["recallAtK"], record["answerHit"], record.get("error"), flush=True)
    finally:
        for document_id in created:
            delete_document(document_id)
            print("deleted", document_id, flush=True)
        report["deletedDocumentIds"] = created
        report["ingest"] = pages
        report["byEvidence"] = summarize(report["questions"])
        stamp(report, spec)
        RESULTS.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")


if __name__ == "__main__":
    main()
