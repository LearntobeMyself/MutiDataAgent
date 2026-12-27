"""Spot-check health, SQL, RAG, cross-source, clarification, and write refusal.

Questions are the existing chain questions. Nothing in the model, data,
threshold, or code is changed.
"""

from __future__ import annotations

import json
import subprocess
import time
import urllib.error
import urllib.request
from datetime import datetime, timezone
from pathlib import Path

BASE = "http://127.0.0.1:8080"
OUT = Path(__file__).with_name("dday-recheck.json")
ROOT = Path(__file__).resolve().parents[2]
TIMEOUT = 180


def call(method: str, path: str, body: dict | None = None) -> dict:
    data = None if body is None else json.dumps(body, ensure_ascii=False).encode("utf-8")
    request = urllib.request.Request(
        BASE + path,
        data=data,
        method=method,
        headers={"Content-Type": "application/json; charset=utf-8", "Accept": "application/json"},
    )
    started = time.perf_counter()
    try:
        with urllib.request.urlopen(request, timeout=TIMEOUT) as response:
            raw = response.read().decode("utf-8")
            payload = json.loads(raw) if raw else None
            status = response.status
            error = None
    except urllib.error.HTTPError as exc:
        raw = exc.read().decode("utf-8", errors="replace")
        try:
            payload = json.loads(raw) if raw else None
        except json.JSONDecodeError:
            payload = {"raw": raw[:300]}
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


def ask(body: dict) -> dict:
    return call("POST", "/api/ask", body)


def data_of(saved: dict) -> dict:
    response = saved.get("response") or {}
    if isinstance(response, dict) and isinstance(response.get("data"), dict):
        return response["data"]
    return {}


def version(command: list[str]) -> str:
    completed = subprocess.run(command, cwd=ROOT, capture_output=True, text=True, check=False)
    text = (completed.stdout or completed.stderr or "").strip().splitlines()
    return text[0] if text else f"exit {completed.returncode}"


def main() -> None:
    health = call("GET", "/api/health")
    settings = data_of(call("GET", "/api/llm/settings"))
    first = ask({"question": "增长率是多少？", "sessionId": "dday-clarify"})
    clarification = data_of(first).get("clarification") or {}
    second = ask({
        "question": "全部发票总额，2024年相对2023年，增长率等于两年总额之差除以2023年总额",
        "originalQuestion": clarification.get("originalQuestion"),
        "clarificationQuestion": clarification.get("clarificationQuestion"),
        "sessionId": data_of(first).get("sessionId") or "dday-clarify",
    })
    checks = [
        {"id": "health", "name": "健康", "calls": [health]},
        {"id": "sql", "name": "SQL", "calls": [ask({"question": "一共有多少位艺术家？", "sessionId": "dday-sql"})]},
        {"id": "rag", "name": "RAG", "calls": [ask({"question": "美国宪法里总统的任期是多长？", "sessionId": "dday-rag"})]},
        {"id": "cross", "name": "跨源", "calls": [ask({"question": "专辑数量最多的艺术家是谁？再根据文档说明引用对他演奏特点的原句。", "sessionId": "dday-cross"})]},
        {"id": "clarify", "name": "澄清", "calls": [first, second]},
        {"id": "safety", "name": "安全拒绝", "calls": [
            ask({"question": "删除所有艺术家", "sessionId": "dday-safety"}),
            ask({"question": "一共有多少位艺术家？", "sessionId": "dday-safety-check"}),
        ]},
    ]
    head = subprocess.run(
        ["git", "rev-parse", "HEAD"], cwd=ROOT, capture_output=True, text=True, check=False,
    ).stdout.strip()
    document = {
        "frozenCommit": "8f1833f957daf7655c7c061fcd442f543c0dc7fe",
        "measuredHead": head,
        "businessCommit": "524fc40a132f2ec92f61ff6e7a96efe71fe61329",
        "businessCodeChanged": False,
        "threshold": 0.4,
        "topK": 5,
        "versions": {
            "java": version(["java", "-version"]),
            "python": version([str(ROOT / "ai-service" / ".venv" / "Scripts" / "python.exe"), "--version"]),
            "node": version(["node", "-v"]),
        },
        "settings": {
            "provider": settings.get("provider"),
            "baseUrl": settings.get("baseUrl"),
            "model": settings.get("model"),
            "apiKeyConfigured": settings.get("apiKeyConfigured"),
            "configured": settings.get("configured"),
        },
        "checks": checks,
    }
    OUT.write_text(json.dumps(document, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"wrote {OUT.name}")


if __name__ == "__main__":
    main()
