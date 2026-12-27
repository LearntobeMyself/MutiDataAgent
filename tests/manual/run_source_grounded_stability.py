"""Repeat the source-grounded set. Each run uses a new session.

The request body still contains only the question, session id, and request id.
"""

import json
import sys
import time
import urllib.error
import urllib.request

import run_source_grounded_fix_check as check

RUNS = 10
CASES = check.ROOT / "tests" / "manual" / "source-grounded-v2.json"
OUT = check.ROOT / "tests" / "manual" / "source-grounded-v2-stability.json"
PROGRESS = check.ROOT / "tests" / "manual" / "source-grounded-v2-stability-progress.txt"


def post_once(question, token, case_id, run):
    body = json.dumps(
        {
            "question": question,
            "sessionId": f"sg-stable-{case_id}-r{run}",
            "requestId": f"sg-stable-{case_id}-r{run}-{time.time_ns()}",
        },
        ensure_ascii=False,
    ).encode("utf-8")
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    request = urllib.request.Request(check.API, data=body, headers=headers)
    with urllib.request.urlopen(request, timeout=180) as response:
        return json.loads(response.read().decode("utf-8"))


def main():
    sys.stdout.reconfigure(encoding="utf-8")
    cases = json.loads(CASES.read_text(encoding="utf-8"))["cases"]
    check.check_sources(cases)
    token = check.load_token()
    tally = {case["id"]: 0 for case in cases}
    runs = []
    for run in range(1, RUNS + 1):
        passed = 0
        rows = []
        for case in cases:
            started = time.time()
            try:
                payload = post_once(case["question"], token, case["id"], run)
                error = ""
            except urllib.error.HTTPError as ex:
                payload = {"http": ex.code, "body": ex.read().decode("utf-8", "replace")[:500]}
                error = f"HTTP {ex.code}"
            except Exception as ex:
                payload = {}
                error = str(ex)
            misses = [error] if error else check.judge(case, payload)
            ok = not misses
            passed += int(ok)
            tally[case["id"]] += int(ok)
            answer = check.answer_of(payload)
            row = {
                "id": case["id"],
                "pass": ok,
                "misses": misses,
                "intent": check.intent_of(payload),
                "answer": answer[:240],
                "elapsedMs": int((time.time() - started) * 1000),
            }
            rows.append(row)
            line = f"run {run}/{RUNS} {case['id']} {'PASS' if ok else 'FAIL'} {tally[case['id']]}/{run}"
            print(line, flush=True)
            if not ok:
                print("  " + "; ".join(misses), flush=True)
                print("  " + answer[:180].replace("\n", " "), flush=True)
        runs.append({"run": run, "passed": passed, "total": len(cases), "rows": rows})
        summary = f"RUN {run} {passed}/{len(cases)}"
        print(summary, flush=True)
        PROGRESS.write_text("\n".join(
            [summary] + [f"{case_id} {tally[case_id]}/{run}" for case_id in tally]
        ), encoding="utf-8")
        OUT.write_text(json.dumps({
            "runsCompleted": run,
            "perCase": tally,
            "runs": runs,
        }, ensure_ascii=False, indent=2), encoding="utf-8")
    stable = sum(1 for count in tally.values() if count == RUNS)
    print(f"STABLE {stable}/{len(cases)} cases passed {RUNS}/{RUNS}", flush=True)
    return 0 if stable == len(cases) else 1


if __name__ == "__main__":
    raise SystemExit(main())
