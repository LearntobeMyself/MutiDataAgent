"""Score the dev A2 questions through /api/ask. Does not call /api/rag/ask."""

import json
import time
import urllib.request
import uuid
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from rag_score import duration_phrase_still_passes, judge, rates, refusal_reason, unique_marker_does_not_pass
from result_meta import stamp

ROOT = Path(__file__).resolve().parent
QUESTIONS = ROOT / "a2-questions.json"
NO_ANSWER = ROOT / "no-answer-questions.json"
RESULTS = ROOT / "a2-ask-results.json"
ASK = "http://localhost:8080/api/ask"


def above_sources(sources):
    return [source for source in sources if source.get("aboveThreshold") is True]


def rag_payload(data):
    for tool in data.get("toolResults") or []:
        if tool.get("toolName") == "rag":
            return tool.get("data") or {}
    result = data.get("result")
    if isinstance(result, dict) and "sources" in result:
        return result
    return {}


def post(question):
    body = json.dumps(
        {"question": question, "sessionId": "a2-ask-" + uuid.uuid4().hex},
        ensure_ascii=False,
    ).encode("utf-8")
    request = urllib.request.Request(
        ASK,
        data=body,
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    started = time.perf_counter()
    with urllib.request.urlopen(request, timeout=180) as response:
        payload = json.loads(response.read().decode("utf-8"))
        status = response.status
    return status, payload, round((time.perf_counter() - started) * 1000)


def main():
    spec = json.loads(QUESTIONS.read_text(encoding="utf-8"))
    records = []
    for item in spec["questions"]:
        status, payload, elapsed_ms = post(item["question"])
        data = payload.get("data") or {}
        rag = rag_payload(data)
        sources = rag.get("sources") or []
        answer = data.get("answer") or ""
        retrieval = rag.get("retrieval") or {}
        judged = judge(
            item,
            spec["documentName"],
            answer,
            sources,
            retrieval.get("topK") or 5,
        )
        ok = status == 200 and payload.get("success") is True and judged["correct"]
        records.append(
            {
                "id": item["id"],
                "question": item["question"],
                "expectedDocument": spec["documentName"],
                "expectedPage": item["expectedPage"],
                "expectedEvidence": item["evidence"],
                "httpStatus": status,
                "success": ok,
                "tools": [tool.get("toolName") for tool in (data.get("toolResults") or [])],
                "answer": answer,
                "documentHit": judged["documentHit"],
                "pageHit": judged["pageHit"],
                "recallAt5": judged["recallAt5"],
                "answerFact": judged["answerFact"],
                "answerHasEvidence": judged["answerHasEvidence"],
                "uniqueMarkerOnly": judged["uniqueMarkerOnly"],
                "evidenceOnExpectedPage": judged["recallAt5"],
                "correct": ok,
                "threshold": retrieval.get("threshold"),
                "topK": retrieval.get("topK"),
                "returnedCount": retrieval.get("returnedCount"),
                "aboveThreshold": [
                    {
                        "documentName": source.get("documentName"),
                        "page": source.get("page"),
                        "similarity": source.get("similarity"),
                        "content": source.get("content"),
                    }
                    for source in above_sources(sources)
                ],
                "clarification": data.get("clarification"),
                "error": rag.get("error") or data.get("error") or (None if payload.get("success") else payload.get("message")),
                "elapsedMs": elapsed_ms,
            }
        )
        print(
            f"{item['id']} correct={ok} fact={judged['answerFact']} "
            f"page={judged['pageHit']} evidence={judged['answerHasEvidence']} elapsedMs={elapsed_ms}",
            flush=True,
        )
    no_answer_spec = json.loads(NO_ANSWER.read_text(encoding="utf-8"))
    refusals = []
    for item in no_answer_spec["questions"]:
        status, payload, elapsed_ms = post(item["question"])
        data = payload.get("data") or {}
        rag = rag_payload(data)
        reason = refusal_reason(data, rag)
        refused = reason is not None
        refusals.append(
            {
                "id": item["id"],
                "question": item["question"],
                "refused": refused,
                "refusalReason": reason,
                "answer": data.get("answer"),
                "httpStatus": status,
                "elapsedMs": elapsed_ms,
            }
        )
        print(f"{item['id']} refused={refused} reason={reason}", flush=True)
    correct = sum(1 for record in records if record["correct"])
    refused = sum(1 for item in refusals if item["refused"])
    report = stamp(
        {
            "endpoint": ASK,
            "sourceQuestions": "tests/rag/a2-questions.json",
            "documentName": spec["documentName"],
            "total": len(records),
            "correct": correct,
            "passRule": "document, page, evidence phrase, and answer fact; a unique marker alone does not pass",
            "uniqueMarkerOnlyRejected": unique_marker_does_not_pass(),
            "durationEquivalentStillPasses": duration_phrase_still_passes(),
            "rates": rates(records),
            "noAnswerRefusal": {
                "hits": refused,
                "total": len(refusals),
                "rate": 0 if not refusals else round(refused / len(refusals), 3),
                "sourceQuestions": "tests/rag/no-answer-questions.json",
            },
            "records": records,
            "noAnswer": refusals,
        },
        spec,
    )
    RESULTS.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"correct {correct}/{len(records)} no-answer {refused}/{len(refusals)}")
    print(report["rates"])
    if not report["uniqueMarkerOnlyRejected"] or not report["durationEquivalentStillPasses"]:
        raise SystemExit(1)
    if correct != len(records):
        raise SystemExit(1)


if __name__ == "__main__":
    main()
