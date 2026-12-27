"""Run the B2 complex NL2SQL scorecard against the live /api/nl2sql endpoint."""

import json
import re
import time
import urllib.request
from pathlib import Path
import sys
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

ROOT = Path(__file__).resolve().parent
QUESTIONS = ROOT / "b2-questions.json"
RESULTS = ROOT / "b2-results.json"
TABLE_REF = re.compile(r"\b(?:FROM|JOIN)\s+`?([A-Za-z_][A-Za-z0-9_]*)`?", re.IGNORECASE)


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


def result_matches(expected, rows):
    if "value" in expected:
        target = float(expected["value"])
        return any(abs(number - target) < 0.01 for number in numbers_in(rows))
    blob = "\n".join(strings_in(rows))
    return all(item in blob for item in expected.get("contains", []))


def sql_tables(sql):
    return {name.lower() for name in TABLE_REF.findall(sql or "")}


def path_ok(item, sql):
    found = sql_tables(sql)
    required = {name.lower() for name in item["requiredTables"]}
    forbidden = {name.lower() for name in item.get("forbiddenTables", [])}
    upper = (sql or "").upper()
    keywords = all(keyword.upper() in upper for keyword in item.get("sqlMust", []))
    return required <= found and found.isdisjoint(forbidden) and keywords


def ask(endpoint, question):
    body = json.dumps({"question": question}, ensure_ascii=False).encode("utf-8")
    request = urllib.request.Request(
        endpoint,
        data=body,
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    started = time.perf_counter()
    with urllib.request.urlopen(request, timeout=120) as response:
        payload = json.loads(response.read().decode("utf-8"))
        status = response.status
    elapsed_ms = round((time.perf_counter() - started) * 1000)
    return status, payload, elapsed_ms


def main():
    spec = json.loads(QUESTIONS.read_text(encoding="utf-8"))
    records = []
    for item in spec["questions"]:
        status, payload, elapsed_ms = ask(spec["endpoint"], item["question"])
        data = payload.get("data") or {}
        rows = data.get("rows") or []
        sql = data.get("sql") or ""
        matched = result_matches(item["expected"], rows)
        linked = path_ok(item, sql)
        ok = status == 200 and payload.get("success") is True and matched and linked
        records.append(
            {
                "id": item["id"],
                "kind": item["kind"],
                "question": item["question"],
                "requiredTables": item["requiredTables"],
                "expected": item["expected"],
                "httpStatus": status,
                "success": ok,
                "resultMatch": matched,
                "pathMatch": linked,
                "actualSql": sql,
                "actualTables": sorted(sql_tables(sql)),
                "linkedTables": data.get("linkedTables"),
                "actualRows": rows[:8],
                "rowCount": data.get("rowCount"),
                "error": data.get("error") or (None if payload.get("success") else payload.get("message")),
                "elapsedMs": elapsed_ms,
            }
        )
        print(f"{item['id']} success={ok} result={matched} path={linked} elapsedMs={elapsed_ms}")
    correct = sum(1 for record in records if record["success"])
    report = {
        "endpoint": spec["endpoint"],
        "total": len(records),
        "correct": correct,
        "accuracy": round(correct / len(records), 3) if records else 0,
        "records": records,
    }
    stamp(report, spec)
    RESULTS.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"correct {correct}/{len(records)}")
    if correct / len(records) < 0.9:
        raise SystemExit(1)


if __name__ == "__main__":
    main()
