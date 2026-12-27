"""Execute the rewrite hold-out on the live NL2SQL API."""

import json
import time
import urllib.request
from pathlib import Path
import sys
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

ROOT = Path(__file__).resolve().parent
QUESTIONS = ROOT / "e1-holdout-questions.json"
RESULTS = ROOT / "e1-holdout-sql-results.json"
URL = "http://127.0.0.1:8080/api/nl2sql"


def post(body):
    data = json.dumps(body, ensure_ascii=False).encode("utf-8")
    request = urllib.request.Request(
        URL, data=data, headers={"Content-Type": "application/json"}, method="POST"
    )
    started = time.perf_counter()
    with urllib.request.urlopen(request, timeout=120) as response:
        payload = json.loads(response.read().decode("utf-8"))
        status = response.status
    return status, payload, round((time.perf_counter() - started) * 1000)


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


def main():
    spec = json.loads(QUESTIONS.read_text(encoding="utf-8"))
    records = []
    linked = 0
    executed = 0
    noisy_ok = 0
    noisy_total = 0
    unchanged_ok = 0
    unchanged_total = 0
    for item in spec["questions"]:
        status, payload, elapsed = post({"question": item["question"]})
        data = payload.get("data") or {}
        tables = data.get("linkedTables") or []
        rewrite = rewrite_of(data)
        expect_tables = item.get("expectTables") or []
        forbidden = item.get("forbiddenTables") or []
        link_ok = all(table in tables for table in expect_tables) and not any(
            table in tables for table in forbidden
        )
        expect_value = item.get("expectValue")
        value_ok = True
        if expect_value is not None:
            value_ok = any(abs(number - float(expect_value)) < 0.01 for number in numbers_of(data))
        ok = (
            status == 200
            and payload.get("success") is True
            and data.get("error") in (None, "")
            and link_ok
            and value_ok
        )
        if item.get("expectUnchanged"):
            unchanged_total += 1
            rewritten = rewrite.get("rewritten")
            replacements = rewrite.get("replacements") or []
            if rewritten == item["question"] and replacements == []:
                unchanged_ok += 1
        if item.get("kind") == "多表噪声":
            noisy_total += 1
            if ok:
                noisy_ok += 1
        if link_ok:
            linked += 1
        if ok:
            executed += 1
        records.append({
            "id": item["id"],
            "kind": item["kind"],
            "question": item["question"],
            "rewritten": rewrite.get("rewritten"),
            "replacements": rewrite.get("replacements"),
            "success": ok,
            "linked": link_ok,
            "expectTables": expect_tables,
            "linkedTables": tables,
            "expectValue": expect_value,
            "rows": data.get("rows"),
            "sql": data.get("sql"),
            "error": data.get("error"),
            "http": status,
            "elapsedMs": elapsed,
        })
        print(
            f"{item['id']} success={ok} linked={link_ok} tables={tables} "
            f"rows={data.get('rows')} elapsedMs={elapsed}"
        )
    summary = {
        "split": "holdout",
        "linked": linked,
        "executed": executed,
        "total": len(spec["questions"]),
        "noisyOk": noisy_ok,
        "noisyTotal": noisy_total,
        "unchangedOk": unchanged_ok,
        "unchangedTotal": unchanged_total,
        "records": records,
    }
    stamp(summary, spec)
    RESULTS.write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")
    print(
        f"linked {linked}/{len(spec['questions'])} executed {executed}/{len(spec['questions'])} "
        f"noisy {noisy_ok}/{noisy_total} unchanged {unchanged_ok}/{unchanged_total}"
    )
    if linked < 18 or noisy_ok != noisy_total or unchanged_ok != unchanged_total:
        raise SystemExit(1)


if __name__ == "__main__":
    main()
