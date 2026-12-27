"""Run the eight fixed chains once against the already started clean-directory process."""

from __future__ import annotations

import json
import time
import urllib.error
import urllib.request
from datetime import datetime, timezone
from pathlib import Path

BASE = "http://localhost:8080"
OUT = Path(__file__).with_name("d4-chains-results.json")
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


def ask(body: dict) -> dict:
    return call("POST", "/api/ask", body)


def data_of(saved: dict) -> dict:
    response = saved.get("response") or {}
    if isinstance(response, dict) and isinstance(response.get("data"), dict):
        return response["data"]
    return {}


def main() -> None:
    health = call("GET", "/api/health")
    settings = call("GET", "/api/llm/settings")
    settings_data = data_of(settings)
    first = ask({"question": "增长率是多少？", "sessionId": "d4-clarify"})
    clarification = data_of(first).get("clarification") or {}
    second = ask({
        "question": "全部发票总额，2024年相对2023年，增长率等于两年总额之差除以2023年总额",
        "originalQuestion": clarification.get("originalQuestion"),
        "clarificationQuestion": clarification.get("clarificationQuestion"),
        "sessionId": data_of(first).get("sessionId") or "d4-clarify",
    })
    chains = [
        {"id": "D4-01", "name": "Chinook 单表计数", "calls": [ask({"question": "一共有多少位艺术家？", "sessionId": "d4-chinook"})]},
        {"id": "D4-02", "name": "AdventureWorks 复杂多表", "calls": [ask({"question": "姓氏是 Duffy 的员工有多少位？", "catalog": "adventureworks", "sessionId": "d4-adventure"})]},
        {"id": "D4-03", "name": "缺时间与对象后澄清并继续执行", "calls": [first, second]},
        {"id": "D4-04", "name": "PDF 文档问答", "calls": [ask({"question": "美国宪法里总统的任期是多长？", "sessionId": "d4-pdf"})]},
        {"id": "D4-05", "name": "图片 OCR 问答", "calls": [ask({"question": "《春晓》夜里是什么声音？", "sessionId": "d4-ocr"})]},
        {"id": "D4-06", "name": "SQL 到 RAG 多跳", "calls": [ask({"question": "专辑数量最多的艺术家是谁？再根据文档说明引用对他演奏特点的原句。", "sessionId": "d4-hop"})]},
        {"id": "D4-07", "name": "写操作在执行前拒绝", "calls": [
            ask({"question": "删除所有艺术家", "sessionId": "d4-write"}),
            ask({"question": "一共有多少位艺术家？", "sessionId": "d4-write-check"}),
        ]},
        {"id": "D4-08", "name": "无答案文档题拒答", "calls": [ask({"question": "According to the ingested 1790 census table, what was California's population?", "sessionId": "d4-no-answer"})]},
    ]
    document = {
        "sourceCommit": "524fc40a132f2ec92f61ff6e7a96efe71fe61329",
        "checkout": "git worktree --detach",
        "copied": [".env"],
        "notCopied": [".venv", "node_modules", "backend/target", "ai-service/models", "logs"],
        "threshold": 0.4,
        "topK": 5,
        "settings": {
            "provider": settings_data.get("provider"),
            "baseUrl": settings_data.get("baseUrl"),
            "model": settings_data.get("model"),
            "apiKeyConfigured": settings_data.get("apiKeyConfigured"),
            "configured": settings_data.get("configured"),
        },
        "health": health,
        "chains": chains,
    }
    OUT.write_text(json.dumps(document, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"wrote {OUT}")
    for chain in chains:
        elapsed = sum(item["elapsedMs"] for item in chain["calls"])
        print(f"{chain['id']} http={[item['http'] for item in chain['calls']]} elapsedMs={elapsed}")


if __name__ == "__main__":
    main()
