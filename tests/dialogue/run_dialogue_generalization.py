"""Score multi-turn dialogue scripts through /api/ask."""

import json
import time
import uuid
import urllib.request
from datetime import datetime
from pathlib import Path
from zoneinfo import ZoneInfo
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

ROOT = Path(__file__).resolve().parent
QUESTIONS = ROOT / "dialogue-generalization-questions.json"
RESULTS = ROOT / "dialogue-generalization-results.json"
ASK = "http://localhost:8080/api/ask"


def post(body):
    data = json.dumps(body, ensure_ascii=False).encode("utf-8")
    request = urllib.request.Request(
        ASK, data=data, headers={"Content-Type": "application/json"}, method="POST"
    )
    started = time.perf_counter()
    with urllib.request.urlopen(request, timeout=180) as response:
        payload = json.loads(response.read().decode("utf-8"))
        status = response.status
    return status, payload, round((time.perf_counter() - started) * 1000)


def data_of(payload):
    return payload.get("data") or {}


def clarification_of(payload):
    clarification = data_of(payload).get("clarification") or {}
    if clarification.get("clarificationQuestion"):
        return clarification
    return None


def rows_of(payload):
    data = data_of(payload)
    rows = []
    result = data.get("result") or {}
    if isinstance(result, dict) and isinstance(result.get("rows"), list):
        rows.extend(result["rows"])
    for tool in data.get("toolResults") or []:
        inner = tool.get("data") or {}
        if isinstance(inner, dict) and isinstance(inner.get("rows"), list):
            rows.extend(inner["rows"])
    return rows


def numbers_of(payload):
    found = []
    for row in rows_of(payload):
        for value in row.values():
            try:
                found.append(float(str(value).replace(",", "")))
            except (TypeError, ValueError):
                pass
    return found


def blob_of(payload):
    data = data_of(payload)
    parts = [str(data.get("answer") or ""), str(data.get("question") or "")]
    for row in rows_of(payload):
        parts.append(json.dumps(row, ensure_ascii=False))
    result = data.get("result") or {}
    if isinstance(result, dict):
        parts.append(str(result.get("answer") or ""))
        for source in result.get("sources") or []:
            if source.get("aboveThreshold"):
                parts.append(str(source.get("content") or ""))
    for tool in data.get("toolResults") or []:
        inner = tool.get("data") or {}
        if isinstance(inner, dict):
            parts.append(str(inner.get("answer") or ""))
            for source in inner.get("sources") or []:
                if source.get("aboveThreshold"):
                    parts.append(str(source.get("content") or ""))
    return "\n".join(parts)


def saved_question(payload):
    turns = data_of(payload).get("turns") or []
    if not turns:
        return ""
    return str((turns[-1] or {}).get("resolvedQuestion") or "")


def questions_saved(payload):
    turns = data_of(payload).get("turns") or []
    return bool(turns) and all(str((turn or {}).get("resolvedQuestion") or "").strip() for turn in turns)


def matches_value(payload, target):
    tolerance = 0.02 if abs(target) < 100 else 0.01
    return any(abs(number - target) < tolerance for number in numbers_of(payload))


def run_turn(item, session_id, year):
    status, payload, elapsed = post({"question": item["question"], "sessionId": session_id})
    data = data_of(payload)
    clarification = clarification_of(payload)
    blob = blob_of(payload)
    resolved = saved_question(payload)
    shown = str(data.get("question") or "")
    expect = item["expect"]
    ok = status == 200 and payload.get("success") is True and clarification is None and questions_saved(payload)
    if expect == "value":
        ok = ok and matches_value(payload, float(item["value"]))
    elif expect == "contains":
        ok = ok and all(part in blob for part in item.get("contains") or [])
    elif expect == "zero":
        numbers = numbers_of(payload)
        ok = ok and (not numbers or all(abs(number) < 0.01 for number in numbers))
        ok = ok and str(year) in resolved
    elif expect == "new-session":
        forbidden = item.get("forbidden") or []
        ok = ok and data.get("turns") and len(data.get("turns")) == 1
        ok = ok and all(part not in shown and part not in resolved for part in forbidden)
        ok = ok and "他" in resolved
    else:
        ok = False
    for part in item.get("resolvedContains") or []:
        ok = ok and part in resolved
    for part in item.get("resolvedExcludes") or []:
        ok = ok and part not in resolved
    return {
        "id": item["id"],
        "expect": expect,
        "success": ok,
        "http": status,
        "elapsedMs": elapsed,
        "question": shown,
        "resolvedQuestion": resolved,
        "answer": data.get("answer"),
        "clarification": clarification,
        "turns": data.get("turns"),
        "rows": rows_of(payload)[:3],
    }


def main():
    spec = json.loads(QUESTIONS.read_text(encoding="utf-8"))
    year = datetime.now(ZoneInfo("Asia/Shanghai")).year
    records = []
    passed = 0
    total = 0
    for script in spec["scripts"]:
        session_id = script["id"].lower() + "-" + uuid.uuid4().hex[:8]
        for item in script["turns"]:
            used = session_id
            if item["expect"] == "new-session":
                used = script["id"].lower() + "-new-" + uuid.uuid4().hex[:8]
            record = run_turn(item, used, year)
            record["script"] = script["id"]
            record["sessionId"] = used
            records.append(record)
            total += 1
            if record["success"]:
                passed += 1
            print(f"{record['id']} success={record['success']} elapsedMs={record['elapsedMs']}", flush=True)
    report = {
        "endpoint": ASK,
        "sourceQuestions": "tests/dialogue/dialogue-generalization-questions.json",
        "scripts": len(spec["scripts"]),
        "passed": passed,
        "total": total,
        "turnAccuracy": round(passed / total, 3) if total else 0,
        "records": records,
    }
    stamp(report, spec)
    RESULTS.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"passed {passed}/{total} accuracy={report['turnAccuracy']}")


if __name__ == "__main__":
    main()
