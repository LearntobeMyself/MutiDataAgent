"""Score the dev clarification set through /api/ask. Does not call /api/nl2sql."""

import json
import time
import urllib.request
import uuid
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

ROOT = Path(__file__).resolve().parent
QUESTIONS = ROOT / "c1-questions.json"
RESULTS = ROOT / "c1-ask-results.json"
ASK = "http://localhost:8080/api/ask"


def post(body):
    data = json.dumps(body, ensure_ascii=False).encode("utf-8")
    request = urllib.request.Request(
        ASK, data=data, headers={"Content-Type": "application/json"}, method="POST"
    )
    started = time.perf_counter()
    with urllib.request.urlopen(request, timeout=180) as response:
        payload = json.loads(response.read().decode("utf-8"))
        status = response.status
    return status, payload, round((time.perf_counter() - started) * 1000)


def clarification_of(payload):
    data = payload.get("data") or {}
    clarification = data.get("clarification") or {}
    if clarification.get("clarificationQuestion"):
        return clarification
    return None


def sql_payload(payload):
    data = payload.get("data") or {}
    for tool in data.get("toolResults") or []:
        if tool.get("toolName") == "sql":
            return tool.get("data") or {}
    result = data.get("result")
    if isinstance(result, dict) and "rows" in result:
        return result
    return {}


def values_of(payload):
    rows = sql_payload(payload).get("rows") or []
    numbers = []
    texts = []
    for row in rows:
        for value in row.values():
            if value is None:
                continue
            text = str(value).strip()
            texts.append(text)
            try:
                numbers.append(float(text.replace(",", "")))
            except ValueError:
                pass
    return numbers, "\n".join(texts)


def matches(expected, payload, growth):
    numbers, blob = values_of(payload)
    if expected.get("growth"):
        return any(abs(number - growth) < 0.005 or abs(number - growth * 100) < 0.2 for number in numbers)
    if "value" in expected:
        target = float(expected["value"])
        tolerance = 0.02 if abs(target) < 10 else 0.01
        return any(abs(number - target) < tolerance for number in numbers)
    return all(item in blob for item in expected.get("contains", []))


def main():
    spec = json.loads(QUESTIONS.read_text(encoding="utf-8"))
    growth = float(spec["growth"])
    records = []
    for item in spec["incomplete"]:
        session_id = "c1-ask-" + uuid.uuid4().hex
        status, first, elapsed = post({"question": item["question"], "sessionId": session_id})
        clarification = clarification_of(first)
        missing = (clarification or {}).get("missing") or []
        asked = clarification is not None and all(name in missing for name in item["missing"])
        second_status, second, second_elapsed, matched = None, None, None, False
        if asked:
            second_status, second, second_elapsed = post({
                "question": item["supplement"],
                "originalQuestion": clarification["originalQuestion"],
                "clarificationQuestion": clarification["clarificationQuestion"],
                "sessionId": (first.get("data") or {}).get("sessionId") or session_id,
            })
            matched = clarification_of(second) is None and matches(item["expected"], second, growth)
        ok = status == 200 and asked and matched
        sql = sql_payload(second or {})
        records.append({
            "id": item["id"],
            "kind": "incomplete",
            "question": item["question"],
            "success": ok,
            "clarified": asked,
            "missing": missing,
            "afterSupplement": matched,
            "answerPreview": sql.get("rows"),
            "sql": sql.get("sql"),
            "answer": ((second or {}).get("data") or {}).get("answer"),
            "error": sql.get("error") or ((first.get("data") or {}).get("error")),
            "http": status,
            "secondHttp": second_status,
            "elapsedMs": elapsed + (second_elapsed or 0),
        })
        print(f"{item['id']} success={ok} clarified={asked} after={matched}", flush=True)
    for item in spec["complete"]:
        status, payload, elapsed = post({
            "question": item["question"],
            "sessionId": "c1-ask-" + uuid.uuid4().hex,
        })
        asked = clarification_of(payload) is not None
        matched = not asked and matches(item["expected"], payload, growth)
        ok = status == 200 and matched
        sql = sql_payload(payload)
        records.append({
            "id": item["id"],
            "kind": "complete",
            "question": item["question"],
            "success": ok,
            "clarified": asked,
            "resultMatch": matched,
            "sql": sql.get("sql"),
            "rows": sql.get("rows"),
            "answer": (payload.get("data") or {}).get("answer"),
            "error": sql.get("error"),
            "http": status,
            "elapsedMs": elapsed,
        })
        print(f"{item['id']} success={ok} clarified={asked}", flush=True)
    skipped = []
    for item in spec["notSqlSlots"]:
        status, payload, elapsed = post({
            "question": item["question"],
            "sessionId": "c1-ask-" + uuid.uuid4().hex,
        })
        asked = clarification_of(payload) is not None
        ok = status == 200 and not asked
        skipped.append({
            "id": item["id"],
            "success": ok,
            "clarified": asked,
            "answer": (payload.get("data") or {}).get("answer"),
            "http": status,
            "elapsedMs": elapsed,
        })
        print(f"{item['id']} not_clarified={ok}", flush=True)
    incomplete_hits = sum(1 for record in records if record["kind"] == "incomplete" and record["success"])
    complete_hits = sum(1 for record in records if record["kind"] == "complete" and record["success"])
    report = stamp(
        {
            "endpoint": ASK,
            "sourceQuestions": "tests/clarify/c1-questions.json",
            "incompleteCorrect": incomplete_hits,
            "incompleteTotal": len(spec["incomplete"]),
            "completeCorrect": complete_hits,
            "completeTotal": len(spec["complete"]),
            "documentNotClarified": sum(1 for item in skipped if item["success"]),
            "documentTotal": len(spec["notSqlSlots"]),
            "records": records,
            "notSqlSlots": skipped,
        },
        spec,
    )
    RESULTS.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(
        f"incomplete {incomplete_hits}/{len(spec['incomplete'])} "
        f"complete {complete_hits}/{len(spec['complete'])} "
        f"document {report['documentNotClarified']}/{len(spec['notSqlSlots'])}"
    )
    if incomplete_hits < len(spec["incomplete"]) or complete_hits < len(spec["complete"]) or any(not item["success"] for item in skipped):
        raise SystemExit(1)


if __name__ == "__main__":
    main()
