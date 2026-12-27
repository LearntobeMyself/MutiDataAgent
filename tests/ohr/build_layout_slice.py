"""Freeze chart, reading-order, and one extra table question from qas_v2.

The frozen 52 stay in questions.json. This file only adds official questions
whose original PDF page is already in pdfs.zip. evidence_context is not copied.
"""

import json
import zipfile
from collections import defaultdict
from pathlib import Path

from pypdf import PdfReader
import io

ROOT = Path(__file__).resolve().parents[2]
QAS = ROOT / "data" / "ohr-bench" / "official" / "qas_v2.json"
PDFS = ROOT / "data" / "ohr-bench" / "official" / "pdfs.zip"
FROZEN = Path(__file__).resolve().parent / "questions.json"
OUT = Path(__file__).resolve().parent / "layout-questions.json"
QUOTAS = {"chart": 12, "reading-order": 12, "table": 1}
SOURCE_NAME = {"chart": "chart", "reading_order": "reading-order", "table": "table"}


def clean(value):
    return " ".join(str(value or "").split())


def take(items, count, used_pages):
    by_domain = defaultdict(list)
    for item in items:
        by_domain[item["domain"]].append(item)
    chosen = []
    while len(chosen) < count:
        progressed = False
        for domain in sorted(by_domain):
            pending = by_domain[domain]
            while pending:
                item = pending.pop(0)
                key = (item["docName"], item["sourcePage"])
                if key in used_pages:
                    continue
                used_pages.add(key)
                chosen.append(item)
                progressed = True
                break
            if len(chosen) >= count:
                break
        if not progressed:
            break
    return chosen


def page_count(archive, entry, cache):
    if entry not in cache:
        reader = PdfReader(io.BytesIO(archive.read(entry)))
        cache[entry] = len(reader.pages)
    return cache[entry]


def main():
    frozen = json.loads(FROZEN.read_text(encoding="utf-8"))
    used_ids = set()
    used_pages = set()
    for item in frozen["questions"]:
        if item.get("officialId"):
            used_ids.add(item["officialId"])
        if item.get("docName") and "sourcePage" in item:
            used_pages.add((item["docName"], item["sourcePage"]))
        for part in item.get("parts") or []:
            if part.get("docName") and "sourcePage" in part:
                used_pages.add((part["docName"], part["sourcePage"]))

    rows = json.loads(QAS.read_text(encoding="utf-8"))
    grouped = defaultdict(list)
    with zipfile.ZipFile(PDFS) as archive:
        names = set(archive.namelist())
    for row in sorted(rows, key=lambda value: value["ID"]):
        official_source = row.get("evidence_source")
        evidence = SOURCE_NAME.get(official_source)
        if evidence not in QUOTAS:
            continue
        official_id = str(row["ID"])
        if official_id in used_ids:
            continue
        answer = clean(row.get("answers"))
        if str(row.get("answer_form")) == "Yes/No" or len(answer) < 4:
            continue
        doc_name = str(row["doc_name"])
        entry = doc_name + ".pdf"
        if entry not in names:
            continue
        if not isinstance(row["evidence_page_no"], int):
            continue
        source_page = row["evidence_page_no"]
        if source_page < 0 or (doc_name, source_page) in used_pages:
            continue
        grouped[evidence].append(
            {
                "officialId": official_id,
                "domain": str(row.get("doc_type") or ""),
                "docName": doc_name,
                "sourcePage": source_page,
                "zipEntry": entry,
                "evidenceSource": evidence,
                "officialEvidenceSource": official_source,
                "answerForm": str(row.get("answer_form") or ""),
                "question": clean(row.get("questions")),
                "answer": answer,
            }
        )

    selected = []
    for evidence, count in QUOTAS.items():
        selected.extend(take(grouped[evidence], count, used_pages))

    with zipfile.ZipFile(PDFS) as archive:
        counts = {}
        kept = []
        for item in selected:
            try:
                total = page_count(archive, item["zipEntry"], counts)
            except Exception as ex:
                print("skip-unreadable", item["officialId"], ex)
                continue
            if item["sourcePage"] >= total:
                print("skip-page", item["officialId"], item["sourcePage"], total)
                continue
            kept.append(item)
        selected = kept

    kind_of = {"chart": "CHT", "reading-order": "ORD", "table": "XTAB"}
    seen = defaultdict(int)
    questions = []
    for item in selected:
        kind = kind_of[item["evidenceSource"]]
        seen[kind] += 1
        questions.append(
            {
                "id": f"OHR-{kind}-{seen[kind]:02d}",
                "evidenceSource": item["evidenceSource"],
                "officialEvidenceSource": item["officialEvidenceSource"],
                "domain": item["domain"],
                "docName": item["docName"],
                "fileName": f"ohr-v2-{kind.lower()}-{seen[kind]:02d}.pdf",
                "sourcePage": item["sourcePage"],
                "zipEntry": item["zipEntry"],
                "officialId": item["officialId"],
                "answerForm": item["answerForm"],
                "question": item["question"],
                "answer": item["answer"],
            }
        )

    frozen_counts = {"text": 20, "table": 15, "equation": 15, "cross-document": 2}
    combined = dict(frozen_counts)
    for item in questions:
        combined[item["evidenceSource"]] = combined.get(item["evidenceSource"], 0) + 1
    total = sum(combined.values())
    shares = {name: round(count / total, 4) for name, count in combined.items()}
    payload = {
        "benchmark": "OHR-Bench layout slice",
        "source": "data/ohr-bench/official/qas_v2.json",
        "notOfficialFullSet": True,
        "endpoint": "http://localhost:8080/api/rag/ask",
        "uploadEndpoint": "http://localhost:8080/api/documents",
        "topK": 5,
        "threshold": 0.4,
        "frozenQuestionCount": 52,
        "addedQuestionCount": len(questions),
        "combinedQuestionCount": total,
        "combinedCounts": combined,
        "combinedShares": shares,
        "questions": questions,
    }
    OUT.write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")
    print("wrote", len(questions), "combined", total, shares)
    for item in questions:
        print(item["id"], item["domain"], item["sourcePage"], item["answerForm"], len(item["answer"]))


if __name__ == "__main__":
    main()
