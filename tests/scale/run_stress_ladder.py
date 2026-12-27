"""Concurrency ladder for /api/health and /api/ask.

Finds when latency climbs and where concurrent ask capacity breaks.
Ask workers use distinct X-Forwarded-For so the IP rate limit does not
mask Tomcat / pool / LLM capacity. The configured ask rate limit is still
recorded in the report.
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

ROOT = Path(__file__).resolve().parent
OUT = ROOT / "stress-ladder-results.json"
HEALTH = "http://127.0.0.1:8080/api/health"
ASK = "http://127.0.0.1:8080/api/ask"
QUESTION = "有多少位艺术家？"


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


def summarize(latencies: list[float], statuses: list[int | None], errors: list[str], wall: float) -> dict:
    ok = sum(1 for s in statuses if s == 200)
    rate_limited = sum(1 for s in statuses if s == 429)
    failed = len(statuses) - ok
    return {
        "requests": len(statuses),
        "ok": ok,
        "failed": failed,
        "rateLimited429": rate_limited,
        "errorRate": round(failed / len(statuses), 4) if statuses else None,
        "wallSeconds": round(wall, 3),
        "throughputRps": round(len(statuses) / wall, 3) if wall else None,
        "okRps": round(ok / wall, 3) if wall else None,
        "p50Ms": percentile(latencies, 50),
        "p95Ms": percentile(latencies, 95),
        "p99Ms": percentile(latencies, 99),
        "maxMs": round(max(latencies), 1) if latencies else None,
        "meanMs": round(statistics.fmean(latencies), 1) if latencies else None,
        "sampleErrors": errors[:8],
    }


def get_health(timeout: float = 30.0) -> tuple[int | None, float, str | None]:
    started = time.perf_counter()
    try:
        with urllib.request.urlopen(HEALTH, timeout=timeout) as resp:
            resp.read()
            return resp.status, (time.perf_counter() - started) * 1000, None
    except urllib.error.HTTPError as ex:
        return ex.code, (time.perf_counter() - started) * 1000, f"HTTP {ex.code}"
    except Exception as ex:
        return None, (time.perf_counter() - started) * 1000, str(ex)[:200]


def post_ask(xff: str, timeout: float = 180.0) -> tuple[int | None, float, str | None, dict]:
    body = json.dumps(
        {
            "question": QUESTION,
            "sessionId": f"stress-{uuid.uuid4()}",
            "requestId": str(uuid.uuid4()),
        },
        ensure_ascii=False,
    ).encode("utf-8")
    req = urllib.request.Request(
        ASK,
        data=body,
        headers={
            "Content-Type": "application/json",
            "X-Forwarded-For": xff,
        },
        method="POST",
    )
    started = time.perf_counter()
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            payload = json.loads(resp.read().decode("utf-8"))
            ms = (time.perf_counter() - started) * 1000
            data = payload.get("data") or {}
            result = data.get("result") or {}
            ok = (
                resp.status == 200
                and payload.get("success") is True
                and data.get("intent") == "SQL"
                and result.get("rowCount") == 1
            )
            err = None if ok else (data.get("error") or payload.get("message") or "business-fail")
            return resp.status if ok else (resp.status if resp.status != 200 else 500), ms, err, {
                "intent": data.get("intent"),
                "answer": str(data.get("answer") or "")[:80],
            }
    except urllib.error.HTTPError as ex:
        body_txt = ex.read().decode("utf-8", errors="replace")[:200]
        return ex.code, (time.perf_counter() - started) * 1000, body_txt, {}
    except Exception as ex:
        return None, (time.perf_counter() - started) * 1000, str(ex)[:200], {}


def run_health_level(concurrency: int, total: int) -> dict:
    latencies: list[float] = []
    statuses: list[int | None] = []
    errors: list[str] = []
    lock = threading.Lock()

    def one(_: int) -> None:
        status, ms, err = get_health()
        with lock:
            statuses.append(status)
            latencies.append(ms)
            if err:
                errors.append(err)

    wall0 = time.perf_counter()
    with ThreadPoolExecutor(max_workers=concurrency) as pool:
        list(pool.map(one, range(total)))
    wall = time.perf_counter() - wall0
    summary = summarize(latencies, statuses, errors, wall)
    summary["concurrency"] = concurrency
    summary["endpoint"] = "GET /api/health"
    return summary


def run_ask_level(concurrency: int, requests_per_worker: int = 1) -> dict:
    latencies: list[float] = []
    statuses: list[int | None] = []
    errors: list[str] = []
    lock = threading.Lock()
    total = concurrency * requests_per_worker

    def one(idx: int) -> None:
        xff = f"10.66.{(idx // 250) % 250}.{(idx % 250) + 1}"
        status, ms, err, _meta = post_ask(xff)
        with lock:
            statuses.append(status)
            latencies.append(ms)
            if err:
                errors.append(f"{status}:{err}")

    wall0 = time.perf_counter()
    with ThreadPoolExecutor(max_workers=concurrency) as pool:
        futs = [pool.submit(one, i) for i in range(total)]
        for fut in as_completed(futs):
            fut.result()
    wall = time.perf_counter() - wall0
    summary = summarize(latencies, statuses, errors, wall)
    summary["concurrency"] = concurrency
    summary["requestsPerWorker"] = requests_per_worker
    summary["endpoint"] = "POST /api/ask"
    summary["question"] = QUESTION
    summary["bypassedIpRateLimit"] = True
    return summary


def cliff(levels: list[dict], baseline_p95: float | None, factor: float = 2.0) -> dict | None:
    if not baseline_p95 or baseline_p95 <= 0:
        return None
    for item in levels:
        p95 = item.get("p95Ms")
        err = item.get("errorRate") or 0
        if p95 is not None and (p95 >= baseline_p95 * factor or err >= 0.05):
            return {
                "concurrency": item["concurrency"],
                "p95Ms": p95,
                "baselineP95Ms": baseline_p95,
                "ratio": round(p95 / baseline_p95, 2),
                "errorRate": err,
                "reason": "error_rate>=5%" if err >= 0.05 else f"p95>={factor}x baseline",
            }
    return None


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--health-only", action="store_true")
    parser.add_argument("--ask-only", action="store_true")
    parser.add_argument("--ask-max", type=int, default=20, help="max concurrent ask workers")
    args = parser.parse_args()

    report: dict = {
        "startedAt": time.strftime("%Y-%m-%dT%H:%M:%S"),
        "note": (
            "Health measures servlet/cache capacity. Ask uses distinct X-Forwarded-For "
            "to measure app/LLM/DB concurrency beyond the 60/min IP rate limit."
        ),
        "configuredAskRateLimit": {"capacity": 60, "windowSeconds": 60},
        "health": [],
        "ask": [],
    }

    if not args.ask_only:
        # warm cache
        for _ in range(20):
            get_health()
        health_levels = [1, 10, 25, 50, 100, 200, 400, 800]
        print("HEALTH ladder", health_levels, flush=True)
        for c in health_levels:
            total = max(200, c * 2) if c < 100 else max(400, c)
            item = run_health_level(c, total)
            report["health"].append(item)
            print(
                f"health c={c:4d} n={item['requests']:4d} "
                f"p50={item['p50Ms']} p95={item['p95Ms']} p99={item['p99Ms']} "
                f"rps={item['throughputRps']} err={item['errorRate']}",
                flush=True,
            )
        base = report["health"][0]["p95Ms"] if report["health"] else None
        report["healthCliff"] = cliff(report["health"], base, factor=2.0)
        report["healthHardCliff"] = cliff(report["health"], base, factor=5.0)

    if not args.health_only:
        # warm one ask
        status, ms, err, meta = post_ask("10.66.0.1")
        print(f"ask warm status={status} ms={ms:.0f} err={err} meta={meta}", flush=True)
        ask_levels = [1, 2, 3, 5, 8, 10, 15]
        ask_levels = [c for c in ask_levels if c <= args.ask_max]
        if args.ask_max not in ask_levels:
            ask_levels.append(args.ask_max)
        print("ASK ladder", ask_levels, flush=True)
        for c in ask_levels:
            item = run_ask_level(c, requests_per_worker=1)
            report["ask"].append(item)
            print(
                f"ask c={c:3d} n={item['requests']:3d} "
                f"p50={item['p50Ms']} p95={item['p95Ms']} max={item['maxMs']} "
                f"okRps={item['okRps']} err={item['errorRate']} 429={item['rateLimited429']}",
                flush=True,
            )
            # brief cooldown so LLM / pools recover between steps
            time.sleep(3)
        base = report["ask"][0]["p95Ms"] if report["ask"] else None
        report["askCliff"] = cliff(report["ask"], base, factor=2.0)
        report["askHardCliff"] = cliff(report["ask"], base, factor=3.0)
        # first level with any failure, or errorRate >= 10%
        limit = None
        for item in report["ask"]:
            if (item.get("failed") or 0) > 0 or (item.get("errorRate") or 0) >= 0.1:
                limit = {
                    "concurrency": item["concurrency"],
                    "failed": item["failed"],
                    "errorRate": item["errorRate"],
                    "p95Ms": item["p95Ms"],
                }
                break
        report["askFailureOnset"] = limit

    report["finishedAt"] = time.strftime("%Y-%m-%dT%H:%M:%S")
    OUT.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print("wrote", OUT, flush=True)
    print(json.dumps({
        "healthCliff": report.get("healthCliff"),
        "healthHardCliff": report.get("healthHardCliff"),
        "askCliff": report.get("askCliff"),
        "askHardCliff": report.get("askHardCliff"),
        "askFailureOnset": report.get("askFailureOnset"),
    }, ensure_ascii=False, indent=2), flush=True)


if __name__ == "__main__":
    main()
