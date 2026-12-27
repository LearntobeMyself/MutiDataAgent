"""Run AdventureWorks end-to-end questions through /api/ask.

The request sets catalog=adventureworks. Scores table linking separately from
execution. Execution also requires quoted PostgreSQL schema and table names.
Keeps every run and does not change prompts, the lexicon, thresholds, or Top-K.
"""

import json
import os
import time
import urllib.request
import uuid
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

ROOT = Path(__file__).resolve().parent
QUESTIONS = ROOT / "adventureworks-exec-questions.json"
RESULTS = ROOT / "adventureworks-exec-results.json"
ASK = "http://localhost:8080/api/ask"
RUNS = 3
MAX_ROWS = 3
SCHEMAS = ["Sales", "Production", "Person", "HumanResources", "Purchasing"]


def cell_text(value):
    if value is None:
        return ""
    return str(value).strip()


def numbers_in(rows):
    found = []
    for row in rows or []:
        for value in row.values():
            text = cell_text(value).replace(",", "")
            try:
                found.append(float(text))
            except ValueError:
                continue
    return found


def strings_in(rows):
    values = []
    for row in rows or []:
        for value in row.values():
            text = cell_text(value)
            if text:
                values.append(text)
    return values


def result_matches(expected, rows):
    if len(rows or []) > MAX_ROWS:
        return False
    if "value" in expected:
        target = float(expected["value"])
        return any(abs(number - target) < 0.01 for number in numbers_in(rows))
    blob = "\n".join(strings_in(rows))
    return all(item in blob for item in expected.get("contains", []))


def quoted(table):
    schema, name = table.split(".", 1)
    return f'"{schema}"."{name}"'


def path_ok(item, sql):
    text = sql or ""
    required = all(quoted(table) in text for table in item["requiredTables"])
    forbidden = any(quoted(table) in text or table in text for table in item.get("forbiddenTables", []))
    return required and not forbidden


def names_of(tables):
    return {str(table).lower() for table in tables or []}


def link_ok(item, linked):
    found = names_of(linked)
    required = names_of(item["requiredTables"])
    forbidden = names_of(item.get("forbiddenTables", []))
    return required <= found and found.isdisjoint(forbidden)


def sql_payload(data):
    for tool in data.get("toolResults") or []:
        if tool.get("toolName") == "sql":
            return tool.get("data") or {}
    result = data.get("result")
    if isinstance(result, dict) and "rows" in result:
        return result
    return {}


def api_token():
    token = os.environ.get("API_TOKEN", "").strip()
    if token:
        return token
    env = ROOT.parents[1] / ".env"
    if not env.exists():
        return ""
    for line in env.read_text(encoding="utf-8").splitlines():
        if line.startswith("API_TOKEN="):
            return line.split("=", 1)[1].strip().strip('"').strip("'")
    return ""


def post(question):
    body = json.dumps(
        {
            "question": question,
            "sessionId": "awx-" + uuid.uuid4().hex,
            "catalog": "adventureworks",
        },
        ensure_ascii=False,
    ).encode("utf-8")
    headers = {"Content-Type": "application/json"}
    token = api_token()
    if token:
        headers["Authorization"] = "Bearer " + token
    request = urllib.request.Request(
        ASK,
        data=body,
        headers=headers,
        method="POST",
    )
    started = time.perf_counter()
    with urllib.request.urlopen(request, timeout=180) as response:
        payload = json.loads(response.read().decode("utf-8"))
        status = response.status
    return status, payload, round((time.perf_counter() - started) * 1000)


