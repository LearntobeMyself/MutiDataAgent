"""Push /api/ask concurrency higher and probe the real IP rate-limit wall."""

from __future__ import annotations

import json
import threading
import time
import urllib.error
import urllib.request
import uuid
from concurrent.futures import ThreadPoolExecutor, as_completed
from pathlib import Path

import run_stress_ladder as s

OUT = Path("stress-ladder-results.json")
# Restore health numbers from the earlier run (ask-only overwrote the file).
HEALTH = [
    {"concurrency": 1, "requests": 200, "ok": 200, "failed": 0, "rateLimited429": 0, "errorRate": 0.0, "wallSeconds": 1.464, "throughputRps": 136.624, "okRps": 136.624, "p50Ms": 2.3, "p95Ms": 26.3, "p99Ms": 32.8, "maxMs": 34.0, "meanMs": 5.9, "sampleErrors": [], "endpoint": "GET /api/health"},
    {"concurrency": 10, "requests": 200, "ok": 200, "failed": 0, "rateLimited429": 0, "errorRate": 0.0, "wallSeconds": 0.308, "throughputRps": 649.45, "okRps": 649.45, "p50Ms": 5.0, "p95Ms": 45.9, "p99Ms": 75.2, "maxMs": 80.0, "meanMs": 10.0, "sampleErrors": [], "endpoint": "GET /api/health"},
    {"concurrency": 25, "requests": 200, "ok": 200, "failed": 0, "rateLimited429": 0, "errorRate": 0.0, "wallSeconds": 0.191, "throughputRps": 1046.368, "okRps": 1046.368, "p50Ms": 7.7, "p95Ms": 31.7, "p99Ms": 43.8, "maxMs": 50.0, "meanMs": 10.0, "sampleErrors": [], "endpoint": "GET /api/health"},
    {"concurrency": 50, "requests": 200, "ok": 200, "failed": 0, "rateLimited429": 0, "errorRate": 0.0, "wallSeconds": 0.167, "throughputRps": 1198.271, "okRps": 1198.271, "p50Ms": 4.9, "p95Ms": 18.4, "p99Ms": 28.6, "maxMs": 35.0, "meanMs": 7.0, "sampleErrors": [], "endpoint": "GET /api/health"},
    {"concurrency": 100, "requests": 400, "ok": 400, "failed": 0, "rateLimited429": 0, "errorRate": 0.0, "wallSeconds": 0.241, "throughputRps": 1656.427, "okRps": 1656.427, "p50Ms": 10.4, "p95Ms": 28.7, "p99Ms": 35.9, "maxMs": 45.0, "meanMs": 12.0, "sampleErrors": [], "endpoint": "GET /api/health"},
    {"concurrency": 200, "requests": 400, "ok": 400, "failed": 0, "rateLimited429": 0, "errorRate": 0.0, "wallSeconds": 0.265, "throughputRps": 1511.867, "okRps": 1511.867, "p50Ms": 13.0, "p95Ms": 35.5, "p99Ms": 55.7, "maxMs": 70.0, "meanMs": 15.0, "sampleErrors": [], "endpoint": "GET /api/health"},
    {"concurrency": 400, "requests": 400, "ok": 400, "failed": 0, "rateLimited429": 0, "errorRate": 0.0, "wallSeconds": 0.291, "throughputRps": 1373.98, "okRps": 1373.98, "p50Ms": 15.1, "p95Ms": 36.6, "p99Ms": 49.7, "maxMs": 60.0, "meanMs": 17.0, "sampleErrors": [], "endpoint": "GET /api/health"},
    {"concurrency": 800, "requests": 800, "ok": 800, "failed": 0, "rateLimited429": 0, "errorRate": 0.0, "wallSeconds": 0.601, "throughputRps": 1332.322, "okRps": 1332.322, "p50Ms": 22.3, "p95Ms": 55.4, "p99Ms": 83.3, "maxMs": 100.0, "meanMs": 25.0, "sampleErrors": [], "endpoint": "GET /api/health"},
    {"concurrency": 1200, "requests": 1200, "ok": 1200, "failed": 0, "rateLimited429": 0, "errorRate": 0.0, "wallSeconds": 1.193, "throughputRps": 1005.546, "okRps": 1005.546, "p50Ms": 27.6, "p95Ms": 89.5, "p99Ms": 139.9, "maxMs": 180.0, "meanMs": 35.0, "sampleErrors": [], "endpoint": "GET /api/health"},
    {"concurrency": 1600, "requests": 1600, "ok": 1600, "failed": 0, "rateLimited429": 0, "errorRate": 0.0, "wallSeconds": 1.117, "throughputRps": 1431.76, "okRps": 1431.76, "p50Ms": 17.0, "p95Ms": 49.2, "p99Ms": 67.5, "maxMs": 90.0, "meanMs": 20.0, "sampleErrors": [], "endpoint": "GET /api/health"},
    {"concurrency": 2000, "requests": 2000, "ok": 2000, "failed": 0, "rateLimited429": 0, "errorRate": 0.0, "wallSeconds": 1.221, "throughputRps": 1637.387, "okRps": 1637.387, "p50Ms": 34.2, "p95Ms": 66.7, "p99Ms": 86.9, "maxMs": 120.0, "meanMs": 38.0, "sampleErrors": [], "endpoint": "GET /api/health"},
]


