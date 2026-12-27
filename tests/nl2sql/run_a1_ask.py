"""Score the dev A1 questions through /api/ask. Does not call /api/nl2sql."""

import json
import time
import urllib.request
import uuid
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

ROOT = Path(__file__).resolve().parent
QUESTIONS = ROOT / "a1-questions.json"
RESULTS = ROOT / "a1-ask-results.json"
ASK = "http://localhost:8080/api/ask"


def cell_text(value):
    if value is None:
        return ""
    return str(value).strip()


def numbers_in(rows):
    found = []
    for row in rows:
        for value in row.values():
            text = cell_text(value).replace(",", "")
            try:
                found.append(float(text))
            except ValueError:
                continue
    return found


def strings_in(rows):
    values = []
    for row in rows:
        for value in row.values():
            text = cell_text(value)
            if text:
                values.append(text)
    return values


def rows_match(kind, expected, rows):
    if kind in ("count", "field"):
        target = float(expected["value"])
        return any(abs(number - target) < 1e-9 for number in numbers_in(rows))
    if kind == "filter":
        blob = "\n".join(strings_in(rows))
        return all(item in blob for item in expected["contains"])
    if kind == "sort":
        ordered = expected["ordered"]
        return strings_in(rows)[: len(ordered)] == ordered
    raise ValueError(f"unknown kind: {kind}")


def answer_match(kind, expected, answer):
    text = answer or ""
    if kind in ("count", "field"):
        return str(expected["value"]) in text.replace(",", "")
    if kind == "filter":
        return all(item in text for item in expected["contains"])
    if kind == "sort":
        return all(item in text for item in expected["ordered"])
    return False


def sql_payload(data):
    for tool in data.get("toolResults") or []:
        if tool.get("toolName") == "sql":
            return tool.get("data") or {}
    result = data.get("result")
    if isinstance(result, dict) and "rows" in result:
        return result
    return {}


def post(question):
    body = json.dumps(
        {"question": question, "sessionId": "a1-ask-" + uuid.uuid4().hex},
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
        sql = sql_payload(data)
        rows = sql.get("rows") or []
        answer = data.get("answer") or ""
        row_ok = status == 200 and payload.get("success") is True and rows_match(
            item["kind"], item["expected"], rows
        )
        text_ok = answer_match(item["kind"], item["expected"], answer)
        tools = [tool.get("toolName") for tool in (data.get("toolResults") or [])]
        records.append(
            {
                "id": item["id"],
                "kind": item["kind"],
                "question": item["question"],
                "expected": item["expected"],
                "httpStatus": status,
                "success": row_ok and text_ok,
                "tools": tools,
                "actualSql": sql.get("sql"),
                "actualRows": rows,
                "answer": answer,
                "clarification": data.get("clarification"),
                "rowMatch": row_ok,
                "answerMatch": text_ok,
                "error": sql.get("error") or (None if payload.get("success") else payload.get("message")),
                "elapsedMs": elapsed_ms,
            }
        )
        print(f"{item['id']} row={row_ok} answer={text_ok} elapsedMs={elapsed_ms}", flush=True)
    row_correct = sum(1 for record in records if record["rowMatch"])
    answer_correct = sum(1 for record in records if record["answerMatch"])
    report = stamp(
        {
            "endpoint": ASK,
            "sourceQuestions": "tests/nl2sql/a1-questions.json",
            "total": len(records),
            "rowCorrect": row_correct,
            "answerCorrect": answer_correct,
            "records": records,
        },
        spec,
    )
    RESULTS.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"rows {row_correct}/{len(records)} answers {answer_correct}/{len(records)}")
    if row_correct != len(records) or answer_correct != len(records):
        raise SystemExit(1)


if __name__ == "__main__":
    main()
