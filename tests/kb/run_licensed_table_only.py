"""Ask five questions whose answers are only in the 1790 census table.

Only the question text is sent to /api/ask. Expected pages and population
figures stay in this scorer. Threshold and Top-K stay at the server defaults.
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
RESULTS = ROOT / "licensed-table-only-results.json"
ASK = "http://localhost:8080/api/ask"
DOCUMENT = "census-1790-table.pdf"
DISCLAIMER = ("常识", "而非文档依据", "不属于本次文档检索", "无法回答", "无法根据文档")
ITEMS = [
    {
        "id": "RK-TB-01",
        "question": "According to the ingested 1790 census table, what was Maine's total population?",
        "pages": [2],
        "facts": ["96540"],
    },
    {
        "id": "RK-TB-02",
        "question": "According to the ingested 1790 census table, what was Pennsylvania's total population?",
        "pages": [2],
        "facts": ["434373"],
    },
    {
        "id": "RK-TB-03",
        "question": "According to the ingested 1790 census table, what was the total population of the United States?",
        "pages": [1],
        "facts": ["3929214"],
    },
    {
        "id": "RK-TB-04",
        "question": "According to the ingested 1790 census table, what was Tennessee's total population?",
        "pages": [3],
        "facts": ["35691"],
    },
    {
        "id": "RK-TB-05",
        "question": "According to the ingested 1790 census table, what was Delaware's total population?",
        "pages": [3],
        "facts": ["59096"],
    },
]


def ask(question):
    body = json.dumps(
        {"question": question, "sessionId": "rk-tb-" + uuid.uuid4().hex},
        ensure_ascii=False,
    ).encode("utf-8")
    request = urllib.request.Request(
        ASK, data=body, headers={"Content-Type": "application/json"}, method="POST"
    )
    started = time.perf_counter()
    with urllib.request.urlopen(request, timeout=180) as response:
        payload = json.loads(response.read().decode("utf-8"))
        status = response.status
    return status, payload, round((time.perf_counter() - started) * 1000)


def digits(text):
    return "".join(ch for ch in (text or "") if ch.isdigit())


def main():
    rows = []
    for item in ITEMS:
        status, payload, elapsed_ms = ask(item["question"])
        data = payload.get("data") or {}
        result = data.get("result") if isinstance(data.get("result"), dict) else {}
        sources = result.get("sources") or []
        answer = data.get("answer") or ""
        pages = item["pages"]
        doc_hit = any(source.get("documentName") == DOCUMENT for source in sources[:5])
        page_hit = any(
            source.get("documentName") == DOCUMENT and source.get("page") in pages
            for source in sources[:5]
        )
        fact = any(fact in digits(answer) for fact in item["facts"])
        disclaimed = any(token in answer for token in DISCLAIMER)
        top = sources[0] if sources else {}
        rows.append(
            {
                "id": item["id"],
                "question": item["question"],
                "httpStatus": status,
                "intent": data.get("intent"),
                "document": DOCUMENT,
                "expectedPages": pages,
                "documentHit": doc_hit,
                "pageHit": page_hit,
                "factMatch": fact,
                "disclaimed": disclaimed,
                "evidenceSupport": fact and doc_hit and page_hit and not disclaimed,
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
        print(
            item["id"],
            data.get("intent"),
            "doc",
            doc_hit,
            "page",
            page_hit,
            "fact",
            fact,
            "rank1",
            top.get("documentName"),
            top.get("page"),
            flush=True,
        )
    report = {
        "endpoint": ASK,
        "threshold": 0.4,
        "topK": 5,
        "scope": "five table-only questions on the 1790 census file, separate from the Vermont dev question",
        "n": len(rows),
        "documentHit": sum(1 for row in rows if row["documentHit"]),
        "pageHit": sum(1 for row in rows if row["pageHit"]),
        "factMatch": sum(1 for row in rows if row["factMatch"]),
        "evidenceSupport": sum(1 for row in rows if row["evidenceSupport"]),
        "questions": rows,
    }
    stamp(report, {"split": "dev"})
    RESULTS.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(
        f"n={report['n']} doc={report['documentHit']} page={report['pageHit']} "
        f"fact={report['factMatch']} evidence={report['evidenceSupport']}"
    )


if __name__ == "__main__":
    main()
