"""RAG concurrency bench for before/after comparison.

Runs the same hot question and a set of distinct questions at several
concurrency levels. Writes JSON next to this script.
"""

from __future__ import annotations

import argparse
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
HOT = "梅雨季防潮要放入什么？"
DISTINCT = [
    "梅雨季防潮要放入什么？",
    "美国宪法里总统任期是多少年？",
    "春晓这首诗的最后一句是什么？",
    "独立宣言开头怎么写的？",
    "葛底斯堡演说结尾一句是什么？",
    "音箱手册里的产品名称是什么？",
    "论语里三人行怎么说？",
    "礼物里表链花了多少钱？",
    "Tell-Tale Heart 里盯了几夜？",
    "chinook 说明文档里 Iron Maiden 有什么特点？",
    "包装手册里干燥剂放在哪里？",
    "宪法里参议院怎么组成？",
    "装箱手册的标题是什么？",
    "祈福相关原文怎么写？",
    "扫描件切断的句子怎么接？",
    "叛国罪相关原文提到了什么？",
    "喇叭充满电要多久？",
    "文档里防潮章节叫什么？",
    "美国总人口在资料里怎么写？",
    "夜来风雨声后面是什么？",
]


def percentile(samples: list[float], percent: float) -> float | None:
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


def ask_once(question: str, idx: int) -> dict:
    body = json.dumps(
        {
            "question": question,
            "sessionId": f"rag-bench-{uuid.uuid4()}",
            "requestId": str(uuid.uuid4()),
        },
        ensure_ascii=False,
    ).encode("utf-8")
    xff = f"10.88.{(idx // 250) % 250}.{(idx % 250) + 1}"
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
            elapsed = data.get("elapsedMs") or {}
            ok = resp.status == 200 and payload.get("success") is True and bool(data.get("answer"))
            return {
                "ok": ok,
                "http": resp.status,
                "ms": round(ms, 1),
                "embeddingMs": elapsed.get("embedding"),
                "retrievalMs": elapsed.get("retrieval"),
                "llmMs": elapsed.get("llm"),
                "totalMs": elapsed.get("total"),
                "intent": data.get("intent"),
                "error": None if ok else (data.get("error") or payload.get("message") or "fail"),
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


def run_level(label: str, questions: list[str], concurrency: int) -> dict:
    n = concurrency
    qs = [questions[i % len(questions)] for i in range(n)]
    rows: list[dict] = []
    lock = threading.Lock()

    def one(i: int) -> None:
        item = ask_once(qs[i], i)
        with lock:
            rows.append(item)

    wall0 = time.perf_counter()
    with ThreadPoolExecutor(max_workers=concurrency) as pool:
        futs = [pool.submit(one, i) for i in range(n)]
        for fut in as_completed(futs):
            fut.result()
    wall = time.perf_counter() - wall0
    latencies = [r["ms"] for r in rows]
    ok = sum(1 for r in rows if r.get("ok"))
    emb = [r["embeddingMs"] for r in rows if isinstance(r.get("embeddingMs"), (int, float))]
    ret = [r["retrievalMs"] for r in rows if isinstance(r.get("retrievalMs"), (int, float))]
    llm = [r["llmMs"] for r in rows if isinstance(r.get("llmMs"), (int, float))]
    return {
        "label": label,
        "concurrency": concurrency,
        "requests": n,
        "ok": ok,
        "failed": n - ok,
        "errorRate": round((n - ok) / n, 4) if n else None,
        "wallSeconds": round(wall, 3),
        "okRps": round(ok / wall, 3) if wall else None,
        "p50Ms": percentile(latencies, 50),
        "p95Ms": percentile(latencies, 95),
        "p99Ms": percentile(latencies, 99),
        "maxMs": round(max(latencies), 1) if latencies else None,
        "meanMs": round(statistics.fmean(latencies), 1) if latencies else None,
        "embeddingP50Ms": percentile(emb, 50),
        "embeddingP95Ms": percentile(emb, 95),
        "retrievalP50Ms": percentile(ret, 50),
        "retrievalP95Ms": percentile(ret, 95),
        "llmP50Ms": percentile(llm, 50),
        "llmP95Ms": percentile(llm, 95),
        "sampleErrors": [r.get("error") for r in rows if not r.get("ok")][:5],
    }


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--tag", required=True, help="before | after | other label")
    parser.add_argument("--levels", default="1,5,10,15,20")
    args = parser.parse_args()
    levels = [int(x) for x in args.levels.split(",") if x.strip()]
    report = {
        "tag": args.tag,
        "startedAt": time.strftime("%Y-%m-%dT%H:%M:%S"),
        "hotQuestion": HOT,
        "distinctQuestions": DISTINCT,
        "hot": [],
        "distinct": [],
    }
    print(f"tag={args.tag} levels={levels}", flush=True)
    for c in levels:
        item = run_level("hot", [HOT], c)
        report["hot"].append(item)
        print(
            f"hot c={c:3d} ok={item['ok']}/{item['requests']} "
            f"p50={item['p50Ms']} p95={item['p95Ms']} "
            f"embP95={item['embeddingP95Ms']} retP95={item['retrievalP95Ms']} llmP95={item['llmP95Ms']}",
            flush=True,
        )
        time.sleep(2)
    for c in levels:
        item = run_level("distinct", DISTINCT, c)
        report["distinct"].append(item)
        print(
            f"dist c={c:3d} ok={item['ok']}/{item['requests']} "
            f"p50={item['p50Ms']} p95={item['p95Ms']} "
            f"embP95={item['embeddingP95Ms']} retP95={item['retrievalP95Ms']} llmP95={item['llmP95Ms']}",
            flush=True,
        )
        time.sleep(2)
    report["finishedAt"] = time.strftime("%Y-%m-%dT%H:%M:%S")
    out = Path(__file__).resolve().parent / f"rag-concurrency-{args.tag}.json"
    out.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print("wrote", out, flush=True)


if __name__ == "__main__":
    main()
