"""Ask five cross-lingual questions about the licensed documents.

The scorer keeps the expected file, page, and fact tokens. Only the question
text is sent to /api/ask. Threshold and Top-K stay at the server defaults.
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
RESULTS = ROOT / "licensed-cross-lingual-results.json"
ASK = "http://localhost:8080/api/ask"
DISCLAIMER = ("常识", "而非文档依据", "不属于本次文档检索", "无法回答", "无法根据文档")
ITEMS = [
    {
        "id": "RK-XL-01",
        "question": "根据已入库的文档《麦琪的礼物》，Della 攒下的钱是多少？",
        "document": "gift-of-the-magi.pdf",
        "pages": [1],
        "facts": ["1.87", "eighty-seven", "87美分", "八十七美分"],
    },
    {
        "id": "RK-XL-02",
        "question": "根据已入库的葛底斯堡演说文档，先辈是在多少年以前建立这个新国家的？",
        "document": "gettysburg-address-scan.pdf",
        "pages": [2, 3],
        "facts": ["four score", "87", "八十七"],
    },
    {
        "id": "RK-XL-03",
        "question": "In the ingested poem Jing Ye Si, what does the poet think of when he lowers his head?",
        "document": "jing-ye-si.png",
        "pages": [1],
        "facts": ["故乡", "hometown", "homeland"],
    },
    {
        "id": "RK-XL-04",
        "question": "In the ingested poem Chun Xiao, what sound came during the night?",
        "document": "chun-xiao.jpg",
        "pages": [1],
        "facts": ["风雨", "wind and rain", "wind-and-rain"],
    },
    {
        "id": "RK-XL-05",
        "question": "In the ingested Analects, what feeling comes from reviewing what one has learned?",
        "document": "lunyu.pdf",
        "pages": [1],
        "facts": ["說", "说", "悅", "悦", "pleasant", "delight", "joy", "pleasure"],
    },
]


def ask(question):
    body = json.dumps(
        {"question": question, "sessionId": "rk-xl-" + uuid.uuid4().hex},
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


def fact_hit(answer, facts):
    folded = (answer or "").replace(",", "").replace(" ", "").lower()
    for fact in facts:
        token = fact.replace(" ", "").lower()
        if token and token in folded:
            return True
    return False


def main():
    rows = []
    for item in ITEMS:
        status, payload, elapsed_ms = ask(item["question"])
        data = payload.get("data") or {}
        result = data.get("result") if isinstance(data.get("result"), dict) else {}
        sources = result.get("sources") or []
        answer = data.get("answer") or ""
        name = item["document"]
        pages = item["pages"]
        doc_hit = any(source.get("documentName") == name for source in sources[:5])
        page_hit = any(
            source.get("documentName") == name and source.get("page") in pages
            for source in sources[:5]
        )
        fact = fact_hit(answer, item["facts"])
        disclaimed = any(token in answer for token in DISCLAIMER)
        top = sources[0] if sources else {}
        rows.append(
            {
                "id": item["id"],
                "question": item["question"],
                "httpStatus": status,
                "intent": data.get("intent"),
                "document": name,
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
            flush=True,
        )
    report = {
        "endpoint": ASK,
        "threshold": 0.4,
        "topK": 5,
        "scope": "five cross-lingual questions on licensed documents, not the frozen 30",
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
