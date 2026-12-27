"""Regression for the Schema Linking recall gap. Ground truth comes from Chinook, not the prompt."""

import json
import urllib.request
from pathlib import Path
import sys
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

ROOT = Path(__file__).resolve().parent
QUESTIONS = ROOT / "d04-questions.json"
RESULTS = ROOT / "d04-results.json"


def post(url, body):
    data = json.dumps(body, ensure_ascii=False).encode("utf-8")
    request = urllib.request.Request(
        url, data=data, headers={"Content-Type": "application/json"}, method="POST"
    )
    with urllib.request.urlopen(request, timeout=90) as response:
        return response.status, json.loads(response.read().decode("utf-8"))


def numbers(rows):
    found = []
    for row in rows or []:
        for value in row.values():
            try:
                found.append(float(str(value).replace(",", "")))
            except (TypeError, ValueError):
                pass
    return found


def blob(rows):
    return json.dumps(rows or [], ensure_ascii=False)


def main():
    spec = json.loads(QUESTIONS.read_text(encoding="utf-8"))
    records = []
    passed = 0
    for item in spec["questions"]:
        status, payload = post(spec["endpoint"], {"question": item["question"]})
        data = payload.get("data") or {}
        rows = data.get("rows") or []
        tables = data.get("linkedTables") or []
        expect = item["expect"]
        ok = status == 200 and payload.get("success") is True and not data.get("error")
        if "value" in expect:
            ok = ok and any(abs(number - float(expect["value"])) < 0.01 for number in numbers(rows))
        if "contains" in expect:
            text = blob(rows)
            ok = ok and all(part in text for part in expect["contains"])
        ok = ok and all(table in tables for table in item["requiredTables"])
        ok = ok and all(table not in tables for table in item["forbiddenTables"])
        if ok:
            passed += 1
        records.append({
            "id": item["id"],
            "question": item["question"],
            "success": ok,
            "http": status,
            "sql": data.get("sql"),
            "rows": rows,
            "linkedTables": tables,
            "linkReasons": data.get("linkReasons"),
            "error": data.get("error"),
            "elapsedMs": data.get("executionTime"),
        })
        print(f"{item['id']} success={ok} tables={tables} error={data.get('error')}")
    report = {
        "endpoint": spec["endpoint"],
        "passed": passed,
        "total": len(spec["questions"]),
        "records": records,
    }
    stamp(report, spec)
    RESULTS.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"passed {passed}/{len(spec['questions'])}")
    if passed != len(spec["questions"]):
        raise SystemExit(1)


if __name__ == "__main__":
    main()