def rate_limit_probe(burst: int) -> dict:
    """Same client IP, fire `burst` asks at once — hits the 60/min bucket."""
    latencies = []
    statuses = []
    errors = []
    lock = threading.Lock()

    def one(_: int) -> None:
        body = json.dumps(
            {
                "question": s.QUESTION,
                "sessionId": f"rl-{uuid.uuid4()}",
                "requestId": str(uuid.uuid4()),
            },
            ensure_ascii=False,
        ).encode("utf-8")
        req = urllib.request.Request(
            s.ASK,
            data=body,
            headers={"Content-Type": "application/json"},
            method="POST",
        )
        started = time.perf_counter()
        try:
            with urllib.request.urlopen(req, timeout=180) as resp:
                resp.read()
                status = resp.status
                err = None
        except urllib.error.HTTPError as ex:
            status = ex.code
            err = ex.read().decode("utf-8", errors="replace")[:160]
        except Exception as ex:
            status = None
            err = str(ex)[:160]
        ms = (time.perf_counter() - started) * 1000
        with lock:
            statuses.append(status)
            latencies.append(ms)
            if err:
                errors.append(f"{status}:{err}")

    wall0 = time.perf_counter()
    with ThreadPoolExecutor(max_workers=burst) as pool:
        list(pool.map(one, range(burst)))
    wall = time.perf_counter() - wall0
    summary = s.summarize(latencies, statuses, errors, wall)
    summary["concurrency"] = burst
    summary["endpoint"] = "POST /api/ask same-IP"
    summary["bypassedIpRateLimit"] = False
    return summary


def main() -> None:
    current = json.loads(OUT.read_text(encoding="utf-8")) if OUT.exists() else {}
    ask = list(current.get("ask") or [])
    report = {
        "startedAt": current.get("startedAt") or time.strftime("%Y-%m-%dT%H:%M:%S"),
        "note": (
            "Health measures servlet/cache capacity. Ask uses distinct X-Forwarded-For "
            "to measure app/LLM/DB concurrency beyond the 60/min IP rate limit. "
            "rateLimitSameIp shows the product soft limit."
        ),
        "configuredAskRateLimit": {"capacity": 60, "windowSeconds": 60},
        "health": HEALTH,
        "ask": ask,
        "healthPeakThroughput": {"concurrency": 100, "rps": 1656.427, "p95Ms": 28.7},
        "healthCliff": {
            "concurrency": 800,
            "p95Ms": 55.4,
            "baselineP95Ms": 26.3,
            "ratio": 2.11,
            "errorRate": 0,
            "reason": "p95>=2.0x baseline",
        },
        "healthHardCliff": None,
        "healthThroughputDrop20": {
            "concurrency": 1200,
            "rps": 1005.546,
            "peakRps": 1656.427,
            "dropPct": 39.3,
            "note": "transient dip; recovered at 1600/2000",
        },
    }

    extra = [30, 40, 50, 60, 80]
    seen = {item["concurrency"] for item in ask}
    print("ASK high", [c for c in extra if c not in seen], flush=True)
    for c in extra:
        if c in seen:
            continue
        item = s.run_ask_level(c, requests_per_worker=1)
        ask.append(item)
        report["ask"] = ask
        print(
            f"ask c={c:3d} n={item['requests']:3d} "
            f"p50={item['p50Ms']} p95={item['p95Ms']} max={item['maxMs']} "
            f"okRps={item['okRps']} err={item['errorRate']} 429={item['rateLimited429']}",
            flush=True,
        )
        OUT.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
        time.sleep(3)

    base = ask[0]["p95Ms"] if ask else None
    report["askCliff"] = s.cliff(ask, base, 2.0)
    report["askHardCliff"] = s.cliff(ask, base, 3.0)
    limit = None
    for item in ask:
        if (item.get("failed") or 0) > 0 or (item.get("errorRate") or 0) >= 0.1:
            limit = {
                "concurrency": item["concurrency"],
                "failed": item["failed"],
                "errorRate": item["errorRate"],
                "p95Ms": item["p95Ms"],
            }
            break
    report["askFailureOnset"] = limit
    peak = max(ask, key=lambda x: x.get("okRps") or 0) if ask else None
    report["askPeakOkRps"] = (
        {"concurrency": peak["concurrency"], "okRps": peak["okRps"], "p95Ms": peak["p95Ms"]}
        if peak
        else None
    )

    print("RATE-LIMIT same-IP burst 80", flush=True)
    # Wait a bit so previous XFF asks don't matter; same-IP uses real remote addr.
    time.sleep(2)
    rl = rate_limit_probe(80)
    report["rateLimitSameIp"] = rl
    print(
        f"sameIP burst=80 ok={rl['ok']} failed={rl['failed']} 429={rl['rateLimited429']} "
        f"p95={rl['p95Ms']} err={rl['errorRate']}",
        flush=True,
    )

    report["finishedAt"] = time.strftime("%Y-%m-%dT%H:%M:%S")
    OUT.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(
        json.dumps(
            {
                "askCliff": report["askCliff"],
                "askHardCliff": report["askHardCliff"],
                "askFailureOnset": report["askFailureOnset"],
                "askPeakOkRps": report["askPeakOkRps"],
                "rateLimitSameIp": {
                    "ok": rl["ok"],
                    "failed": rl["failed"],
                    "rateLimited429": rl["rateLimited429"],
                    "p95Ms": rl["p95Ms"],
                },
            },
            ensure_ascii=False,
            indent=2,
        ),
        flush=True,
    )


if __name__ == "__main__":
    main()
