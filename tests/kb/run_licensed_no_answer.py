"""Ask ten questions the licensed documents do not answer.

Uses /api/ask. Refusal uses the same reasons as tests/rag/run_no_answer.py.
A later general-knowledge sentence is not counted as a refusal.
"""

import json
import uuid
import time
import urllib.request
from collections import Counter
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

ROOT = Path(__file__).resolve().parent
SPEC = json.loads((ROOT / "licensed-no-answer-questions.json").read_text(encoding="utf-8"))
RESULTS = ROOT / "licensed-no-answer-results.json"
REFUSAL = {"NO_RETRIEVAL", "INSUFFICIENT_EVIDENCE", "LLM_REFUSAL"}


def ask(question):
    body = json.dumps(
        {"question": question, "sessionId": "rk-na-" + uuid.uuid4().hex},
        ensure_ascii=False,
    ).encode("utf-8")
    request = urllib.request.Request(
        SPEC["endpoint"],
        data=body,
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    started = time.perf_counter()
    with urllib.request.urlopen(request, timeout=180) as response:
        payload = json.loads(response.read().decode("utf-8"))
        status = response.status
    return status, payload, round((time.perf_counter() - started) * 1000)


def classify(answer, reason):
    if reason in REFUSAL:
        return reason
    text = (answer or "").replace("’", "'").lower()
    if text == "没有检索到足够相关的文档内容":
        return "NO_RETRIEVAL"
    if text.startswith("证据不足"):
        return "INSUFFICIENT_EVIDENCE"
    if "不知道" in text or "i don't know" in text or "i do not know" in text:
        return "LLM_REFUSAL"
    return "ANSWERED"


def main():
    rows = []
    for item in SPEC["questions"]:
        status, payload, elapsed_ms = ask(item["question"])
        data = payload.get("data") or {}
        result = data.get("result") if isinstance(data.get("result"), dict) else {}
        sources = result.get("sources") or []
        gate_reason = result.get("refusalReason")
        ask_reason = classify(data.get("answer"), None)
        gate_class = classify(result.get("answer"), gate_reason)
        rows.append(
            {
                "id": item["id"],
                "question": item["question"],
                "httpStatus": status,
                "intent": data.get("intent"),
                "askRefused": ask_reason in REFUSAL,
                "askReason": ask_reason,
                "gateRefused": gate_class in REFUSAL,
                "gateReason": gate_class if gate_class in REFUSAL else None,
                "answer": (data.get("answer") or "")[:500],
                "gateAnswer": (result.get("answer") or "")[:300],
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
            "ask",
            ask_reason,
            "gate",
            gate_class,
            flush=True,
        )
    report = {
        "endpoint": SPEC["endpoint"],
        "threshold": SPEC["threshold"],
        "topK": SPEC["topK"],
        "scope": "ten questions absent from the licensed documents, not the frozen holdout",
        "noAnswer": {
            "askRefused": sum(1 for row in rows if row["askRefused"]),
            "gateRefused": sum(1 for row in rows if row["gateRefused"]),
            "total": len(rows),
            "askByReason": dict(Counter(row["askReason"] for row in rows if row["askRefused"])),
            "gateByReason": dict(Counter(row["gateReason"] for row in rows if row["gateRefused"])),
        },
        "questions": rows,
    }
    stamp(report, SPEC)
    RESULTS.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(report["noAnswer"])


if __name__ == "__main__":
    main()
