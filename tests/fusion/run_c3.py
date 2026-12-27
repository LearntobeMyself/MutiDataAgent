"""Run five cross-source questions against the live ask API."""

import json
import re
import time
import urllib.request
from pathlib import Path
import sys
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

ROOT = Path(__file__).resolve().parent
QUESTIONS = ROOT / "c3-questions.json"
RESULTS = ROOT / "c3-results.json"


def post(url, body):
    data = json.dumps(body, ensure_ascii=False).encode("utf-8")
    request = urllib.request.Request(
        url, data=data, headers={"Content-Type": "application/json"}, method="POST"
    )
    started = time.perf_counter()
    with urllib.request.urlopen(request, timeout=180) as response:
        payload = json.loads(response.read().decode("utf-8"))
        status = response.status
    return status, payload, round((time.perf_counter() - started) * 1000)


def tools_of(payload):
    return (payload.get("data") or {}).get("toolResults") or []


def sql_rows(payload):
    rows = []
    for tool in tools_of(payload):
        if tool.get("toolName") != "sql":
            continue
        body = tool.get("data") or {}
        if isinstance(body.get("rows"), list):
            rows.extend(body["rows"])
    return rows


def sql_blob(payload):
    parts = []
    for row in sql_rows(payload):
        parts.append(json.dumps(row, ensure_ascii=False))
    return "\n".join(parts)


def sql_numbers(payload):
    found = []
    for row in sql_rows(payload):
        for value in row.values():
            try:
                found.append(float(str(value).replace(",", "")))
            except (TypeError, ValueError):
                pass
    return found


def rag_sources(payload):
    sources = []
    for tool in tools_of(payload):
        if tool.get("toolName") != "rag":
            continue
        body = tool.get("data") or {}
        for source in body.get("sources") or []:
            if source.get("aboveThreshold"):
                sources.append(source)
    return sources


def tool_calls(payload):
    calls = []
    for step in (payload.get("data") or {}).get("route") or []:
        if step.get("status") != "SUCCESS":
            continue
        if step.get("name") in ("SQL", "RAG"):
            calls.append((step["name"], str((step.get("details") or {}).get("question") or "")))
    return calls


def answer_has(answer, fact):
    if fact.isdigit():
        return re.search(rf"(?<!\d){fact}(?!\d)", answer or "") is not None
    return fact in (answer or "")


def main():
    spec = json.loads(QUESTIONS.read_text(encoding="utf-8"))
    records = []
    passed = 0
    hops = 0
    for item in spec["questions"]:
        status, payload, elapsed = post(spec["ask"], {"question": item["question"]})
        data = payload.get("data") or {}
        answer = str(data.get("answer") or "")
        names = [tool.get("toolName") for tool in tools_of(payload)]
        sources = rag_sources(payload)
        source_text = "\n".join(str(source.get("content") or "") for source in sources)
        source_names = " ".join(str(source.get("documentName") or "") for source in sources)
        calls = tool_calls(payload)
        ok = status == 200 and payload.get("success") is True
        ok = ok and "sql" in names and "rag" in names
        ok = ok and item["evidence"] in source_text and spec["documentName"] in source_names
        ok = ok and all(answer_has(answer, fact) for fact in item["answerFacts"])
        if "sqlValue" in item:
            ok = ok and any(abs(number - float(item["sqlValue"])) < 0.01 for number in sql_numbers(payload))
        if item.get("sqlContains"):
            blob = sql_blob(payload)
            ok = ok and all(part in blob for part in item["sqlContains"])
        hop_ok = None
        if item.get("multiHop"):
            sql_at = next((index for index, call in enumerate(calls) if call[0] == "SQL"), None)
            rag_at = next((index for index, call in enumerate(calls) if call[0] == "RAG"), None)
            rag_question = ""
            if rag_at is not None:
                rag_question = calls[rag_at][1]
            hop_ok = (
                sql_at is not None
                and rag_at is not None
                and sql_at < rag_at
                and item["hopName"] in rag_question
                and item["hopName"] not in item["question"]
            )
            ok = ok and hop_ok
            if hop_ok:
                hops += 1
        if ok:
            passed += 1
        records.append({
            "id": item["id"],
            "multiHop": item["multiHop"],
            "success": ok,
            "hopOk": hop_ok,
            "http": status,
            "elapsedMs": elapsed,
            "question": item["question"],
            "answer": data.get("answer"),
            "toolCalls": [{"tool": name, "question": text} for name, text in calls],
            "sqlRows": sql_rows(payload),
            "sources": [
                {
                    "documentName": source.get("documentName"),
                    "page": source.get("page"),
                    "similarity": source.get("similarity"),
                    "content": source.get("content"),
                }
                for source in sources
            ],
            "route": data.get("route"),
        })
        print(f"{item['id']} success={ok} hop={hop_ok} tools={names} elapsedMs={elapsed}")
    report = {
        "passed": passed,
        "total": len(spec["questions"]),
        "multiHopPassed": hops,
        "records": records,
    }
    stamp(report, spec)
    RESULTS.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"passed {passed}/{len(spec['questions'])} multiHop {hops}")
    if passed != len(spec["questions"]) or hops < 2:
        raise SystemExit(1)


if __name__ == "__main__":
    main()
