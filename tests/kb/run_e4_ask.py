"""Score the dev E4 questions through /api/ask. Does not ingest documents or call /api/rag/ask."""

import json
import time
import urllib.request
import uuid
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

ROOT = Path(__file__).resolve().parent
QUESTIONS = ROOT / "e4-questions.json"
RESULTS = ROOT / "e4-ask-results.json"
ASK = "http://localhost:8080/api/ask"


def normalize(text):
    return " ".join((text or "").replace("*", " ").split()).lower()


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
        {"question": question, "sessionId": "e4-ask-" + uuid.uuid4().hex},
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
    by_file = {item["file"]: item for item in spec["documents"]}
    records = []
    for item in spec["questions"]:
        status, payload, elapsed_ms = post(item["question"])
        data = payload.get("data") or {}
        rag = rag_payload(data)
        sources = rag.get("sources") or []
        hits = [
            source
            for source in above_sources(sources)
            if source.get("documentName") == item["file"] and source.get("page") == item["expectedPage"]
        ]
        evidence_hit = any(normalize(item["evidence"]) in normalize(source.get("content")) for source in hits)
        answer = data.get("answer") or ""
        answer_hit = any(normalize(fact) in normalize(answer) for fact in item["answerFacts"])
        ok = status == 200 and payload.get("success") is True and evidence_hit and answer_hit
        retrieval = rag.get("retrieval") or {}
        records.append(
            {
                "id": item["id"],
                "file": item["file"],
                "type": by_file[item["file"]]["type"],
                "question": item["question"],
                "expectedPage": item["expectedPage"],
                "expectedEvidence": item["evidence"],
                "httpStatus": status,
                "success": ok,
                "evidenceHit": evidence_hit,
                "answerHit": answer_hit,
                "tools": [tool.get("toolName") for tool in (data.get("toolResults") or [])],
                "answer": answer,
                "returnedCount": retrieval.get("returnedCount"),
                "topK": retrieval.get("topK"),
                "threshold": retrieval.get("threshold"),
                "aboveThreshold": [
                    {
                        "documentName": source.get("documentName"),
                        "page": source.get("page"),
                        "section": source.get("section"),
                        "similarity": source.get("similarity"),
                        "content": source.get("content"),
                    }
                    for source in above_sources(sources)
                ],
                "topDocumentName": sources[0].get("documentName") if sources else None,
                "topPage": sources[0].get("page") if sources else None,
                "topSimilarity": sources[0].get("similarity") if sources else None,
                "clarification": data.get("clarification"),
                "error": rag.get("error") or data.get("error") or (None if payload.get("success") else payload.get("message")),
                "elapsedMs": elapsed_ms,
            }
        )
        print(
            f"{item['id']} success={ok} evidence={evidence_hit} answer={answer_hit} "
            f"top={records[-1]['topDocumentName']} p{records[-1]['topPage']} elapsedMs={elapsed_ms}",
            flush=True,
        )
    correct = sum(1 for record in records if record["success"])
    files_hit = sorted({record["file"] for record in records if record["success"]})
    report = stamp(
        {
            "endpoint": ASK,
            "sourceQuestions": "tests/kb/e4-questions.json",
            "questionCount": len(records),
            "correct": correct,
            "accuracy": correct / len(records) if records else 0,
            "filesWithACorrectQuestion": files_hit,
            "note": "Uses documents already stored. This run does not upload files.",
            "records": records,
        },
        spec,
    )
    RESULTS.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"correct {correct}/{len(records)}")
    if correct != len(records):
        raise SystemExit(1)


if __name__ == "__main__":
    main()
