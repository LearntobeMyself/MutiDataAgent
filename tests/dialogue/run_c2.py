"""Run the six-turn dialogue script against the live ask API."""

import json
import re
import time
import urllib.request
import uuid
from pathlib import Path
import sys
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

ROOT = Path(__file__).resolve().parent
SCRIPT = ROOT / "c2-script.json"
RESULTS = ROOT / "c2-results.json"


def post(url, body):
    data = json.dumps(body, ensure_ascii=False).encode("utf-8")
    request = urllib.request.Request(
        url, data=data, headers={"Content-Type": "application/json"}, method="POST"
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


def blob_of(payload):
    parts = [str(data_of(payload).get("answer") or ""), str(data_of(payload).get("question") or "")]
    for row in rows_of(payload):
        parts.append(json.dumps(row, ensure_ascii=False))
    result = data_of(payload).get("result") or {}
    if isinstance(result, dict):
        parts.append(str(result.get("answer") or ""))
        for source in result.get("sources") or []:
            if source.get("aboveThreshold"):
                parts.append(str(source.get("content") or ""))
    for tool in data_of(payload).get("toolResults") or []:
        inner = tool.get("data") or {}
        if isinstance(inner, dict):
            for source in inner.get("sources") or []:
                if source.get("aboveThreshold"):
                    parts.append(str(source.get("content") or ""))
    return "\n".join(parts)


def numbers_of(payload):
    found = []
    for row in rows_of(payload):
        for value in row.values():
            try:
                found.append(float(str(value).replace(",", "")))
            except (TypeError, ValueError):
                pass
    return found


def has_count(payload, target):
    if any(abs(number - target) < 0.01 for number in numbers_of(payload)):
        return True
    return re.search(rf"(?<!\d){int(target)}(?!\d)", str(data_of(payload).get("answer") or "")) is not None


def main():
    spec = json.loads(SCRIPT.read_text(encoding="utf-8"))
    session_id = spec["sessionId"] + "-" + uuid.uuid4().hex[:8]
    customer = spec["customer"]
    pending = None
    records = []
    passed = 0
    for item in spec["turns"]:
        body = {"question": item["question"], "sessionId": session_id}
        if pending is not None:
            body["originalQuestion"] = pending["originalQuestion"]
            body["clarificationQuestion"] = pending["clarificationQuestion"]
        status, payload, elapsed = post(spec["ask"], body)
        data = data_of(payload)
        clarification = clarification_of(payload)
        blob = blob_of(payload)
        turns = data.get("turns") or []
        kind = item["expect"]
        ok = status == 200 and payload.get("success") is True
        if kind == "clarify-time":
            missing = (clarification or {}).get("missing") or []
            ok = ok and clarification is not None and "时间" in missing and not data.get("toolResults")
        elif kind == "customer":
            ok = ok and clarification is None and customer in blob
            ok = ok and any(customer in str((turn or {}).get("referent") or "") for turn in turns)
        elif kind == "count":
            ok = ok and clarification is None and customer in str(data.get("question") or "")
            ok = ok and has_count(payload, spec["invoiceCount"])
        elif kind == "count-2024":
            ok = ok and clarification is None and customer in str(data.get("question") or "")
            ok = ok and "2024" in str(data.get("question") or "")
            ok = ok and has_count(payload, spec["invoiceCount2024"])
            ok = ok and not any(abs(number - spec["invoiceCount"]) < 0.01 for number in numbers_of(payload))
        elif kind == "document":
            ok = ok and clarification is None and "V5.0" in blob
        elif kind == "both":
            answer = str(data.get("answer") or "")
            ok = ok and clarification is None and customer in str(data.get("question") or "")
            ok = ok and "V5.0" in answer and re.search(r"(?<!\d)2(?!\d)", answer) is not None
            ok = ok and len(turns) >= 6
            ok = ok and any((turn or {}).get("sqlSummary") for turn in turns)
            ok = ok and any((turn or {}).get("documentSummary") for turn in turns)
        else:
            ok = False
        if ok:
            passed += 1
        pending = clarification
        records.append({
            "id": item["id"],
            "expect": kind,
            "success": ok,
            "http": status,
            "elapsedMs": elapsed,
            "request": body,
            "question": data.get("question"),
            "answer": data.get("answer"),
            "intent": data.get("intent"),
            "clarification": clarification,
            "turns": turns,
            "toolResults": data.get("toolResults"),
            "result": data.get("result"),
            "route": data.get("route"),
        })
        print(f"{item['id']} success={ok} intent={data.get('intent')} elapsedMs={elapsed}")
    report = {
        "passed": passed,
        "total": len(spec["turns"]),
        "sessionId": session_id,
        "customer": customer,
        "records": records,
    }
    stamp(report, spec)
    RESULTS.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"passed {passed}/{len(spec['turns'])}")
    if passed != len(spec["turns"]):
        raise SystemExit(1)


if __name__ == "__main__":
    main()
