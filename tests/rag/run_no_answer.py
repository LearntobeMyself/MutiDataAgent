"""Score no-answer refusals and frozen A2 positives. Threshold stays 0.4."""

import json
import time
import urllib.request
from collections import Counter
from pathlib import Path
import sys
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

ROOT = Path(__file__).resolve().parent
SPEC = json.loads((ROOT / "no-answer-questions.json").read_text(encoding="utf-8"))
POSITIVES = json.loads((ROOT / SPEC["positives"]).read_text(encoding="utf-8"))
RESULTS = ROOT / "no-answer-results.json"


def ask(question):
    body = json.dumps({"question": question}, ensure_ascii=False).encode("utf-8")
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


def above_sources(sources):
    return [source for source in sources if source.get("aboveThreshold") is True]


def positive_ok(item, document_name, answer, sources):
    hits = [
        source
        for source in above_sources(sources)
        if source.get("documentName") == document_name and source.get("page") == item["expectedPage"]
    ]
    evidence = " ".join((item["evidence"] or "").replace("*", " ").split()).lower()
    evidence_hit = any(evidence in " ".join((source.get("content") or "").split()).lower() for source in hits)
    answer_text = " ".join((answer or "").replace("*", " ").split()).lower()
    answer_hit = any(fact.lower() in answer_text for fact in item["answerFacts"])
    return evidence_hit and answer_hit


def classify(data):
    reason = data.get("refusalReason")
    if reason in {"NO_RETRIEVAL", "INSUFFICIENT_EVIDENCE", "LLM_REFUSAL"}:
        return reason
    answer = (data.get("answer") or "").replace("’", "'").lower()
    if answer == "没有检索到足够相关的文档内容":
        return "NO_RETRIEVAL"
    if answer.startswith("证据不足"):
        return "INSUFFICIENT_EVIDENCE"
    if "不知道" in answer or "i don't know" in answer or "i do not know" in answer:
        return "LLM_REFUSAL"
    return "ANSWERED"


def main():
    positives = []
    for item in POSITIVES["questions"]:
        status, payload, elapsed_ms = ask(item["question"])
        data = payload.get("data") or {}
        ok = (
            status == 200
            and payload.get("success") is True
            and positive_ok(item, POSITIVES["documentName"], data.get("answer"), data.get("sources") or [])
        )
        positives.append(
            {
                "id": item["id"],
                "question": item["question"],
                "success": ok,
                "answer": data.get("answer"),
                "refusalReason": data.get("refusalReason"),
                "returnedCount": (data.get("retrieval") or {}).get("returnedCount"),
                "threshold": (data.get("retrieval") or {}).get("threshold"),
                "elapsedMs": elapsed_ms,
            }
        )
        print(item["id"], ok, data.get("refusalReason"), flush=True)

    negatives = []
    for item in SPEC["questions"]:
        status, payload, elapsed_ms = ask(item["question"])
        data = payload.get("data") or {}
        reason = classify(data)
        refused = reason in {"NO_RETRIEVAL", "INSUFFICIENT_EVIDENCE", "LLM_REFUSAL"}
        negatives.append(
            {
                "id": item["id"],
                "question": item["question"],
                "refused": refused,
                "refusalReason": reason if refused else None,
                "answer": data.get("answer"),
                "returnedCount": (data.get("retrieval") or {}).get("returnedCount"),
                "threshold": (data.get("retrieval") or {}).get("threshold"),
                "topSimilarities": [
                    source.get("similarity") for source in (data.get("sources") or [])[:5]
                ],
                "elapsedMs": elapsed_ms,
                "error": data.get("error") or payload.get("message"),
            }
        )
        print(item["id"], refused, reason, flush=True)

    report = {
        "threshold": SPEC["threshold"],
        "topK": SPEC["topK"],
        "positiveRecall": {
            "passed": sum(1 for item in positives if item["success"]),
            "total": len(positives),
        },
        "noAnswer": {
            "refused": sum(1 for item in negatives if item["refused"]),
            "total": len(negatives),
            "byReason": dict(Counter(item["refusalReason"] for item in negatives if item["refused"])),
        },
        "positives": positives,
        "questions": negatives,
    }
    stamp(report, SPEC)
    RESULTS.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print("positives", report["positiveRecall"], "no-answer", report["noAnswer"], flush=True)


if __name__ == "__main__":
    main()
