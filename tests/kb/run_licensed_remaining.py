"""Finish the remaining licensed-document question slices in one run.

Ten new positives: five single-document, three cross-document, two version
conflicts. Together with the earlier dev, cross-lingual, and table-only
questions, that is 30 positives. Only question text is sent to /api/ask.
"""

import json
import time
import uuid
import urllib.request
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

ROOT = Path(__file__).resolve().parent
RESULTS = ROOT / "licensed-remaining-results.json"
ASK = "http://localhost:8080/api/ask"
DISCLAIMER = ("常识", "而非文档依据", "不属于本次", "无法回答", "无法根据", "无法得知", "没有相关")


def ask(question):
    body = json.dumps(
        {"question": question, "sessionId": "rk-rest-" + uuid.uuid4().hex},
        ensure_ascii=False,
    ).encode("utf-8")
    request = urllib.request.Request(
        ASK, data=body, headers={"Content-Type": "application/json"}, method="POST"
    )
    started = time.perf_counter()
    with urllib.request.urlopen(request, timeout=180) as response:
        payload = json.loads(response.read().decode("utf-8"))
    return payload, round((time.perf_counter() - started) * 1000)


def digits(text):
    return "".join(ch for ch in (text or "") if ch.isdigit())


def has_fact(answer, fact):
    if fact.isdigit():
        return fact in digits(answer)
    return fact.lower() in (answer or "").lower()


def sources_of(payload):
    data = payload.get("data") or {}
    result = data.get("result") if isinstance(data.get("result"), dict) else {}
    return data, result.get("sources") or []


def named(sources, name):
    return any(source.get("documentName") == name for source in sources[:5])


def paged(sources, name, pages):
    return any(
        source.get("documentName") == name and source.get("page") in pages
        for source in sources[:5]
    )


ITEMS = [
    {
        "id": "RK-P-01",
        "kind": "positive",
        "question": "According to the ingested Constitution, how old must a person be to serve in the House of Representatives?",
        "docs": [{"name": "us-constitution.pdf", "pages": [1]}],
        "facts": ["25", "twenty five", "twenty-five", "二十五"],
    },
    {
        "id": "RK-P-02",
        "kind": "positive",
        "question": "根据已入库的《论语》，有朋自远方来，是怎样的心情？",
        "docs": [{"name": "lunyu.pdf", "pages": [1]}],
        "facts": ["乐", "樂"],
    },
    {
        "id": "RK-P-03",
        "kind": "positive",
        "question": "According to the ingested Gettysburg Address pamphlet, on what date was the address given?",
        "docs": [{"name": "gettysburg-address-scan.pdf", "pages": [1]}],
        "facts": ["November 19", "1863"],
    },
    {
        "id": "RK-P-04",
        "kind": "positive",
        "question": "According to the ingested Declaration of Independence, on what date was it adopted?",
        "docs": [{"name": "declaration-of-independence.docx", "pages": [1]}],
        "facts": ["July 4", "1776", "7月4"],
    },
    {
        "id": "RK-P-05",
        "kind": "positive",
        "question": "According to the ingested 1790 census table, what was New York's total population?",
        "docs": [{"name": "census-1790-table.pdf", "pages": [2]}],
        "facts": ["340120"],
    },
    {
        "id": "RK-XD-01",
        "kind": "cross-document",
        "question": "Which ingested documents contain the phrase that all men are created equal?",
        "docs": [
            {"name": "declaration-of-independence.docx", "pages": [1]},
            {"name": "gettysburg-address-scan.pdf", "pages": [2, 3]},
        ],
        "facts": ["equal"],
        "need_all_docs": True,
    },
    {
        "id": "RK-XD-02",
        "kind": "cross-document",
        "question": "From the ingested documents, what was the 1790 United States population, and what year is on the Constitution title?",
        "docs": [
            {"name": "census-1790-table.pdf", "pages": [1]},
            {"name": "us-constitution.pdf", "pages": [1]},
        ],
        "facts": ["3929214", "1787"],
        "need_all_facts": True,
        "need_all_docs": True,
    },
    {
        "id": "RK-XD-03",
        "kind": "cross-document",
        "question": "根据已入库的两首诗，静夜思里低头在想什么，春晓里夜来是什么声音？",
        "docs": [
            {"name": "jing-ye-si.png", "pages": [1]},
            {"name": "chun-xiao.jpg", "pages": [1]},
        ],
        "facts": ["故乡", "风雨"],
        "need_all_facts": True,
        "need_all_docs": True,
    },
    {
        "id": "RK-VC-01",
        "kind": "version-conflict",
        "question": "According to the ingested 1790 census table, what two Virginia population totals are printed?",
        "docs": [{"name": "census-1790-table.pdf", "pages": [3]}],
        "facts": ["691737", "747610"],
        "need_all_facts": True,
    },
    {
        "id": "RK-VC-02",
        "kind": "version-conflict",
        "question": "According to the ingested Gettysburg pamphlet, which two years are given for its copied facsimiles?",
        "docs": [{"name": "gettysburg-address-scan.pdf", "pages": [2, 3]}],
        "facts": ["1894", "1864"],
        "need_all_facts": True,
    },
]


