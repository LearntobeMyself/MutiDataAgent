"""Five live calls for each timed segment, then P50 and P95.

SQL segments come from /api/ask. Embedding, retrieval, and the document answer
come from /api/rag/ask. Route times are differences of atMs. Trace times are elapsedMs.
"""

import json
import urllib.request
from pathlib import Path

import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

ROOT = Path(__file__).resolve().parent
RESULTS = ROOT / "segment-results.json"
ASK = "http://127.0.0.1:8080/api/ask"
RAG = "http://127.0.0.1:8080/api/rag/ask"
RUNS = 5
SQL_QUESTION = "有多少位艺术家？"
RAG_QUESTION = "规模实验 SCALE-10-0001 这一页写了什么标记语？"
RAG_FILE = "scale-10.pdf"


def post(url, body):
    data = json.dumps(body, ensure_ascii=False).encode("utf-8")
    request = urllib.request.Request(url, data=data, headers={"Content-Type": "application/json"}, method="POST")
    with urllib.request.urlopen(request, timeout=180) as response:
        return json.loads(response.read().decode("utf-8"))


def percentile(samples, percent):
    ordered = sorted(samples)
    if not ordered:
        return None
    if len(ordered) == 1:
        return ordered[0]
    rank = (percent / 100) * (len(ordered) - 1)
    low = int(rank)
    high = min(low + 1, len(ordered) - 1)
    weight = rank - low
    value = ordered[low] * (1 - weight) + ordered[high] * weight
    return round(value, 1)


def summary(samples):
    return {
        "samplesMs": samples,
        "p50Ms": percentile(samples, 50),
        "p95Ms": percentile(samples, 95),
        "runs": len(samples),
    }


def route_delta(route, name):
    previous = 0
    found = None
    for step in route:
        at = int((step.get("details") or {}).get("atMs") or 0)
        if step.get("name") == name and found is None:
            found = at - previous
        previous = at
    return found


def trace_elapsed(trace, name):
    for step in (trace or {}).get("steps") or []:
        if step.get("name") == name:
            return int(step.get("elapsedMs") or 0)
    return None


def sql_run():
    payload = post(ASK, {"question": SQL_QUESTION})
    data = payload.get("data") or {}
    result = data.get("result") or {}
    trace = result.get("trace") or {}
    route = data.get("route") or []
    return {
        "success": payload.get("success"),
        "intent": data.get("intent"),
        "rowCount": result.get("rowCount"),
        "error": data.get("error") or result.get("error"),
        "toolCallingMs": route_delta(route, "Tool Calling"),
        "toolSelectionMs": route_delta(route, "Tool Selection"),
        "rewriteMs": trace_elapsed(trace, "Question Rewrite"),
        "linkingMs": trace_elapsed(trace, "Schema Linking"),
        "generationMs": trace_elapsed(trace, "SQL Generation"),
        "executionMs": trace_elapsed(trace, "SQL Execution"),
        "finalAnswerMs": route_delta(route, "Final Answer"),
    }


def rag_run():
    payload = post(RAG, {"question": RAG_QUESTION, "documentNames": [RAG_FILE]})
    data = payload.get("data") or {}
    elapsed = data.get("elapsedMs") or {}
    return {
        "success": payload.get("success"),
        "error": data.get("error"),
        "embeddingMs": elapsed.get("embedding"),
        "retrievalMs": elapsed.get("retrieval"),
        "answerMs": elapsed.get("llm"),
        "totalMs": elapsed.get("total"),
    }


def column(rows, key):
    values = []
    for row in rows:
        value = row.get(key)
        if not isinstance(value, int):
            raise RuntimeError(f"missing {key}: {row}")
        values.append(value)
    return values


def main():
    sql_rows = [sql_run() for _ in range(RUNS)]
    rag_rows = [rag_run() for _ in range(RUNS)]
    segments = {
        "toolSelection": summary(column(sql_rows, "toolCallingMs")),
        "questionRewrite": summary(column(sql_rows, "rewriteMs")),
        "schemaLinking": summary(column(sql_rows, "linkingMs")),
        "sqlGeneration": summary(column(sql_rows, "generationMs")),
        "sqlExecution": summary(column(sql_rows, "executionMs")),
        "embedding": summary(column(rag_rows, "embeddingMs")),
        "vectorRetrieval": summary(column(rag_rows, "retrievalMs")),
        "finalAnswer": summary(column(sql_rows, "finalAnswerMs")),
        "ragAnswer": summary(column(rag_rows, "answerMs")),
    }
    report = stamp({
        "runs": RUNS,
        "percentile": "linear rank p/100*(n-1)",
        "sqlQuestion": SQL_QUESTION,
        "ragQuestion": RAG_QUESTION,
        "ragDocument": RAG_FILE,
        "threshold": 0.4,
        "topK": 5,
        "sql": sql_rows,
        "rag": rag_rows,
        "segments": segments,
        "note": "Tool selection is the /api/ask Tool Calling step. Rewrite, linking, SQL generation, and SQL execution are that call's inner trace. Embedding, retrieval, and the document answer are /api/rag/ask. Final answer is the later /api/ask wording step.",
    }, {"split": "dev"})
    RESULTS.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps({
        key: {"p50Ms": item["p50Ms"], "p95Ms": item["p95Ms"], "samplesMs": item["samplesMs"]}
        for key, item in segments.items()
    }, ensure_ascii=False), flush=True)
    if any(row.get("success") is not True or row.get("intent") != "SQL" for row in sql_rows):
        raise SystemExit(1)
    if any(row.get("success") is not True for row in rag_rows):
        raise SystemExit(1)


if __name__ == "__main__":
    main()
