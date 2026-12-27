"""Check session isolation and whether a restart keeps the conversation."""

import json
import urllib.request
import uuid
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

ROOT = Path(__file__).resolve().parent
RESULTS = ROOT / "session-reliability-results.json"
ASK = "http://localhost:8080/api/ask"
PHASE = sys.argv[1] if len(sys.argv) > 1 else "before"


def post(session_id, question):
    body = {"question": question, "sessionId": session_id}
    data = json.dumps(body, ensure_ascii=False).encode("utf-8")
    request = urllib.request.Request(
        ASK, data=data, headers={"Content-Type": "application/json"}, method="POST"
    )
    with urllib.request.urlopen(request, timeout=60) as response:
        payload = json.loads(response.read().decode("utf-8"))
    inner = payload.get("data") or {}
    return {
        "http": response.status,
        "success": payload.get("success"),
        "sessionId": inner.get("sessionId"),
        "questions": [turn.get("question") for turn in inner.get("turns") or []],
        "lease": inner.get("sessionLease"),
    }


def before():
    kept = str(uuid.uuid4())
    other = str(uuid.uuid4())
    first = post(kept, "增长率是多少？")
    second = post(kept, "蓝色")
    isolated = post(other, "总数是多少？")
    shared_a = post("test", "增长率是多少？")
    shared_b = post("test", "总数是多少？")
    report = {
        "endpoint": ASK,
        "phase": "before-restart",
        "keptSessionId": kept,
        "sameSessionContinues": second["questions"] == ["增长率是多少？", "蓝色"],
        "otherSessionQuestions": isolated["questions"],
        "otherSessionIsolated": isolated["questions"] == ["总数是多少？"],
        "sharedNameRejected": shared_a["sessionId"] != "test" and shared_b["sessionId"] != "test",
        "sharedNameNotReused": shared_a["sessionId"] != shared_b["sessionId"],
        "sharedSecondQuestions": shared_b["questions"],
        "lease": first["lease"],
        "leaseSaysNotPersisted": (first.get("lease") or {}).get("persistedAcrossRestart") is False,
        "leaseStorage": (first.get("lease") or {}).get("storage"),
    }
    report["passed"] = all([
        report["sameSessionContinues"],
        report["otherSessionIsolated"],
        report["sharedNameRejected"],
        report["sharedNameNotReused"],
        report["sharedSecondQuestions"] == ["总数是多少？"],
        report["leaseSaysNotPersisted"],
        report["leaseStorage"] == "memory",
    ])
    return report


def after():
    previous = json.loads(RESULTS.read_text(encoding="utf-8"))
    kept = previous["keptSessionId"]
    again = post(kept, "哪个最高？")
    report = {
        "endpoint": ASK,
        "phase": "after-restart",
        "keptSessionId": kept,
        "questionsAfterRestart": again["questions"],
        "restartClearedHistory": again["questions"] == ["哪个最高？"],
        "leaseSaysNotPersisted": (again.get("lease") or {}).get("persistedAcrossRestart") is False,
        "before": {key: previous[key] for key in previous if key not in {"records"}},
    }
    report["passed"] = previous.get("passed") is True and report["restartClearedHistory"]
    return report


def main():
    report = before() if PHASE == "before" else after()
    stamp(report, {"split": "holdout"})
    RESULTS.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps({key: report[key] for key in report if key != "before"}, ensure_ascii=False))
    if not report["passed"]:
        raise SystemExit(1)


if __name__ == "__main__":
    main()
