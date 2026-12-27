"""Score a frozen OHR slice on official semantic_noise_severe text.

The document body is that noise field, not gt_text and not evidence_context.
Uploaded rows are deleted after the run. Threshold and Top-K stay at the subset values.
"""

import io
import json
import subprocess
import time
import urllib.request
import uuid
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp
from ohr.run_ohr import call_with_retry, contains_answer, delete_document, post_json, upload, wait_for_ask

ROOT = Path(__file__).resolve().parent
QUESTIONS = ROOT / "noise-questions.json"
RESULTS = ROOT / "noise-results.json"
PARQUET = ROOT.parents[1] / "data" / "ohr-bench" / "official" / "OHR-Bench.parquet"


def noise_pages(field):
    import pandas as pd

    frame = pd.read_parquet(PARQUET, columns=["doc_name", "page_idx", field])
    pages = {}
    for _, row in frame.iterrows():
        text = row[field]
        if isinstance(text, str) and text.strip():
            pages[(str(row.doc_name), int(row.page_idx))] = text
    return pages


def pdf_from_text(text):
    from reportlab.lib.pagesizes import A4
    from reportlab.pdfbase import pdfmetrics
    from reportlab.pdfbase.ttfonts import TTFont
    from reportlab.pdfgen import canvas

    font_path = Path(r"C:\Windows\Fonts\simhei.ttf")
    pdfmetrics.registerFont(TTFont("SimHei", str(font_path)))
    buffer = io.BytesIO()
    writer = canvas.Canvas(buffer, pagesize=A4)
    _, height = A4
    writer.setFont("SimHei", 9)
    y = height - 48
    for raw in text.splitlines() or [""]:
        line = raw
        while True:
            chunk = line[:90]
            line = line[90:]
            if y < 40:
                writer.showPage()
                writer.setFont("SimHei", 9)
                y = height - 48
            writer.drawString(40, y, chunk)
            y -= 12
            if not line:
                break
    writer.save()
    return buffer.getvalue()


def main():
    spec = json.loads(QUESTIONS.read_text(encoding="utf-8"))
    pages = noise_pages(spec["noiseField"])
    created = []
    ingest = {}
    records = []
    try:
        for item in spec["questions"]:
            text = pages.get((item["docName"], int(item["sourcePage"])))
            if not text:
                raise SystemExit("missing noise text for " + item["id"])
            pdf_bytes = pdf_from_text(text)
            status, payload = call_with_retry(
                lambda: upload(spec["uploadEndpoint"], item["fileName"], pdf_bytes, 300)
            )
            data = payload.get("data") or {}
            ingest[item["id"]] = {
                "status": data.get("status"),
                "documentId": data.get("documentId"),
                "error": data.get("error") or payload.get("message"),
            }
            if data.get("documentId") and data.get("status") in {"STORED", "ALREADY_STORED"}:
                created.append(data["documentId"])
            print("ingest", item["id"], data.get("status"), flush=True)
        wait_for_ask()
        for item in spec["questions"]:
            started = time.perf_counter()
            status, payload = call_with_retry(
                lambda: post_json(spec["endpoint"], {"question": item["question"]}, 180)
            )
            data = payload.get("data") or {}
            sources = data.get("sources") or []
            answer = data.get("answer") or ""
            names = [source.get("documentName") for source in sources if source.get("aboveThreshold")]
            recall = item["fileName"] in names
            answer_ok = contains_answer(item["answer"], answer)
            records.append(
                {
                    "id": item["id"],
                    "evidenceSource": item["evidenceSource"],
                    "noiseField": spec["noiseField"],
                    "recallAtK": recall,
                    "answerHit": answer_ok,
                    "httpStatus": status,
                    "answer": answer,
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
            print(item["id"], recall, answer_ok, flush=True)
    finally:
        for document_id in created:
            delete_document(document_id)
            print("deleted", document_id, flush=True)
    subset_size = int(spec["subsetSize"])
    report = {
        "endpoint": spec["endpoint"],
        "noiseField": spec["noiseField"],
        "subsetSize": subset_size,
        "questions": len(records),
        "shareOfSubset": round(len(records) / subset_size, 3) if subset_size else 0,
        "recallAt5": sum(1 for item in records if item["recallAtK"]),
        "answerHit": sum(1 for item in records if item["answerHit"]),
        "ingest": ingest,
        "deletedDocumentIds": created,
        "records": records,
        "note": "官方 semantic_noise_severe 文本页。不是原始扫描页，也不是完整官方评测。阈值和 Top-K 未改。",
    }
    stamp(report, spec)
    RESULTS.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(
        f"noise {report['recallAt5']}/{len(records)} recall, {report['answerHit']}/{len(records)} answer, "
        f"share {report['shareOfSubset']}"
    )


if __name__ == "__main__":
    main()
