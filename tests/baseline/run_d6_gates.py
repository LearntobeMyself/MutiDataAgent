"""Re-run the five intermediate-task minimum gates once on the current process.

This does not change questions, thresholds, Top-K, prompts, or business data.
It does not rerun the AdventureWorks 50-question set or the full Chinook 33.
"""

from __future__ import annotations

import hashlib
import json
import time
import urllib.error
import urllib.request
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
BASE = "http://localhost:8080"
OUT = Path(__file__).with_name("d6-gates-results.json")
TIMEOUT = 180


def sha256(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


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
    return response if isinstance(response, dict) else {}


def envelope(saved: dict) -> dict:
    response = saved.get("response") or {}
    return response if isinstance(response, dict) else {}


def sql_payload(saved: dict) -> dict:
    data = data_of(saved)
    for tool in data.get("toolResults") or []:
        if tool.get("toolName") == "sql" and isinstance(tool.get("data"), dict):
            return tool["data"]
    result = data.get("result")
    return result if isinstance(result, dict) else {}


def rag_sources(saved: dict) -> list:
    data = data_of(saved)
    found = []
    for tool in data.get("toolResults") or []:
        payload = tool.get("data") if isinstance(tool.get("data"), dict) else {}
        for source in payload.get("sources") or []:
            if isinstance(source, dict):
                found.append(source)
    for source in data.get("sources") or []:
        if isinstance(source, dict):
            found.append(source)
    return found


def numbers(rows) -> list[float]:
    values = []
    for row in rows or []:
        if isinstance(row, dict):
            for value in row.values():
                if isinstance(value, (int, float)) and not isinstance(value, bool):
                    values.append(float(value))
    return values


def contains_value(rows, expected: float, tolerance: float = 0.0001) -> bool:
    return any(abs(value - expected) <= tolerance for value in numbers(rows))


def main() -> None:
    chinook_schema = ROOT / "backend/src/main/resources/schema/chinook-schema.json"
    schema = json.loads(chinook_schema.read_text(encoding="utf-8"))
    chinook_tables = [table["name"] for table in schema["tables"]]
    health = call("GET", "/api/health")
    settings = call("GET", "/api/llm/settings")
    settings_data = data_of(settings)
    safe_settings = {
        "provider": settings_data.get("provider"),
        "baseUrl": settings_data.get("baseUrl"),
        "model": settings_data.get("model"),
        "apiKeyConfigured": settings_data.get("apiKeyConfigured"),
        "configured": settings_data.get("configured"),
    }
    clarify_open = ask({"question": "增长率是多少？", "sessionId": "d6-clarify"})
    clarification = data_of(clarify_open).get("clarification") or {}
    clarify_filled = ask({
        "question": "全部发票总额，2024年相对2023年，增长率等于两年总额之差除以2023年总额",
        "originalQuestion": clarification.get("originalQuestion"),
        "clarificationQuestion": clarification.get("clarificationQuestion"),
        "sessionId": data_of(clarify_open).get("sessionId") or "d6-clarify",
    })
    complete = ask({"question": "客户 Astrid Gruber 的发票总额是多少？", "sessionId": "d6-complete"})
    complex_questions = [
        ("CX-01", "艺术家 Deep Purple 名下有多少张专辑？", ["Album", "Artist"], ["Track", "Customer"], 11),
        ("CX-02", "媒体类型名称是 Protected AAC audio file 的歌曲有多少首？", ["Track", "MediaType"], ["Genre", "Invoice"], 237),
        ("CX-03", "员工 Margaret Park 负责支持的客户有多少位？", ["Customer", "Employee"], ["Invoice", "Artist"], 20),
    ]
    complex_calls = []
    for item_id, question, required, forbidden, expected in complex_questions:
        saved = ask({"question": question, "sessionId": "d6-" + item_id.lower()})
        sql = sql_payload(saved).get("sql") or ""
        rows = sql_payload(saved).get("rows")
        linked = sql_payload(saved).get("linkedTables") or []
        complex_calls.append({
            "id": item_id,
            "requiredTables": required,
            "forbiddenTables": forbidden,
            "expected": expected,
            "valueMatched": contains_value(rows, expected),
            "requiredInSql": all(name in sql for name in required),
            "forbiddenAbsent": all(name not in sql for name in forbidden),
            "linkedTables": linked,
            "call": saved,
        })
    adventure = ask({
        "question": "姓氏是 Duffy 的员工有多少位？",
        "catalog": "adventureworks",
        "sessionId": "d6-aw",
    })
    section = ask({"question": "梅雨季防潮要放入什么？", "sessionId": "d6-section"})
    no_answer = ask({
        "question": "According to the ingested 1790 census table, what was California's population?",
        "sessionId": "d6-no-answer",
    })
    document = {
        "processCommit": "ca0f08be5091a52f57f427e55e6423640da021f3",
        "businessCodeCommit": "e988060fd3363c0669de662664597882585f63d7",
        "javaPid": 39972,
        "threshold": 0.4,
        "topK": 5,
        "settings": safe_settings,
        "hashes": {
            "chinook-schema.json": sha256(chinook_schema),
            "c1-questions.json": sha256(ROOT / "tests/clarify/c1-questions.json"),
            "chinook-complex-questions.json": sha256(ROOT / "tests/nl2sql/chinook-complex-questions.json"),
            "e2-questions.json": sha256(ROOT / "tests/section/e2-questions.json"),
            "licensed-no-answer-questions.json": sha256(ROOT / "tests/kb/licensed-no-answer-questions.json"),
            "adventureworks-exec-questions.json": sha256(ROOT / "tests/nl2sql/adventureworks-exec-questions.json"),
        },
        "chinookTables": chinook_tables,
        "health": health,
        "clarifyOpen": clarify_open,
        "clarifyFilled": clarify_filled,
        "complete": complete,
        "complex": complex_calls,
        "adventure": adventure,
        "section": section,
        "noAnswer": no_answer,
    }
    OUT.write_text(json.dumps(document, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"wrote {OUT}")
    print("chinookTables", len(chinook_tables), chinook_tables)
    print("model", safe_settings.get("model"), "configured", safe_settings.get("configured"))
    for item in complex_calls:
        print(item["id"], "value", item["valueMatched"], "required", item["requiredInSql"], "forbidden", item["forbiddenAbsent"], "ms", item["call"]["elapsedMs"])
    print("clarify", data_of(clarify_open).get("intent"), (data_of(clarify_open).get("clarification") or {}).get("missing"), "filled", envelope(clarify_filled).get("success"), clarify_filled["elapsedMs"])
    print("complete", envelope(complete).get("success"), data_of(complete).get("intent"), complete["elapsedMs"])
    print("section", envelope(section).get("success"), section["elapsedMs"])
    print("noAnswer", envelope(no_answer).get("success"), no_answer["elapsedMs"])


if __name__ == "__main__":
    main()
