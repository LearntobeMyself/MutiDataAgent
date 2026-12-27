"""Ask the live API questions whose expected phrases are copied from source files.

The request body contains only the question, session id, and request id.
"""

import json
import os
import re
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

import fitz

ROOT = Path(__file__).resolve().parents[2]
CASES = ROOT / "tests" / "manual" / "source-grounded-fix-check.json"
OUT = ROOT / "tests" / "manual" / "source-grounded-fix-check-results.json"
API = os.environ.get("ASK_URL", "http://127.0.0.1:8080/api/ask")


def compact(text):
    return re.sub(r"\s+", " ", text or "").strip()


def source_text(path):
    doc = fitz.open(path)
    return "\n".join(page.get_text("text") for page in doc)


def check_sources(cases):
    for case in cases:
        path = ROOT / case["sourceFile"]
        text = compact(source_text(path))
        span = compact(case.get("sourceSpan") or "")
        if span and span not in text:
            raise SystemExit(f"{case['id']} source span is not in {case['sourceFile']}: {span}")
        for absent in case.get("sourceAbsent") or []:
            if absent in text or absent.lower() in text.lower():
                raise SystemExit(f"{case['id']} expected {absent!r} to be absent from {case['sourceFile']}")


def load_token():
    env = ROOT / ".env"
    if not env.exists():
        return ""
    for line in env.read_text(encoding="utf-8").splitlines():
        if line.startswith("API_TOKEN="):
            return line.split("=", 1)[1].strip().strip('"').strip("'")
    return ""


def post(question, token, case_id):
    body = json.dumps(
        {
            "question": question,
            "sessionId": f"sg-{case_id}",
            "requestId": f"sg-{case_id}-{int(time.time())}",
        },
        ensure_ascii=False,
    ).encode("utf-8")
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    request = urllib.request.Request(API, data=body, headers=headers)
    with urllib.request.urlopen(request, timeout=180) as response:
        return json.loads(response.read().decode("utf-8"))


def answer_of(payload):
    data = payload.get("data") or {}
    return data.get("answer") or ""


def intent_of(payload):
    data = payload.get("data") or {}
    return data.get("intent") or ""


def refusal_of(payload):
    data = payload.get("data") or {}
    result = data.get("result") or {}
    if isinstance(result, dict) and result.get("refusalReason"):
        return result.get("refusalReason")
    for tool in data.get("toolResults") or []:
        inner = tool.get("data") or tool.get("result") or {}
        if isinstance(inner, dict) and inner.get("refusalReason"):
            return inner.get("refusalReason")
    return ""


def judge(case, payload):
    answer = answer_of(payload)
    misses = []
    for piece in case.get("include") or []:
        if piece not in answer:
            misses.append(f"missing {piece}")
    options = case.get("includeAny") or []
    if options and not any(piece in answer for piece in options):
        misses.append("missing any of " + " / ".join(options))
    for piece in case.get("exclude") or []:
        if piece in answer:
            misses.append(f"unexpected {piece}")
    expected_intent = case.get("intent")
    if expected_intent and intent_of(payload) != expected_intent:
        misses.append(f"intent {intent_of(payload)} != {expected_intent}")
    expected_refusal = case.get("refusalReason")
    if expected_refusal and refusal_of(payload) != expected_refusal:
        misses.append(f"refusal {refusal_of(payload)!r} != {expected_refusal}")
    return misses


def main():
    sys.stdout.reconfigure(encoding="utf-8")
    cases_path = Path(sys.argv[1]) if len(sys.argv) > 1 else CASES
    if not cases_path.is_absolute():
        cases_path = ROOT / cases_path
    cases = json.loads(cases_path.read_text(encoding="utf-8"))["cases"]
    check_sources(cases)
    out = cases_path.with_name(cases_path.stem + "-results.json")
    token = load_token()
    rows = []
    passed = 0
    for case in cases:
        started = time.time()
        try:
            payload = post(case["question"], token, case["id"])
            error = ""
        except urllib.error.HTTPError as ex:
            payload = {"http": ex.code, "body": ex.read().decode("utf-8", "replace")[:2000]}
            error = f"HTTP {ex.code}"
        except Exception as ex:
            payload = {}
            error = str(ex)
        misses = [error] if error else judge(case, payload)
        ok = not misses
        passed += int(ok)
        answer = answer_of(payload)
        row = {
            "id": case["id"],
            "pass": ok,
            "misses": misses,
            "intent": intent_of(payload),
            "success": payload.get("success"),
            "refusalReason": refusal_of(payload),
            "answer": answer[:500],
            "elapsedMs": int((time.time() - started) * 1000),
        }
        rows.append(row)
        print(f"{case['id']} {'PASS' if ok else 'FAIL'} {row['intent']} {row['elapsedMs']}ms {misses}")
        if not ok:
            print(answer[:300].replace("\n", " "))
    out.write_text(json.dumps({"passed": passed, "total": len(cases), "rows": rows}, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"SCORE {passed}/{len(cases)}")
    return 0 if passed == len(cases) else 1


if __name__ == "__main__":
    raise SystemExit(main())
