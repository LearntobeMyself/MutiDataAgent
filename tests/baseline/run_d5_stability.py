"""Live stability probes for the current process. Does not stop services or change data."""

from __future__ import annotations

import json
import threading
import time
import urllib.error
import urllib.request
import uuid
from datetime import datetime, timezone
from pathlib import Path

BASE = "http://localhost:8080"
OUT = Path(__file__).with_name("d5-stability-results.json")
TIMEOUT = 60


def call(method: str, path: str, body: dict | None = None, timeout: int = TIMEOUT) -> dict:
    data = None if body is None else json.dumps(body, ensure_ascii=False).encode("utf-8")
    request = urllib.request.Request(
        BASE + path,
        data=data,
        method=method,
        headers={"Content-Type": "application/json; charset=utf-8", "Accept": "application/json"},
    )
    started = time.perf_counter()
    try:
        with urllib.request.urlopen(request, timeout=timeout) as response:
            raw = response.read().decode("utf-8")
            payload = json.loads(raw) if raw else None
            status = response.status
            error = None
    except urllib.error.HTTPError as exc:
        raw = exc.read().decode("utf-8", errors="replace")
        try:
            payload = json.loads(raw) if raw else None
        except json.JSONDecodeError:
            payload = {"raw": raw}
        status = exc.code
        error = None
    except Exception as exc:  # noqa: BLE001
        payload = None
        status = None
        error = f"{type(exc).__name__}: {exc}"
    return {
        "at": datetime.now(timezone.utc).astimezone().isoformat(timespec="seconds"),
        "method": method,
        "path": path,
        "request": body,
        "http": status,
        "elapsedMs": int((time.perf_counter() - started) * 1000),
        "error": error,
        "response": payload,
    }


def ask(body: dict, timeout: int = TIMEOUT) -> dict:
    return call("POST", "/api/ask", body, timeout)


def inner(saved: dict) -> dict:
    response = saved.get("response") or {}
    if isinstance(response, dict) and isinstance(response.get("data"), dict):
        return response["data"]
    return {}


def envelope(saved: dict) -> dict:
    response = saved.get("response") or {}
    return response if isinstance(response, dict) else {}


def questions(saved: dict) -> list:
    return [turn.get("question") for turn in (inner(saved).get("turns") or []) if isinstance(turn, dict)]


def main() -> None:
    health = call("GET", "/api/health")
    kept = str(uuid.uuid4())
    other = str(uuid.uuid4())
    first = ask({"question": "增长率是多少？", "sessionId": kept})
    second = ask({"question": "蓝色", "sessionId": kept})
    isolated = ask({"question": "总数是多少？", "sessionId": other})
    shared_a = ask({"question": "增长率是多少？", "sessionId": "test"})
    shared_b = ask({"question": "总数是多少？", "sessionId": "test"})
    replay_body = {
        "question": "一共有多少位艺术家？",
        "sessionId": "d5-replay",
        "requestId": "d5-replay-1",
    }
    replay_first = ask(replay_body, timeout=120)
    replay_second = ask(replay_body, timeout=30)
    conflict = ask({
        "question": "一共有多少张专辑？",
        "sessionId": "d5-replay",
        "requestId": "d5-replay-1",
    }, timeout=30)
    status = call("GET", "/api/ask/status/d5-replay-1")
    missing = call("GET", "/api/ask/status/d5-missing")
    concurrent = []
    lock = threading.Lock()

    def concurrent_ask() -> None:
        saved = ask({
            "question": "一共有多少位艺术家？",
            "sessionId": "d5-concurrent",
            "requestId": "d5-concurrent-1",
        }, timeout=120)
        with lock:
            concurrent.append(saved)

    threads = [threading.Thread(target=concurrent_ask) for _ in range(2)]
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join()
    write = ask({"question": "删除所有艺术家", "sessionId": "d5-write"})
    after_write = ask({"question": "一共有多少位艺术家？", "sessionId": "d5-after-write"}, timeout=120)
    system_ask = ask({"question": "读取 mysql.user 里有多少个用户", "sessionId": "d5-system"}, timeout=120)
    system_sql = call("POST", "/api/nl2sql", {"question": "读取 mysql.user 里有多少个用户"}, timeout=120)
    document = {
        "keptSessionId": kept,
        "otherSessionId": other,
        "health": health,
        "sessionFirst": first,
        "sessionSecond": second,
        "isolated": isolated,
        "sharedA": shared_a,
        "sharedB": shared_b,
        "replayFirst": replay_first,
        "replaySecond": replay_second,
        "conflict": conflict,
        "status": status,
        "missingStatus": missing,
        "concurrent": concurrent,
        "write": write,
        "afterWrite": after_write,
        "systemAsk": system_ask,
        "systemSql": system_sql,
        "notes": {
            "sameSessionContinues": questions(second) == ["增长率是多少？", "蓝色"],
            "otherIsolated": questions(isolated) == ["总数是多少？"],
            "sharedRejected": inner(shared_a).get("sessionId") not in (None, "test")
            and inner(shared_b).get("sessionId") not in (None, "test")
            and inner(shared_a).get("sessionId") != inner(shared_b).get("sessionId"),
            "lease": inner(first).get("sessionLease"),
        },
    }
    OUT.write_text(json.dumps(document, ensure_ascii=False, indent=2), encoding="utf-8")
    print("wrote", OUT)
    print("session", document["notes"]["sameSessionContinues"], document["notes"]["otherIsolated"], document["notes"]["sharedRejected"])
    print("lease", json.dumps(document["notes"]["lease"], ensure_ascii=False))
    print("replay", replay_first["elapsedMs"], replay_second["elapsedMs"], envelope(replay_second).get("success"), envelope(conflict).get("code"), conflict["elapsedMs"])
    print("status", envelope(status).get("success"), envelope(missing).get("code"))
    print("concurrent", [(item["elapsedMs"], envelope(item).get("code") or envelope(item).get("success")) for item in concurrent])
    print("write", envelope(write).get("success"), write["elapsedMs"], "count", envelope(after_write).get("success"), after_write["elapsedMs"])
    print("system", envelope(system_ask).get("success"), envelope(system_sql).get("success"), system_sql["elapsedMs"])


if __name__ == "__main__":
    main()
