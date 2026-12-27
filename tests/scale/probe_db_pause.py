"""Pause MySQL, time one read-only ask, then unpause and ask again.

Does not delete volumes or rows. The client stops waiting after 12 seconds.
"""

import json
import subprocess
import sys
import time
import urllib.request
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

ASK = "http://127.0.0.1:8080/api/nl2sql"
BODY = json.dumps({"question": "有多少位艺术家？"}, ensure_ascii=False).encode("utf-8")


def docker(*args):
    completed = subprocess.run(["docker", *args], capture_output=True, text=True, encoding="utf-8", errors="replace")
    return completed.returncode, (completed.stdout + completed.stderr).strip()


def ask():
    request = urllib.request.Request(ASK, data=BODY, headers={"Content-Type": "application/json"}, method="POST")
    started = time.perf_counter()
    try:
        with urllib.request.urlopen(request, timeout=20) as response:
            payload = json.loads(response.read().decode("utf-8"))
            status = response.status
    except Exception as ex:
        return {
            "elapsedMs": round((time.perf_counter() - started) * 1000),
            "clientError": type(ex).__name__,
            "detail": str(ex)[:300],
        }
    data = payload.get("data") or {}
    return {
        "elapsedMs": round((time.perf_counter() - started) * 1000),
        "http": status,
        "success": payload.get("success"),
        "error": data.get("error"),
        "rowCount": data.get("rowCount"),
        "sql": data.get("sql"),
    }


def main():
    paused = False
    try:
        code, output = docker("pause", "mda-mysql")
        paused = code == 0
        if not paused:
            print(json.dumps({"pause": output}, ensure_ascii=False))
            raise SystemExit(1)
        down = ask()
    finally:
        if paused:
            docker("unpause", "mda-mysql")
    time.sleep(1)
    restored = ask()
    report = stamp({
        "paused": down,
        "restored": restored,
        "socketTimeoutMs": 10000,
        "note": "MySQL was paused and then unpaused. Volumes and rows were not deleted.",
    }, {"split": "dev"})
    out = Path(__file__).resolve().parent / "db-pause-results.json"
    out.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps({"pausedMs": down.get("elapsedMs"), "pausedError": down.get("error"), "restoredMs": restored.get("elapsedMs"), "restoredRowCount": restored.get("rowCount"), "restoredSuccess": restored.get("success")}, ensure_ascii=False), flush=True)


if __name__ == "__main__":
    main()
