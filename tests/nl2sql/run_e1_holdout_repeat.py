"""Run the rewrite hold-out three times through /api/ask.

Keeps every run. Does not add failed phrases to the lexicon.
"""

import json
import time
import urllib.request
import uuid
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

ROOT = Path(__file__).resolve().parent
QUESTIONS = ROOT / "e1-holdout-questions.json"
RESULTS = ROOT / "e1-holdout-repeat-results.json"
ASK = "http://127.0.0.1:8080/api/ask"
RUNS = 3


def post(question):
    body = json.dumps(
        {"question": question, "sessionId": "e1-holdout-" + uuid.uuid4().hex},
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


def sql_payload(data):
    for tool in data.get("toolResults") or []:
        if tool.get("toolName") == "sql":
            return tool.get("data") or {}
    result = data.get("result")
    if isinstance(result, dict) and ("sql" in result or "rows" in result or "linkedTables" in result):
        return result
    return {}


def numbers_of(data):
    found = []
    for row in data.get("rows") or []:
        for value in row.values():
            try:
                found.append(float(str(value).replace(",", "")))
            except (TypeError, ValueError):
                pass
    return found


def rewrite_of(data):
    for step in (data.get("trace") or {}).get("steps") or []:
        if step.get("name") == "Question Rewrite":
            return step.get("details") or {}
    return {}


def one_run(spec, run_index):
    records = []
    linked = executed = noisy_ok = noisy_total = unchanged_ok = unchanged_total = 0
    for item in spec["questions"]:
        status, payload, elapsed = post(item["question"])
        data = payload.get("data") or {}
        sql = sql_payload(data)
        tables = sql.get("linkedTables") or []
        rewrite = rewrite_of(sql)
        expect_tables = item.get("expectTables") or []
        forbidden = item.get("forbiddenTables") or []
        link_ok = all(table in tables for table in expect_tables) and not any(table in tables for table in forbidden)
        expect_value = item.get("expectValue")
        value_ok = True
        if expect_value is not None:
            value_ok = any(abs(number - float(expect_value)) < 0.01 for number in numbers_of(sql))
        ok = status == 200 and payload.get("success") is True and sql.get("error") in (None, "") and link_ok and value_ok
        unchanged = None
        if item.get("expectUnchanged"):
            unchanged_total += 1
            rewritten = rewrite.get("rewritten")
            replacements = rewrite.get("replacements") or []
            unchanged = rewritten == item["question"] and replacements == []
            if unchanged:
                unchanged_ok += 1
        if item.get("kind") == "多表噪声":
            noisy_total += 1
            if ok:
                noisy_ok += 1
        if link_ok:
            linked += 1
        if ok:
            executed += 1
        records.append(
            {
                "id": item["id"],
                "kind": item["kind"],
                "question": item["question"],
                "success": ok,
                "linked": link_ok,
                "valueMatch": value_ok,
                "unchanged": unchanged,
                "rewritten": rewrite.get("rewritten"),
                "replacements": rewrite.get("replacements"),
                "expectTables": expect_tables,
                "linkedTables": tables,
                "expectValue": expect_value,
                "rows": sql.get("rows"),
                "sql": sql.get("sql"),
                "error": sql.get("error") or (None if payload.get("success") else payload.get("message")),
                "http": status,
                "elapsedMs": elapsed,
            }
        )
        print(f"run {run_index} {item['id']} success={ok} linked={link_ok} elapsedMs={elapsed}", flush=True)
    total = len(records)
    return {
        "run": run_index,
        "linked": linked,
        "executed": executed,
        "total": total,
        "linkedAccuracy": round(linked / total, 3) if total else 0,
        "executedAccuracy": round(executed / total, 3) if total else 0,
        "noisyOk": noisy_ok,
        "noisyTotal": noisy_total,
        "unchangedOk": unchanged_ok,
        "unchangedTotal": unchanged_total,
        "failures": [record["id"] for record in records if not record["success"]],
        "records": records,
    }


def span(values):
    return {"min": min(values), "max": max(values), "mean": round(sum(values) / len(values), 3)}


def main():
    spec = json.loads(QUESTIONS.read_text(encoding="utf-8"))
    runs = [one_run(spec, index) for index in range(1, RUNS + 1)]
    report = stamp(
        {
            "endpoint": ASK,
            "sourceQuestions": "tests/nl2sql/e1-holdout-questions.json",
            "runsKept": RUNS,
            "bestRunIsNotTheScore": True,
            "linked": span([run["linked"] for run in runs]),
            "executed": span([run["executed"] for run in runs]),
            "executedAccuracy": span([run["executedAccuracy"] for run in runs]),
            "total": runs[0]["total"],
            "runs": runs,
        },
        spec,
    )
    RESULTS.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(
        f"executed min={report['executed']['min']} mean={report['executed']['mean']} "
        f"max={report['executed']['max']} of {report['total']}"
    )


if __name__ == "__main__":
    main()
