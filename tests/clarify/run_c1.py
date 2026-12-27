"""Run the C1 clarification scorecard against the live APIs."""

import json
import time
import urllib.request
from pathlib import Path
import sys
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

ROOT = Path(__file__).resolve().parent
QUESTIONS = ROOT / "c1-questions.json"
RESULTS = ROOT / "c1-results.json"


def post(url, body):
    data = json.dumps(body, ensure_ascii=False).encode("utf-8")
    request = urllib.request.Request(
        url, data=data, headers={"Content-Type": "application/json"}, method="POST"
    )
    started = time.perf_counter()
    with urllib.request.urlopen(request, timeout=120) as response:
        payload = json.loads(response.read().decode("utf-8"))
        status = response.status
    return status, payload, round((time.perf_counter() - started) * 1000)


def clarification_of(payload):
    data = payload.get("data") or {}
    clarification = data.get("clarification") or {}
    if clarification.get("clarificationQuestion"):
        return clarification
    return None


def values_of(payload):
    rows = (payload.get("data") or {}).get("rows") or []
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
    numbers, blob = values_of(payload)
    if expected.get("growth"):
        return any(abs(number - growth) < 0.005 or abs(number - growth * 100) < 0.2 for number in numbers)
    if "value" in expected:
        target = float(expected["value"])
        tolerance = 0.02 if abs(target) < 10 else 0.01
        return any(abs(number - target) < tolerance for number in numbers)
    return all(item in blob for item in expected.get("contains", []))


def main():
    spec = json.loads(QUESTIONS.read_text(encoding="utf-8"))
    growth = float(spec["growth"])
    records = []
    for item in spec["incomplete"]:
        status, first, elapsed = post(spec["nl2sql"], {"question": item["question"]})
        clarification = clarification_of(first)
        missing = (clarification or {}).get("missing") or []
        asked = clarification is not None and all(name in missing for name in item["missing"])
        second_status, second, second_elapsed, matched = None, None, None, False
        if asked:
            second_status, second, second_elapsed = post(spec["nl2sql"], {
                "question": item["supplement"],
                "originalQuestion": clarification["originalQuestion"],
                "clarificationQuestion": clarification["clarificationQuestion"],
            })
            matched = clarification_of(second) is None and matches(item["expected"], second, growth)
        ok = status == 200 and asked and matched
        records.append({
            "id": item["id"],
            "kind": "incomplete",
            "question": item["question"],
            "success": ok,
            "clarified": asked,
            "missing": missing,
            "afterSupplement": matched,
            "answerPreview": ((second or {}).get("data") or {}).get("rows"),
            "sql": ((second or {}).get("data") or {}).get("sql"),
            "error": ((second or first).get("data") or {}).get("error"),
            "elapsedMs": elapsed + (second_elapsed or 0),
        })
        print(f"{item['id']} success={ok} clarified={asked} after={matched}")
    for item in spec["complete"]:
        status, payload, elapsed = post(spec["nl2sql"], {"question": item["question"]})
        asked = clarification_of(payload) is not None
        matched = not asked and matches(item["expected"], payload, growth)
        ok = status == 200 and matched
        records.append({
            "id": item["id"],
            "kind": "complete",
            "question": item["question"],
            "success": ok,
            "clarified": asked,
            "resultMatch": matched,
            "sql": (payload.get("data") or {}).get("sql"),
            "rows": (payload.get("data") or {}).get("rows"),
            "error": (payload.get("data") or {}).get("error"),
            "elapsedMs": elapsed,
        })
        print(f"{item['id']} success={ok} clarified={asked}")
    skipped = []
    for item in spec["notSqlSlots"]:
        url = spec["ask"] if item["endpoint"] == "ask" else spec["nl2sql"]
        status, payload, elapsed = post(url, {"question": item["question"]})
        asked = clarification_of(payload) is not None
        ok = status == 200 and not asked
        skipped.append({"id": item["id"], "success": ok, "clarified": asked, "elapsedMs": elapsed})
        print(f"{item['id']} not_clarified={ok}")
    incomplete_hits = sum(1 for record in records if record["kind"] == "incomplete" and record["success"])
    complete_hits = sum(1 for record in records if record["kind"] == "complete" and record["success"])
    report = {
        "incompleteCorrect": incomplete_hits,
        "incompleteTotal": len(spec["incomplete"]),
        "completeCorrect": complete_hits,
        "completeTotal": len(spec["complete"]),
        "documentNotClarified": sum(1 for item in skipped if item["success"]),
        "records": records,
        "notSqlSlots": skipped,
    }
    stamp(report, spec)
    RESULTS.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"incomplete {incomplete_hits}/{len(spec['incomplete'])} complete {complete_hits}/{len(spec['complete'])}")
    if incomplete_hits < len(spec["incomplete"]) or complete_hits < len(spec["complete"]) or any(not item["success"] for item in skipped):
        raise SystemExit(1)


if __name__ == "__main__":
    main()
