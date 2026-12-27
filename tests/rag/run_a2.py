"""Run the A2 RAG faithfulness scorecard against the live /api/rag/ask endpoint."""

import json
import time
import urllib.request
from pathlib import Path
import sys
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from rag_score import judge, rates
from result_meta import stamp

ROOT = Path(__file__).resolve().parent
QUESTIONS = ROOT / "a2-questions.json"
RESULTS = ROOT / "a2-results.json"


def ask(endpoint, question):
    body = json.dumps({"question": question}, ensure_ascii=False).encode("utf-8")
    request = urllib.request.Request(
        endpoint,
        data=body,
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    started = time.perf_counter()
    with urllib.request.urlopen(request, timeout=180) as response:
        payload = json.loads(response.read().decode("utf-8"))
        status = response.status
    elapsed_ms = round((time.perf_counter() - started) * 1000)
    return status, payload, elapsed_ms


def above_sources(sources):
    return [source for source in sources if source.get("aboveThreshold") is True]


def supported(item, document_name, answer, sources, top_k):
    return judge(item, document_name, answer, sources, top_k)


def main():
    spec = json.loads(QUESTIONS.read_text(encoding="utf-8"))
    records = []
    for item in spec["questions"]:
        status, payload, elapsed_ms = ask(spec["endpoint"], item["question"])
        data = payload.get("data") or {}
        sources = data.get("sources") or []
        answer = data.get("answer")
        retrieval = data.get("retrieval") or {}
        judged = supported(item, spec["documentName"], answer, sources, retrieval.get("topK") or 5)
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
                "documentHit": judged["documentHit"],
                "pageHit": judged["pageHit"],
                "recallAt5": judged["recallAt5"],
                "answerFact": judged["answerFact"],
                "answerHasEvidence": judged["answerHasEvidence"],
                "uniqueMarkerOnly": judged["uniqueMarkerOnly"],
                "answer": answer,
                "returnedCount": retrieval.get("returnedCount"),
                "topK": retrieval.get("topK"),
                "threshold": retrieval.get("threshold"),
                "aboveThreshold": [
                    {
                        "documentId": source.get("documentId"),
                        "documentName": source.get("documentName"),
                        "page": source.get("page"),
                        "similarity": source.get("similarity"),
                        "content": source.get("content"),
                    }
                    for source in above_sources(sources)
                ],
                "topSimilarity": sources[0].get("similarity") if sources else None,
                "topDocumentName": sources[0].get("documentName") if sources else None,
                "topPage": sources[0].get("page") if sources else None,
                "elapsedMs": elapsed_ms,
                "error": data.get("error"),
            }
        )
        print(
            f"{item['id']} success={ok} returned={retrieval.get('returnedCount')} "
            f"sim={records[-1]['topSimilarity']} page={records[-1]['topPage']}"
        )
    correct = sum(1 for record in records if record["success"])
    report = {
        "endpoint": spec["endpoint"],
        "documentName": spec["documentName"],
        "total": len(records),
        "correct": correct,
        "faithfulness": correct / len(records) if records else 0,
        "passRule": "document, page, evidence phrase, and answer fact; a unique marker alone does not pass",
        "rates": rates(records),
        "records": records,
    }
    stamp(report, spec)
    RESULTS.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"correct {correct}/{len(records)}")
    if correct != len(records):
        raise SystemExit(1)


if __name__ == "__main__":
    main()
