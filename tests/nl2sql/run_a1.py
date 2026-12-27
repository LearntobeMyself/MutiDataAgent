"""Run the A1 NL2SQL scorecard against the live /api/nl2sql endpoint."""

import json
import time
import urllib.request
from pathlib import Path
import sys
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

ROOT = Path(__file__).resolve().parent
QUESTIONS = ROOT / "a1-questions.json"
RESULTS = ROOT / "a1-results.json"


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
                number = float(text)
            except ValueError:
                continue
            found.append(number)
    return found


def strings_in(rows):
    values = []
    for row in rows:
        for value in row.values():
            text = cell_text(value)
            if text:
                values.append(text)
    return values


def matches(kind, expected, rows):
    if kind == "count" or kind == "field":
        target = float(expected["value"])
        return any(abs(number - target) < 1e-9 for number in numbers_in(rows))
    if kind == "filter":
        blob = "\n".join(strings_in(rows))
        return all(item in blob for item in expected["contains"])
    if kind == "sort":
        ordered = expected["ordered"]
        values = strings_in(rows)
        return values[: len(ordered)] == ordered
    raise ValueError(f"unknown kind: {kind}")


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
        ok = status == 200 and payload.get("success") is True and matches(
            item["kind"], item["expected"], rows
        )
        records.append(
            {
                "id": item["id"],
                "kind": item["kind"],
                "question": item["question"],
                "expectedSqlSemantics": item["expectedSqlSemantics"],
                "expected": item["expected"],
                "httpStatus": status,
                "success": ok,
                "actualSql": data.get("sql"),
                "actualRows": rows,
                "rowCount": data.get("rowCount"),
                "error": data.get("error") or (None if payload.get("success") else payload.get("message")),
                "elapsedMs": elapsed_ms,
            }
        )
        print(f"{item['id']} success={ok} elapsedMs={elapsed_ms} sql={data.get('sql')}")
    correct = sum(1 for record in records if record["success"])
    report = {
        "endpoint": spec["endpoint"],
        "total": len(records),
        "correct": correct,
        "records": records,
    }
    stamp(report, spec)
    RESULTS.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"correct {correct}/{len(records)}")
    if correct != len(records):
        raise SystemExit(1)


if __name__ == "__main__":
    main()
