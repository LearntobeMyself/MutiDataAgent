"""Separate cold-start and hot-path RAG concurrency benches.

Cold: /api/rag/ask with never-repeated questions in a wave (no query-vector cache help).
Hot: warmup then burst the same question (cache / warm path).

Uses higher concurrency and more samples so one slow LLM call cannot dominate p95.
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

RAG = "http://127.0.0.1:8080/api/rag/ask"
HOT_Q = "梅雨季防潮要放入什么？"
# RAG-stable questions about the formal KB / manuals. Cold waves consume unique items.
COLD_POOL = [
    "梅雨季防潮要放入什么？",
    "美国宪法里总统任期写的是多少年？",
    "春晓里哪一句写到了鸟？",
    "独立宣言里不可剥夺的权利是哪三项？",
    "葛底斯堡演说开头四个词是什么？",
    "论语里三人行怎么说？",
    "麦琪的礼物里 Della 的积蓄是多少？",
    "Tell-Tale Heart 里眼睛被比作什么？",
    "静夜思里低头看见的是什么？",
    "1790 年普查表里佛蒙特总人口是多少？",
    "权利法案扫描页里常备军相关原文怎么写？",
    "宪法里众议员年龄门槛是多少？",
    "宪法里参议员年龄门槛是多少？",
    "葛底斯堡演说结尾一句是什么？",
    "独立宣言开头 We hold 后面怎么写？",
    "春晓最后一句是什么？",
    "夜来风雨声后面是什么？",
    "麦琪的礼物里表链花了多少钱？",
    "Tell-Tale Heart 里盯了几夜？",
    "论语学而时习之怎么说？",
    "宪法里总统多少年选一次？",
    "普查表里美国 1790 年总人口是多少？",
    "普查表里宾夕法尼亚人口是多少？",
    "权利法案里未经议会同意常备军怎么说？",
    "音箱手册里的产品名称是什么？",
    "音箱充满电要多久？",
    "音箱支持哪些播放方式？",
    "包装手册里干燥剂放哪里？",
    "防潮要放入什么？",
    "heading messy manual 里防潮章节写了什么？",
    "chinook 说明里 Iron Maiden 怎么形容？",
    "宪法第五页有没有 four Years？",
    "春晓哪一句写风雨？",
    "静夜思举头望什么？",
    "麦琪的礼物 Della 卖了什么？",
    "告密的心跳得像什么？",
    "葛底斯堡演说是在哪一天发表的？",
    "独立宣言说人人生而平等怎么写？",
    "论语己所不欲怎么说？",
    "宪法参议院怎么组成？",
    "众议院任期写的是几年？",
    "参议员任期写的是几年？",
    "普查表缅因人口是多少？",
    "普查表纽约人口是多少？",
    "权利法案里臣民权利相关怎么写？",
    "音箱无线距离是多少？",
    "音箱手册播放方式里不用无线的有哪些？",
    "装箱/包装说明里防潮要点是什么？",
    "宪法里副总统在参议院角色是什么？",
    "Tell-Tale Heart 老先生眼睛什么颜色？",
    "麦琪的礼物结尾两件礼物是什么？",
    "春晓处处闻啼鸟前面一句？",
    "静夜思床前是什么？",
    "论语有朋自远方来怎么说？",
    "葛底斯堡 of the people 那句完整怎么写？",
    "独立宣言 Life Liberty 后面是什么？",
    "宪法 Article II 总统相关任期原文？",
    "普查表特拉华人口？",
    "权利法案 1689 扫描页主题是什么？",
    "音箱产品型号在手册哪里？",
    "防潮剂除了干燥剂还提到什么？",
    "chinook notes 里双吉他相关原句？",
    "宪法 House of Representatives 年龄？",
    "宪法 Senate 年龄？",
    "春晓夜来风雨声，花落知多少？是否在图里？",
    "静夜思思故乡那句？",
    "麦琪的礼物 1.87 美元出现在哪？",
    "Tell-Tale Heart disease 怎么写？",
    "葛底斯堡 four score 怎么写？",
    "论语不亦说乎怎么写？",
    "独立宣言 pursuit of Happiness？",
    "音箱充电时长手册怎么写？",
    "干燥剂放置位置手册原句？",
    "宪法四年任期原句在哪一页附近？",
    "1790 佛蒙特 85,425？",
    "美国总人口 3,929,214 在表里吗？",
    "宾夕法尼亚 434,373？",
    "常备军原文是否含 standing army？",
    "三人行必有我师焉？",
    "己所不欲勿施于人？",
    "处处闻啼鸟？",
    "低头思故乡？",
    "vulture eye？",
    "pale blue eye？",
    "twenty-one dollars 表链？",
    "Term of four Years？",
    "two Senators from each State？",
    "Age of twenty five Years 众议院？",
    "Age of thirty Years 参议院？",
    "government of the people？",
    "all men are created equal？",
]

OUT_DIR = Path(__file__).resolve().parent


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


def mean_stdev(values: list[float]) -> dict:
    if not values:
        return {"mean": None, "stdev": None, "min": None, "max": None, "n": 0, "median": None}
    if len(values) == 1:
        v = round(values[0], 1)
        return {"mean": v, "stdev": 0.0, "min": v, "max": v, "n": 1, "median": v}
    return {
        "mean": round(statistics.fmean(values), 1),
        "stdev": round(statistics.stdev(values), 1),
        "min": round(min(values), 1),
        "max": round(max(values), 1),
        "n": len(values),
        "median": round(statistics.median(values), 1),
    }


def post_rag(question: str, idx: int, timeout: float = 180.0, skip_cache: bool = False) -> dict:
    body = json.dumps({"question": question}, ensure_ascii=False).encode("utf-8")
    xff = f"10.55.{(idx // 250) % 250}.{(idx % 250) + 1}"
    headers = {
        "Content-Type": "application/json",
        "X-Forwarded-For": xff,
        "Cache-Control": "no-cache",
    }
    if skip_cache:
        headers["X-MDA-Skip-Embed-Cache"] = "1"
    req = urllib.request.Request(
        RAG,
        data=body,
        headers=headers,
        method="POST",
    )
    started = time.perf_counter()
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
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
                "error": None if ok else (data.get("error") or payload.get("message") or "fail"),
                "question": question[:80],
            }
    except urllib.error.HTTPError as ex:
        return {
            "ok": False,
            "http": ex.code,
            "ms": round((time.perf_counter() - started) * 1000, 1),
            "error": ex.read().decode("utf-8", errors="replace")[:200],
            "question": question[:80],
        }
    except Exception as ex:
        return {
            "ok": False,
            "http": None,
            "ms": round((time.perf_counter() - started) * 1000, 1),
            "error": str(ex)[:200],
            "question": question[:80],
        }


def summarize(rows: list[dict], concurrency: int, mode: str) -> dict:
    latencies = [r["ms"] for r in rows]
    ok = sum(1 for r in rows if r.get("ok"))
    emb = [r["embeddingMs"] for r in rows if isinstance(r.get("embeddingMs"), (int, float))]
    ret = [r["retrievalMs"] for r in rows if isinstance(r.get("retrievalMs"), (int, float))]
    llm = [r["llmMs"] for r in rows if isinstance(r.get("llmMs"), (int, float))]
    return {
        "mode": mode,
        "concurrency": concurrency,
        "samples": len(rows),
        "ok": ok,
        "failed": len(rows) - ok,
        "errorRate": round((len(rows) - ok) / len(rows), 4) if rows else None,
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


def run_wave(questions: list[str], concurrency: int, mode: str, skip_cache: bool) -> dict:
    rows: list[dict] = []
    lock = threading.Lock()

    def one(i: int) -> None:
        item = post_rag(questions[i], i, skip_cache=skip_cache)
        with lock:
            rows.append(item)

    wall0 = time.perf_counter()
    with ThreadPoolExecutor(max_workers=concurrency) as pool:
        futs = [pool.submit(one, i) for i in range(len(questions))]
        for fut in as_completed(futs):
            fut.result()
    wall = time.perf_counter() - wall0
    summary = summarize(rows, concurrency, mode)
    summary["wallSeconds"] = round(wall, 3)
    summary["okRps"] = round(summary["ok"] / wall, 3) if wall else None
    return summary


def cold_questions(n: int, round_idx: int, concurrency: int) -> list[str]:
    # Rotate by round and concurrency so later levels do not reuse earlier texts
    # within the same process (which would warm the in-memory query-vector cache).
    out = []
    base = round_idx * 31 + concurrency * 13
    for i in range(n):
        out.append(COLD_POOL[(i + base) % len(COLD_POOL)])
    return out


def run_cold_level(concurrency: int, samples: int, round_idx: int) -> dict:
    qs = cold_questions(samples, round_idx, concurrency)
    return run_wave(qs, concurrency, "cold", skip_cache=True)


def run_hot_level(concurrency: int, samples: int) -> dict:
    for _ in range(5):
        post_rag(HOT_Q, 0, skip_cache=False)
    qs = [HOT_Q for _ in range(samples)]
    return run_wave(qs, concurrency, "hot", skip_cache=False)


def aggregate(rounds: list[dict], mode: str) -> list[dict]:
    by_c: dict[int, list[dict]] = {}
    for rnd in rounds:
        for item in rnd.get(mode) or []:
            by_c.setdefault(item["concurrency"], []).append(item)
    out = []
    for c, items in sorted(by_c.items()):
        out.append(
            {
                "mode": mode,
                "concurrency": c,
                "rounds": len(items),
                "p50Ms": mean_stdev([x["p50Ms"] for x in items if x.get("p50Ms") is not None]),
                "p95Ms": mean_stdev([x["p95Ms"] for x in items if x.get("p95Ms") is not None]),
                "embeddingP95Ms": mean_stdev(
                    [x["embeddingP95Ms"] for x in items if x.get("embeddingP95Ms") is not None]
                ),
                "retrievalP95Ms": mean_stdev(
                    [x["retrievalP95Ms"] for x in items if x.get("retrievalP95Ms") is not None]
                ),
                "llmP95Ms": mean_stdev([x["llmP95Ms"] for x in items if x.get("llmP95Ms") is not None]),
                "errorRate": mean_stdev([x["errorRate"] for x in items if x.get("errorRate") is not None]),
                "okSum": sum(x.get("ok") or 0 for x in items),
                "sampleSum": sum(x.get("samples") or 0 for x in items),
                "perRound": [
                    {
                        "p50Ms": x.get("p50Ms"),
                        "p95Ms": x.get("p95Ms"),
                        "embeddingP95Ms": x.get("embeddingP95Ms"),
                        "llmP95Ms": x.get("llmP95Ms"),
                        "errorRate": x.get("errorRate"),
                        "ok": x.get("ok"),
                        "samples": x.get("samples"),
                    }
                    for x in items
                ],
            }
        )
    return out


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--tag", required=True, help="before | after | label")
    parser.add_argument("--rounds", type=int, default=3)
    parser.add_argument("--levels", default="10,20,40,60")
    parser.add_argument("--samples", type=int, default=60, help="requests per level per round")
    parser.add_argument("--skip-hot", action="store_true")
    parser.add_argument("--skip-cold", action="store_true")
    args = parser.parse_args()
    levels = [int(x) for x in args.levels.split(",") if x.strip()]

    report = {
        "tag": args.tag,
        "endpoint": RAG,
        "startedAt": time.strftime("%Y-%m-%dT%H:%M:%S"),
        "rounds": args.rounds,
        "levels": levels,
        "samplesPerLevel": args.samples,
        "note": (
            "Cold and hot are separate. Cold uses unique question strings so embedding "
            "cache cannot help. Hot warms then repeats one question. /api/rag/ask avoids "
            "SQL intent misrouting. Higher sample count reduces single-outlier p95 bias."
        ),
        "roundDetails": [],
    }

    for r in range(1, args.rounds + 1):
        print(f"=== {args.tag} round {r}/{args.rounds} ===", flush=True)
        detail = {"round": r, "cold": [], "hot": []}
        if not args.skip_cold:
            for c in levels:
                samples = max(args.samples, c)
                item = run_cold_level(c, samples, r)
                detail["cold"].append(item)
                print(
                    f"cold c={c:3d} n={item['samples']} ok={item['ok']} "
                    f"p50={item['p50Ms']} p95={item['p95Ms']} "
                    f"embP95={item['embeddingP95Ms']} llmP95={item['llmP95Ms']}",
                    flush=True,
                )
                time.sleep(3)
        if not args.skip_hot:
            for c in levels:
                samples = max(args.samples, c)
                item = run_hot_level(c, samples)
                detail["hot"].append(item)
                print(
                    f"hot  c={c:3d} n={item['samples']} ok={item['ok']} "
                    f"p50={item['p50Ms']} p95={item['p95Ms']} "
                    f"embP95={item['embeddingP95Ms']} llmP95={item['llmP95Ms']}",
                    flush=True,
                )
                time.sleep(3)
        report["roundDetails"].append(detail)
        time.sleep(5)

    report["coldSummary"] = aggregate(report["roundDetails"], "cold")
    report["hotSummary"] = aggregate(report["roundDetails"], "hot")
    report["finishedAt"] = time.strftime("%Y-%m-%dT%H:%M:%S")
    out = OUT_DIR / f"cold-hot-{args.tag}.json"
    out.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print("wrote", out, flush=True)
    print(json.dumps({"coldSummary": report["coldSummary"], "hotSummary": report["hotSummary"]}, ensure_ascii=False, indent=2), flush=True)


if __name__ == "__main__":
    main()
