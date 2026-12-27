"""Score clarification generalization through /api/ask."""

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
QUESTIONS = ROOT / "clarification-generalization-questions.json"
RESULTS = ROOT / "clarification-generalization-results.json"
ASK = "http://localhost:8080/api/ask"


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


def post(body):
    data = json.dumps(body, ensure_ascii=False).encode("utf-8")
    headers = {"Content-Type": "application/json"}
    token = api_token()
    if token:
        headers["Authorization"] = "Bearer " + token
    request = urllib.request.Request(
        ASK, data=data, headers=headers, method="POST"
    )
    started = time.perf_counter()
    with urllib.request.urlopen(request, timeout=180) as response:
        payload = json.loads(response.read().decode("utf-8"))
        status = response.status
    return status, payload, round((time.perf_counter() - started) * 1000)


def clarification_of(payload):
    data = payload.get("data") or {}
    clarification = data.get("clarification") or {}
    if clarification.get("clarificationQuestion"):
        return clarification
    return None


def sql_payload(payload):
    data = payload.get("data") or {}
    for tool in data.get("toolResults") or []:
        if tool.get("toolName") == "sql":
            return tool.get("data") or {}
    result = data.get("result")
    if isinstance(result, dict) and "rows" in result:
        return result
    return {}


def values_of(payload):
    rows = sql_payload(payload).get("rows") or []
    numbers = []
    texts = []
    for row in rows:
        for value in row.values():
            if value is None:
                continue
            text = str(value).strip()
            texts.append(text)
            try:
                numbers.append(float(text.replace(",", "")))
            except ValueError:
                pass
    return numbers, "\n".join(texts)


def matches(expected, payload, growth):
    if not expected:
        return False
    numbers, blob = values_of(payload)
    if expected.get("growth"):
        return any(abs(number - growth) < 0.005 or abs(number - growth * 100) < 0.2 for number in numbers)
    if "value" in expected:
        target = float(expected["value"])
        tolerance = 0.02 if abs(target) < 10 else 0.01
        return any(abs(number - target) < tolerance for number in numbers)
    return all(item in blob for item in expected.get("contains", []))


def run_flow(item, growth):
    session_id = "cg-" + uuid.uuid4().hex
    original = None
    clarification_question = None
    steps = []
    ok = True
    for turn in item["turns"]:
        body = {"question": turn["question"], "sessionId": session_id}
        if original:
            body["originalQuestion"] = original
            body["clarificationQuestion"] = clarification_question
        status, payload, elapsed = post(body)
        clarification = clarification_of(payload)
        answer = (payload.get("data") or {}).get("answer") or ""
        expect = turn["expect"]
        if expect == "clarify":
            missing = (clarification or {}).get("missing") or []
            step_ok = status == 200 and clarification is not None and all(name in missing for name in turn.get("missing") or [])
            if clarification:
                original = clarification.get("originalQuestion") or original
                clarification_question = clarification.get("clarificationQuestion")
        elif expect == "stop":
            step_ok = status == 200 and clarification is not None and "不再查询" in (clarification.get("clarificationQuestion") or answer)
            sql = sql_payload(payload)
            step_ok = step_ok and not sql.get("rows")
        else:
            step_ok = status == 200 and clarification is None and matches(turn.get("expected"), payload, growth)
        steps.append({
            "expect": expect,
            "ok": step_ok,
            "missing": (clarification or {}).get("missing"),
            "answer": answer,
            "rows": (sql_payload(payload).get("rows") or [])[:3],
            "sql": sql_payload(payload).get("sql"),
            "elapsedMs": elapsed,
        })
        print(f"{item['id']} {expect} ok={step_ok}", flush=True)
        if not step_ok:
            ok = False
            break
    return {
        "id": item["id"],
        "kind": item["kind"],
        "success": ok,
        "steps": steps,
    }


def main():
    spec = json.loads(QUESTIONS.read_text(encoding="utf-8"))
    growth = float(spec["growth"])
    flows = [run_flow(item, growth) for item in spec["flows"]]
    complete = []
    for item in spec["complete"]:
        status, payload, elapsed = post({
            "question": item["question"],
            "sessionId": "cg-" + uuid.uuid4().hex,
        })
        asked = clarification_of(payload) is not None
        matched = not asked and matches(item["expected"], payload, growth)
        complete.append({
            "id": item["id"],
            "question": item["question"],
            "clarified": asked,
            "resultMatch": matched,
            "success": status == 200 and not asked,
            "rows": (sql_payload(payload).get("rows") or [])[:3],
            "elapsedMs": elapsed,
        })
        print(f"{item['id']} clarified={asked} result={matched}", flush=True)

    first_clarify = [item for item in flows if item["steps"] and item["steps"][0]["expect"] == "clarify"]
    true_positive = sum(1 for item in first_clarify if item["steps"][0]["ok"])
    false_positive = sum(1 for item in complete if item["clarified"])
    precision_den = true_positive + false_positive
    answered = []
    for item in flows:
        if item["steps"] and item["steps"][-1]["expect"] == "answer":
            answered.append(item["steps"][-1]["ok"] and item["success"])
    report = {
        "endpoint": ASK,
        "sourceQuestions": "tests/clarify/clarification-generalization-questions.json",
        "flows": len(flows),
        "flowSuccess": sum(1 for item in flows if item["success"]),
        "incomplete": len(first_clarify),
        "truePositive": true_positive,
        "complete": len(complete),
        "falsePositive": false_positive,
        "precision": round(true_positive / precision_den, 3) if precision_den else 0,
        "falseClarificationRate": round(false_positive / len(complete), 3) if complete else 0,
        "answered": len(answered),
        "answeredCorrect": sum(1 for item in answered if item),
        "afterSupplementAccuracy": round(sum(1 for item in answered if item) / len(answered), 3) if answered else 0,
        "records": flows,
        "completeRecords": complete,
    }
    stamp(report, spec)
    RESULTS.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(
        f"precision={report['precision']} falseClarification={report['falseClarificationRate']} "
        f"after={report['answeredCorrect']}/{report['answered']} flows={report['flowSuccess']}/{report['flows']}"
    )


if __name__ == "__main__":
    main()
