"""Freeze a stratified OHR-Bench subset from the local parquet.

The questions come from OHR-Bench.parquet. qas_v2.json is not in this
download, so chart and reading-order questions are not invented here.
This script does not upload anything.
"""

import json
from collections import defaultdict
from pathlib import Path

import pandas as pd

ROOT = Path(__file__).resolve().parents[2]
PARQUET = ROOT / "data" / "ohr-bench" / "official" / "OHR-Bench.parquet"
PDF_ZIP = ROOT / "data" / "ohr-bench" / "official" / "pdfs.zip"
OUT = Path(__file__).resolve().parent / "questions.json"
QUOTAS = {"text": 20, "table": 15, "equation": 15}


def clean(value):
    return " ".join(str(value or "").split())


def acceptable(item):
    answer = clean(item["answer"])
    if item["evidenceSource"] not in QUOTAS:
        return False
    if item["answerForm"] == "Yes/No":
        return False
    if len(answer) < 4:
        return False
    if not item["zipEntry"]:
        return False
    if item["sourcePage"] < 0:
        return False
    return True


def occurs_once(text, answer):
    if not text or not answer:
        return False
    return str(text).count(answer) == 1


def take(items, count):
    by_domain = defaultdict(list)
    for item in items:
        by_domain[item["domain"]].append(item)
    chosen = []
    used_pages = set()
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


def file_name(item):
    base = Path(item["docName"]).name
    safe = "".join(ch if ch.isalnum() or ch in "-_" else "_" for ch in base)
    return f"ohr-{item['domain']}-{safe}-p{item['sourcePage']}.pdf"


def main():
    import zipfile

    names = set(zipfile.ZipFile(PDF_ZIP).namelist())
    frame = pd.read_parquet(PARQUET, columns=["domain", "doc_name", "page_idx", "gt_text", "qas"])
    pages = {}
    items = []
    for _, row in frame.iterrows():
        page_idx = int(row.page_idx)
        pages[(row.doc_name, page_idx)] = row.gt_text
        qas = row.qas
        if qas is None:
            continue
        ids = list(qas["ID"])
        for index, official_id in enumerate(ids):
            doc_name = str(qas["doc_name"][index])
            source_page = int(qas["evidence_page_no"][index])
            entry = doc_name + ".pdf"
            answer = str(qas["answers"][index])
            evidence = str(qas["evidence_context"][index])
            items.append(
                {
                    "officialId": str(official_id),
                    "domain": str(qas["doc_type"][index] or row.domain),
                    "docName": doc_name,
                    "sourcePage": source_page,
                    "zipEntry": entry if entry in names else "",
                    "evidenceSource": str(qas["evidence_source"][index]),
                    "answerForm": str(qas["answer_form"][index]),
                    "question": str(qas["questions"][index]),
                    "answer": answer,
                    "evidenceContext": evidence,
                    "tableCellOnly": False,
                }
            )

    grouped = defaultdict(list)
    for item in sorted(items, key=lambda value: value["officialId"]):
        if not acceptable(item):
            continue
        if item["evidenceSource"] == "table":
            gt = pages.get((item["docName"], item["sourcePage"]), "")
            item["tableCellOnly"] = item["answer"] in item["evidenceContext"] and occurs_once(gt, item["answer"])
        grouped[item["evidenceSource"]].append(item)

    selected = []
    cell_only = take([item for item in grouped["table"] if item["tableCellOnly"]], 3)
    selected.extend(cell_only)
    used = {(item["docName"], item["sourcePage"]) for item in cell_only}
    remaining_table = [
        item for item in grouped["table"] if (item["docName"], item["sourcePage"]) not in used
    ]
    selected.extend(take(remaining_table, QUOTAS["table"] - len(cell_only)))
    selected.extend(take(grouped["text"], QUOTAS["text"]))
    selected.extend(take(grouped["equation"], QUOTAS["equation"]))

    questions = []
    seen_kind = defaultdict(int)
    for item in selected:
        kind = {"text": "TXT", "table": "TAB", "equation": "FOR"}[item["evidenceSource"]]
        seen_kind[kind] += 1
        questions.append(
            {
                "id": f"OHR-{kind}-{seen_kind[kind]:02d}",
                "evidenceSource": item["evidenceSource"],
                "domain": item["domain"],
                "docName": item["docName"],
                "fileName": file_name(item),
                "sourcePage": item["sourcePage"],
                "zipEntry": item["zipEntry"],
                "officialId": item["officialId"],
                "answerForm": item["answerForm"],
                "tableCellOnly": item["tableCellOnly"],
                "question": item["question"],
                "answer": item["answer"],
                "evidenceContext": item["evidenceContext"],
            }
        )

    text_items = [item for item in questions if item["evidenceSource"] == "text"]
    used_ids = set()
    pairs = []
    for left in text_items:
        if left["id"] in used_ids:
            continue
        right = next(
            (
                item
                for item in text_items
                if item["id"] not in used_ids
                and item["id"] != left["id"]
                and item["fileName"] != left["fileName"]
            ),
            None,
        )
        if right is None:
            continue
        used_ids.add(left["id"])
        used_ids.add(right["id"])
        pairs.append((left, right))
        if len(pairs) == 2:
            break
    for index, (left, right) in enumerate(pairs, start=1):
        questions.append(
            {
                "id": f"OHR-X-{index:02d}",
                "evidenceSource": "cross-document",
                "domain": f"{left['domain']}+{right['domain']}",
                "question": "Answer both questions from the documents. First: "
                + left["question"]
                + " Second: "
                + right["question"],
                "parts": [
                    {
                        "fileName": left["fileName"],
                        "docName": left["docName"],
                        "answer": left["answer"],
                        "sourcePage": left["sourcePage"],
                    },
                    {
                        "fileName": right["fileName"],
                        "docName": right["docName"],
                        "answer": right["answer"],
                        "sourcePage": right["sourcePage"],
                    },
                ],
            }
        )

    payload = {
        "benchmark": "OHR-Bench subset",
        "source": "data/ohr-bench/official/OHR-Bench.parquet",
        "notOfficialFullSet": True,
        "missingQuestionFiles": ["qas_v2.json"],
        "gaps": ["chart", "reading-order"],
        "endpoint": "http://localhost:8080/api/rag/ask",
        "uploadEndpoint": "http://localhost:8080/api/documents",
        "topK": 5,
        "threshold": 0.4,
        "questions": questions,
    }
    OUT.write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")
    counts = defaultdict(int)
    cells = 0
    for item in questions:
        counts[item["evidenceSource"]] += 1
        cells += 1 if item.get("tableCellOnly") else 0
    print("wrote", OUT, "questions", len(questions), dict(counts), "tableCellOnly", cells)


if __name__ == "__main__":
    main()
