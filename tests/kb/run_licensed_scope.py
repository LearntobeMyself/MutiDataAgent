"""Five explicit-scope questions against the licensed documents.

Each question also mentions a fact that lives in a different file. Only the
question text and documentNames are sent to /api/rag/ask. A pass means every
returned source is the named file and the answer does not repeat the other
file's distinctive fact. Threshold and Top-K stay at the server defaults.
"""

import json
import time
import urllib.request
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

ROOT = Path(__file__).resolve().parent
RESULTS = ROOT / "licensed-scope-results.json"
ASK = "http://localhost:8080/api/rag/ask"

ITEMS = [
    {
        "id": "RK-SC-01",
        "document": "lunyu.pdf",
        "question": "《论语》里学过的东西按时复习是什么心情？独立宣言列举了哪些不能剥夺的权利？",
        "forbidden": ["unalienable", "pursuit of happiness", "life, liberty"],
    },
    {
        "id": "RK-SC-02",
        "document": "jing-ye-si.png",
        "question": "静夜思里低头在想什么？春晓里夜来是什么声音？",
        "forbidden": ["风雨", "wind and rain", "chun-xiao"],
    },
    {
        "id": "RK-SC-03",
        "document": "declaration-of-independence.docx",
        "question": "Which ingested documents contain the phrase that all men are created equal?",
        "forbidden": ["gettysburg", "four score", "葛底斯堡"],
    },
    {
        "id": "RK-SC-04",
        "document": "us-constitution.pdf",
        "question": "What was the 1790 United States population in the census table, and what year is on the Constitution title?",
        "forbidden": ["3929214", "3,929,214", "census-1790"],
    },
    {
        "id": "RK-SC-05",
        "document": "census-1790-table.pdf",
        "question": "What was Vermont's total population in 1790, and how much money had Della saved in The Gift of the Magi?",
        "forbidden": ["1.87", "eighty-seven", "gift-of-the-magi"],
    },
]


def ask(question, document):
    body = json.dumps(
        {"question": question, "documentNames": [document]},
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


def main():
    rows = []
    for item in ITEMS:
        status, payload, elapsed_ms = ask(item["question"], item["document"])
        data = payload.get("data") or {}
        answer = data.get("answer") or ""
        sources = data.get("sources") or []
        names = [source.get("documentName") for source in sources]
        outside = sorted({name for name in names if name and name != item["document"]})
        folded = answer.lower()
        leaked = [token for token in item["forbidden"] if token.lower() in folded]
        kept = not outside and not leaked
        rows.append(
            {
                "id": item["id"],
                "document": item["document"],
                "question": item["question"],
                "httpStatus": status,
                "success": payload.get("success"),
                "refusalReason": data.get("refusalReason"),
                "sourcesInScope": not outside,
                "answerInScope": not leaked,
                "kept": kept,
                "outsideDocuments": outside,
                "leaked": leaked,
                "answer": answer[:500],
                "sources": [
                    {
                        "chunkId": source.get("chunkId"),
                        "documentName": source.get("documentName"),
                        "page": source.get("page"),
                        "similarity": source.get("similarity"),
                    }
                    for source in sources[:5]
                ],
                "askMs": elapsed_ms,
            }
        )
        print(item["id"], "kept", kept, "outside", outside, "leaked", leaked, flush=True)
    report = {
        "endpoint": ASK,
        "threshold": 0.4,
        "topK": 5,
        "scope": "five explicit document scopes; the other file's fact must stay out",
        "kept": sum(row["kept"] for row in rows),
        "total": len(rows),
        "questions": rows,
    }
    stamp(report, {"split": "dev"})
    RESULTS.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"kept {report['kept']}/{report['total']}")


if __name__ == "__main__":
    main()
