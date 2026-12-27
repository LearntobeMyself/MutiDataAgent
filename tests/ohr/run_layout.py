"""Score the qas_v2 chart and reading-order slice on original PDF pages.

Only the original page from pdfs.zip is uploaded. QA text and evidence_context
are not uploaded. Rows created by this run are deleted by document id.
"""

import json
import os
import sys
import time
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

from run_ohr import (
    call_with_retry,
    delete_document,
    extract_page,
    post_json,
    score_question,
    summarize,
    upload,
    wait_for_ask,
)

ROOT = Path(__file__).resolve().parent
QUESTIONS = ROOT / "layout-questions.json"
RESULTS = ROOT / "layout-results.json"
PDF_ZIP = ROOT.parents[1] / "data" / "ohr-bench" / "official" / "pdfs.zip"


def main():
    spec = json.loads(QUESTIONS.read_text(encoding="utf-8"))
    report = {
        "benchmark": spec["benchmark"],
        "source": spec["source"],
        "notOfficialFullSet": True,
        "officialClaim": "这是 qas_v2 的分层子集，不是完整官方评测，也不是主办方成绩。",
        "frozenQuestionCount": spec["frozenQuestionCount"],
        "combinedQuestionCount": spec["combinedQuestionCount"],
        "combinedCounts": spec["combinedCounts"],
        "combinedShares": spec["combinedShares"],
        "topK": spec["topK"],
        "threshold": spec["threshold"],
        "byEvidence": {},
        "questions": [],
    }
    created = []
    pages = {}
    archive = zipfile.ZipFile(PDF_ZIP)
    lookup = {item["fileName"]: item for item in spec["questions"]}
    try:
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
                "expectedAnswer": item["answer"],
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
        if os.environ.get("OHR_KEEP") != "1":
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