def main():
    rows = []
    for item in ITEMS:
        payload, elapsed_ms = ask(item["question"])
        data, sources = sources_of(payload)
        answer = data.get("answer") or ""
        doc_hits = [named(sources, doc["name"]) for doc in item["docs"]]
        page_hits = [paged(sources, doc["name"], doc["pages"]) for doc in item["docs"]]
        fact_hits = [has_fact(answer, fact) for fact in item["facts"]]
        doc_ok = all(doc_hits) if item.get("need_all_docs") else any(doc_hits)
        page_ok = all(page_hits) if item.get("need_all_docs") else any(page_hits)
        fact_ok = all(fact_hits) if item.get("need_all_facts") else any(fact_hits)
        disclaimed = any(token in answer for token in DISCLAIMER)
        top = sources[0] if sources else {}
        rows.append(
            {
                "id": item["id"],
                "kind": item["kind"],
                "question": item["question"],
                "intent": data.get("intent"),
                "documentHit": doc_ok,
                "pageHit": page_ok,
                "factMatch": fact_ok,
                "disclaimed": disclaimed,
                "evidenceSupport": fact_ok and doc_ok and page_ok and not disclaimed,
                "docHits": doc_hits,
                "factHits": fact_hits,
                "rank1Document": top.get("documentName"),
                "rank1Page": top.get("page"),
                "answer": answer[:500],
                "sources": [
                    {
                        "documentName": source.get("documentName"),
                        "page": source.get("page"),
                        "similarity": source.get("similarity"),
                        "aboveThreshold": source.get("aboveThreshold"),
                    }
                    for source in sources[:5]
                ],
                "askMs": elapsed_ms,
            }
        )
        print(item["id"], data.get("intent"), "doc", doc_ok, "page", page_ok, "fact", fact_ok, flush=True)
    by_kind = {}
    for kind in ("positive", "cross-document", "version-conflict"):
        subset = [row for row in rows if row["kind"] == kind]
        by_kind[kind] = {
            "n": len(subset),
            "documentHit": sum(row["documentHit"] for row in subset),
            "pageHit": sum(row["pageHit"] for row in subset),
            "factMatch": sum(row["factMatch"] for row in subset),
            "evidenceSupport": sum(row["evidenceSupport"] for row in subset),
        }
    report = {
        "endpoint": ASK,
        "threshold": 0.4,
        "topK": 5,
        "scope": "final ten positives: five single-document, three cross-document, two version conflicts",
        "earlierPositives": 20,
        "positiveTotalWithThisRun": 30,
        "byKind": by_kind,
        "questions": rows,
    }
    stamp(report, {"split": "dev"})
    RESULTS.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(by_kind)


if __name__ == "__main__":
    main()
