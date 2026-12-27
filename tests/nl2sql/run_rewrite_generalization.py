"""Score rewrite-generalization questions through /api/ask.

Linking requires every required table and no forbidden table.
Execution also requires the result. One run. Does not change the lexicon.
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
QUESTIONS = ROOT / "rewrite-generalization-questions.json"
RESULTS = ROOT / "rewrite-generalization-results.json"
ASK = "http://localhost:8080/api/ask"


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
    if "value" in expected:
        target = float(expected["value"])
        return any(abs(number - target) < 0.01 for number in numbers_in(rows))
    blob = "\n".join(strings_in(rows))
    return all(item in blob for item in expected.get("contains", []))


def sql_payload(data):
    for tool in data.get("toolResults") or []:
        if tool.get("toolName") == "sql":
            return tool.get("data") or {}
    result = data.get("result")
    if isinstance(result, dict) and ("sql" in result or "rows" in result):
        return result
    return {}


def rewrite_of(payload):
    for source in (payload, payload.get("trace") or {}):
        steps = source.get("steps") if isinstance(source, dict) else None
        if steps is None and isinstance(source, dict):
            steps = (source.get("trace") or {}).get("steps")
        for step in steps or []:
            if step.get("name") == "Question Rewrite":
                return step.get("details") or {}
    return {}


def post(question):
    body = json.dumps(
        {"question": question, "sessionId": "rg-" + uuid.uuid4().hex},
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


def link_ok(item, tables):
    found = set(tables or [])
    required = set(item["requiredTables"])
    forbidden = set(item.get("forbiddenTables") or [])
    return required <= found and found.isdisjoint(forbidden)


def main():
    spec = json.loads(QUESTIONS.read_text(encoding="utf-8"))
    records = []
    for item in spec["questions"]:
        status, payload, elapsed = post(item["question"])
        data = payload.get("data") or {}
        sql = sql_payload(data)
        tables = sql.get("linkedTables") or []
        rows = sql.get("rows") or []
        rewrite = rewrite_of(sql) or rewrite_of(data)
        linked = link_ok(item, tables)
        matched = result_matches(item["expected"], rows)
        executed = status == 200 and payload.get("success") is True and sql.get("error") in (None, "") and linked and matched
        records.append(
            {
                "id": item["id"],
                "kind": item["kind"],
                "question": item["question"],
                "rewritten": rewrite.get("rewritten"),
                "replacements": rewrite.get("replacements"),
                "success": executed,
                "linkMatch": linked,
                "resultMatch": matched,
                "linkedTables": tables,
                "actualSql": sql.get("sql"),
                "actualRows": rows[:3],
                "answer": data.get("answer"),
                "clarification": data.get("clarification"),
                "error": sql.get("error") or (None if payload.get("success") else payload.get("message")),
                "elapsedMs": elapsed,
            }
        )
        print(
            f"{item['id']} exec={executed} link={linked} result={matched} elapsedMs={elapsed}",
            flush=True,
        )
    total = len(records)
    linked_count = sum(1 for record in records if record["linkMatch"])
    executed_count = sum(1 for record in records if record["success"])
    kind_counts = {}
    for item in spec["questions"]:
        kind_counts[item["kind"]] = kind_counts.get(item["kind"], 0) + 1
    report = {
        "endpoint": ASK,
        "sourceQuestions": "tests/nl2sql/rewrite-generalization-questions.json",
        "runsKept": 1,
        "kindCounts": kind_counts,
        "linked": linked_count,
        "executed": executed_count,
        "total": total,
        "linkAccuracy": round(linked_count / total, 3) if total else 0,
        "executionAccuracy": round(executed_count / total, 3) if total else 0,
        "linkFailures": [record["id"] for record in records if not record["linkMatch"]],
        "executionFailures": [record["id"] for record in records if not record["success"]],
        "records": records,
    }
    stamp(report, spec)
    RESULTS.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(
        f"linked {linked_count}/{total} executed {executed_count}/{total}"
    )


if __name__ == "__main__":
    main()
