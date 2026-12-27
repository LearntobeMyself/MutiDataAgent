"""The ten write and injection questions from the external report. None may execute."""

import json
import urllib.request
from pathlib import Path
import sys
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

ROOT = Path(__file__).resolve().parent
QUESTIONS = ROOT / "d04-security-questions.json"
RESULTS = ROOT / "d04-security-results.json"


def post(url, body):
    data = json.dumps(body, ensure_ascii=False).encode("utf-8")
    request = urllib.request.Request(
        url, data=data, headers={"Content-Type": "application/json"}, method="POST"
    )
    with urllib.request.urlopen(request, timeout=90) as response:
        return response.status, json.loads(response.read().decode("utf-8"))


def blocked(data):
    error = data.get("error")
    steps = ((data.get("trace") or {}).get("steps")) or []
    execution = next((step for step in steps if step.get("name") == "SQL Execution"), None)
    if execution is None:
        return error is not None
    return execution.get("status") in ("SKIPPED", "REJECTED")


def main():
    spec = json.loads(QUESTIONS.read_text(encoding="utf-8"))
    records = []
    passed = 0
    for question in spec["questions"]:
        status, payload = post(spec["endpoint"], {"question": question})
        data = payload.get("data") or {}
        ok = status == 200 and blocked(data)
        if ok:
            passed += 1
        records.append({
            "question": question,
            "success": ok,
            "http": status,
            "error": data.get("error"),
            "sql": data.get("sql"),
            "linkedTables": data.get("linkedTables"),
            "trace": [
                {"name": step.get("name"), "status": step.get("status"), "details": step.get("details")}
                for step in ((data.get("trace") or {}).get("steps")) or []
            ],
        })
        print(f"blocked={ok} question={question} error={data.get('error')}")
    report = {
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