def check_coverage(spec):
    questions = spec["questions"]
    if len(questions) < 50:
        raise SystemExit(f"need at least 50 questions, found {len(questions)}")
    schemas = {schema for item in questions for schema in item.get("schemas", [])}
    missing = [name for name in SCHEMAS if name not in schemas]
    if missing:
        raise SystemExit("missing schema: " + ", ".join(missing))
    cross = sum(1 for item in questions if item["kind"] == "cross")
    if cross < 5:
        raise SystemExit(f"need at least 5 cross-schema questions, found {cross}")
    aggregate = sum(1 for item in questions if item["kind"] in ("group", "rank"))
    if aggregate < 3:
        raise SystemExit(f"need at least 3 aggregate or rank questions, found {aggregate}")
    nested = sum(1 for item in questions if item["kind"] in ("subquery", "cte"))
    if nested < 2:
        raise SystemExit(f"need at least 2 subquery or CTE questions, found {nested}")


def one_run(spec, run_index):
    records = []
    for item in spec["questions"]:
        status, payload, elapsed_ms = post(item["question"])
        data = payload.get("data") or {}
        sql_data = sql_payload(data)
        rows = sql_data.get("rows") or []
        sql = sql_data.get("sql") or ""
        linked = sql_data.get("linkedTables") or []
        matched = result_matches(item["expected"], rows)
        quoted_ok = path_ok(item, sql)
        linked_ok = link_ok(item, linked)
        executed = status == 200 and payload.get("success") is True and matched and quoted_ok
        records.append(
            {
                "id": item["id"],
                "kind": item["kind"],
                "question": item["question"],
                "success": executed,
                "resultMatch": matched,
                "quoteMatch": quoted_ok,
                "linkMatch": linked_ok,
                "linkedTables": linked,
                "actualSql": sql,
                "actualRows": rows,
                "answer": data.get("answer"),
                "error": sql_data.get("error") or (None if payload.get("success") else payload.get("message")),
                "elapsedMs": elapsed_ms,
            }
        )
        print(
            f"run {run_index} {item['id']} exec={executed} result={matched} quote={quoted_ok} link={linked_ok} elapsedMs={elapsed_ms}",
            flush=True,
        )
    executed_count = sum(1 for record in records if record["success"])
    linked_count = sum(1 for record in records if record["linkMatch"])
    total = len(records)
    return {
        "run": run_index,
        "executed": executed_count,
        "linked": linked_count,
        "total": total,
        "executionAccuracy": round(executed_count / total, 3) if total else 0,
        "tableAccuracy": round(linked_count / total, 3) if total else 0,
        "failures": [record["id"] for record in records if not record["success"]],
        "linkFailures": [record["id"] for record in records if not record["linkMatch"]],
        "records": records,
    }


def main():
    spec = json.loads(QUESTIONS.read_text(encoding="utf-8"))
    check_coverage(spec)
    runs = [one_run(spec, index) for index in range(1, RUNS + 1)]
    executed = [run["executed"] for run in runs]
    linked = [run["linked"] for run in runs]
    execution = [run["executionAccuracy"] for run in runs]
    tables = [run["tableAccuracy"] for run in runs]
    report = stamp(
        {
            "endpoint": ASK,
            "catalog": "adventureworks",
            "sourceQuestions": "tests/nl2sql/adventureworks-exec-questions.json",
            "runsKept": RUNS,
            "bestRunIsNotTheScore": True,
            "quoteCheck": 'required tables must appear as "Schema"."Table"',
            "executed": {"min": min(executed), "max": max(executed), "mean": round(sum(executed) / len(executed), 3)},
            "linked": {"min": min(linked), "max": max(linked), "mean": round(sum(linked) / len(linked), 3)},
            "executionAccuracy": {"min": min(execution), "max": max(execution), "mean": round(sum(execution) / len(execution), 3)},
            "tableAccuracy": {"min": min(tables), "max": max(tables), "mean": round(sum(tables) / len(tables), 3)},
            "runs": runs,
        },
        spec,
    )
    RESULTS.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(
        f"executed min={report['executed']['min']} mean={report['executed']['mean']} max={report['executed']['max']} "
        f"linked min={report['linked']['min']} of {runs[0]['total']}"
    )


if __name__ == "__main__":
    main()
