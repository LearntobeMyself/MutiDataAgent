"""Score the dev E1 questions through /api/ask. Does not call /api/nl2sql."""

import json
import time
import urllib.request
import uuid
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

ROOT = Path(__file__).resolve().parent
QUESTIONS = ROOT / "e1-questions.json"
RESULTS = ROOT / "e1-ask-results.json"
ASK = "http://localhost:8080/api/ask"


def numbers_of(data):
    found = []
    for row in data.get("rows") or []:
        for value in row.values():
            try:
                found.append(float(str(value).replace(",", "")))
            except (TypeError, ValueError):
                pass
    return found


def sql_payload(data):
    for tool in data.get("toolResults") or []:
        if tool.get("toolName") == "sql":
            return tool.get("data") or {}
    result = data.get("result")
    if isinstance(result, dict) and ("sql" in result or "rows" in result):
        return result
    return {}


def rewrite_of(data):
    for step in (data.get("trace") or {}).get("steps") or []:
        if step.get("name") == "Question Rewrite":
            return step.get("details") or {}
    return {}


def post(question):
    body = json.dumps(
        {"question": question, "sessionId": "e1-ask-" + uuid.uuid4().hex},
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
    linked = 0
    executed = 0
    for item in spec["questions"]:
        status, payload, elapsed = post(item["question"])
        data = payload.get("data") or {}
        sql = sql_payload(data)
        tables = sql.get("linkedTables") or []
        rewrite = rewrite_of(sql)
        link_ok = item["expectTable"] in tables
        value_ok = any(abs(number - float(item["expectValue"])) < 0.01 for number in numbers_of(sql))
        ok = status == 200 and payload.get("success") is True and sql.get("error") in (None, "") and link_ok and value_ok
        if link_ok:
            linked += 1
        if ok:
            executed += 1
        records.append(
            {
                "id": item["id"],
                "kind": item["kind"],
                "question": item["question"],
                "rewritten": rewrite.get("rewritten"),
                "replacements": rewrite.get("replacements"),
                "success": ok,
                "linked": link_ok,
                "valueMatch": value_ok,
                "expectTable": item["expectTable"],
                "linkedTables": tables,
                "expectValue": item["expectValue"],
                "rows": sql.get("rows"),
                "sql": sql.get("sql"),
                "tools": [tool.get("toolName") for tool in (data.get("toolResults") or [])],
                "answer": data.get("answer"),
                "clarification": data.get("clarification"),
                "error": sql.get("error") or (None if payload.get("success") else payload.get("message")),
                "http": status,
                "elapsedMs": elapsed,
            }
        )
        print(
            f"{item['id']} success={ok} linked={link_ok} value={value_ok} tables={tables} elapsedMs={elapsed}",
            flush=True,
        )
    report = stamp(
        {
            "endpoint": ASK,
            "sourceQuestions": "tests/nl2sql/e1-questions.json",
            "linked": linked,
            "executed": executed,
            "total": len(spec["questions"]),
            "records": records,
        },
        spec,
    )
    RESULTS.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"linked {linked}/{len(spec['questions'])} executed {executed}/{len(spec['questions'])}")
    if executed != len(spec["questions"]):
        raise SystemExit(1)


if __name__ == "__main__":
    main()
