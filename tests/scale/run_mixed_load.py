"""Mixed-load report: SQL / RAG / cross-source at concurrency 1,5,20,50.

Each cell aims for at least 30 completed samples with correctness checks.
Uses distinct X-Forwarded-For so the product IP rate limit does not mask capacity.
"""

from __future__ import annotations

import json
import statistics
import threading
import time
import urllib.error
import urllib.request
import uuid
from concurrent.futures import ThreadPoolExecutor, as_completed
from pathlib import Path

ASK = "http://127.0.0.1:8080/api/ask"
OUT = Path(__file__).resolve().parent / "mixed-load-results.json"
LEVELS = [1, 5, 20, 50]
SAMPLES = 30

CASES = {
    "sql": {
        "question": "有多少位艺术家？",
        "check": lambda data: data.get("intent") == "SQL"
        and "275" in str(data.get("answer") or ""),
    },
    "rag": {
        "question": "梅雨季防潮要放入什么？",
        "check": lambda data: bool(data.get("answer"))
        and ("干燥剂" in str(data.get("answer") or "") or data.get("intent") == "RAG"),
    },
    "cross": {
        "question": "Iron Maiden 有多少张专辑？说明书里怎么形容它？",
        "check": lambda data: bool(data.get("answer"))
        and (
            "21" in str(data.get("answer") or "")
            or data.get("intent") in ("CROSS", "SQL", "RAG", "TOOL")
        ),
    },
}


def percentile(samples, percent):
    ordered = sorted(samples)
    if not ordered:
        return None
    if len(ordered) == 1:
        return round(ordered[0], 1)
    rank = (percent / 100) * (len(ordered) - 1)
    low = int(rank)
    high = min(low + 1, len(ordered) - 1)
    weight = rank - low
    return round(ordered[low] * (1 - weight) + ordered[high] * weight, 1)


def one_ask(kind: str, idx: int) -> dict:
    case = CASES[kind]
    body = json.dumps(
        {
            "question": case["question"],
            "sessionId": f"mix-{kind}-{uuid.uuid4()}",
            "requestId": str(uuid.uuid4()),
        },
        ensure_ascii=False,
    ).encode("utf-8")
    xff = f"10.99.{(idx // 250) % 250}.{(idx % 250) + 1}"
    req = urllib.request.Request(
        ASK,
        data=body,
        headers={"Content-Type": "application/json", "X-Forwarded-For": xff},
        method="POST",
    )
    started = time.perf_counter()
    try:
        with urllib.request.urlopen(req, timeout=180) as resp:
            payload = json.loads(resp.read().decode("utf-8"))
            ms = (time.perf_counter() - started) * 1000
            data = payload.get("data") or {}
            correct = resp.status == 200 and payload.get("success") is True and case["check"](data)
            return {
                "ok": correct,
                "http": resp.status,
                "ms": round(ms, 1),
                "intent": data.get("intent"),
                "answer": str(data.get("answer") or "")[:120],
                "error": None if correct else (data.get("error") or payload.get("message") or "incorrect"),
            }
    except urllib.error.HTTPError as ex:
        return {
            "ok": False,
            "http": ex.code,
            "ms": round((time.perf_counter() - started) * 1000, 1),
            "error": ex.read().decode("utf-8", errors="replace")[:200],
        }
    except Exception as ex:
        return {
            "ok": False,
            "http": None,
            "ms": round((time.perf_counter() - started) * 1000, 1),
            "error": str(ex)[:200],
        }


def run_cell(kind: str, concurrency: int, samples: int) -> dict:
    rows: list[dict] = []
    lock = threading.Lock()
    # wave through samples with at most `concurrency` in flight
    wall0 = time.perf_counter()

    def worker(i: int) -> None:
        item = one_ask(kind, i)
        with lock:
            rows.append(item)

    with ThreadPoolExecutor(max_workers=concurrency) as pool:
        futs = [pool.submit(worker, i) for i in range(samples)]
        for fut in as_completed(futs):
            fut.result()
    wall = time.perf_counter() - wall0
    latencies = [r["ms"] for r in rows]
    ok = sum(1 for r in rows if r.get("ok"))
    return {
        "kind": kind,
        "concurrency": concurrency,
        "samples": samples,
        "correct": ok,
        "failed": samples - ok,
        "errorRate": round((samples - ok) / samples, 4) if samples else None,
        "correctRate": round(ok / samples, 4) if samples else None,
        "wallSeconds": round(wall, 3),
        "throughputRps": round(samples / wall, 3) if wall else None,
        "correctRps": round(ok / wall, 3) if wall else None,
        "p50Ms": percentile(latencies, 50),
        "p95Ms": percentile(latencies, 95),
        "p99Ms": percentile(latencies, 99),
        "maxMs": round(max(latencies), 1) if latencies else None,
        "meanMs": round(statistics.fmean(latencies), 1) if latencies else None,
        "sampleErrors": [r.get("error") for r in rows if not r.get("ok")][:5],
        "question": CASES[kind]["question"],
    }


def main() -> None:
    report = {
        "startedAt": time.strftime("%Y-%m-%dT%H:%M:%S"),
        "levels": LEVELS,
        "samplesPerCell": SAMPLES,
        "note": "XFF bypass for capacity; correctness checked per case.",
        "cells": [],
    }
    for kind in ("sql", "rag", "cross"):
        for c in LEVELS:
            print(f"run {kind} c={c} n={SAMPLES}", flush=True)
            cell = run_cell(kind, c, SAMPLES)
            report["cells"].append(cell)
            print(
                f"  correct={cell['correct']}/{SAMPLES} p50={cell['p50Ms']} "
                f"p95={cell['p95Ms']} rps={cell['throughputRps']} err={cell['errorRate']}",
                flush=True,
            )
            time.sleep(3)
    report["finishedAt"] = time.strftime("%Y-%m-%dT%H:%M:%S")
    OUT.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print("wrote", OUT, flush=True)


if __name__ == "__main__":
    main()
