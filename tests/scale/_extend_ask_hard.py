"""Keep raising /api/ask concurrency until failures or sharp latency climb."""

from __future__ import annotations

import json
import time
from pathlib import Path

import run_stress_ladder as s

OUT = Path("stress-ladder-results.json")
RAG_Q = "梅雨季防潮要放入什么？"


def run_rag_level(concurrency: int) -> dict:
    # temporarily swap question
    old = s.QUESTION
    s.QUESTION = RAG_Q  # type: ignore[misc]
    try:
        # reuse post_ask but accept RAG success differently
        latencies = []
        statuses = []
        errors = []
        import threading
        from concurrent.futures import ThreadPoolExecutor, as_completed

        lock = threading.Lock()

        def one(idx: int) -> None:
            xff = f"10.77.{(idx // 250) % 250}.{(idx % 250) + 1}"
            import json as _json
            import urllib.error
            import urllib.request
            import uuid

            body = _json.dumps(
                {
                    "question": RAG_Q,
                    "sessionId": f"stress-rag-{uuid.uuid4()}",
                    "requestId": str(uuid.uuid4()),
                },
                ensure_ascii=False,
            ).encode("utf-8")
            req = urllib.request.Request(
                s.ASK,
                data=body,
                headers={"Content-Type": "application/json", "X-Forwarded-For": xff},
                method="POST",
            )
            started = time.perf_counter()
            try:
                with urllib.request.urlopen(req, timeout=180) as resp:
                    payload = _json.loads(resp.read().decode("utf-8"))
                    ms = (time.perf_counter() - started) * 1000
                    data = payload.get("data") or {}
                    ok = resp.status == 200 and payload.get("success") is True and bool(data.get("answer"))
                    status = resp.status if ok else (resp.status if resp.status != 200 else 500)
                    err = None if ok else (data.get("error") or payload.get("message") or "business-fail")
            except urllib.error.HTTPError as ex:
                status = ex.code
                ms = (time.perf_counter() - started) * 1000
                err = ex.read().decode("utf-8", errors="replace")[:160]
            except Exception as ex:
                status = None
                ms = (time.perf_counter() - started) * 1000
                err = str(ex)[:160]
            with lock:
                statuses.append(status)
                latencies.append(ms)
                if err:
                    errors.append(f"{status}:{err}")

        wall0 = time.perf_counter()
        with ThreadPoolExecutor(max_workers=concurrency) as pool:
            futs = [pool.submit(one, i) for i in range(concurrency)]
            for fut in as_completed(futs):
                fut.result()
        wall = time.perf_counter() - wall0
        summary = s.summarize(latencies, statuses, errors, wall)
        summary["concurrency"] = concurrency
        summary["endpoint"] = "POST /api/ask RAG"
        summary["question"] = RAG_Q
        summary["bypassedIpRateLimit"] = True
        return summary
    finally:
        s.QUESTION = old  # type: ignore[misc]


def main() -> None:
    report = json.loads(OUT.read_text(encoding="utf-8"))
    ask = list(report.get("ask") or [])
    seen = {item["concurrency"] for item in ask}
    levels = [100, 120, 150, 200]
    print("ASK hard", [c for c in levels if c not in seen], flush=True)
    for c in levels:
        if c in seen:
            continue
        item = s.run_ask_level(c, requests_per_worker=1)
        ask.append(item)
        report["ask"] = ask
        print(
            f"ask c={c:3d} n={item['requests']:3d} "
            f"p50={item['p50Ms']} p95={item['p95Ms']} max={item['maxMs']} "
            f"okRps={item['okRps']} err={item['errorRate']} 429={item['rateLimited429']} "
            f"samples={item['sampleErrors'][:2]}",
            flush=True,
        )
        OUT.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
        if (item.get("errorRate") or 0) >= 0.2:
            print("stopping ask ladder: errorRate>=20%", flush=True)
            break
        time.sleep(5)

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
    peak = max(ask, key=lambda x: x.get("okRps") or 0)
    report["askPeakOkRps"] = {
        "concurrency": peak["concurrency"],
        "okRps": peak["okRps"],
        "p95Ms": peak["p95Ms"],
    }

    # latency vs concurrency: first level where p95 > 2x median of first 3 levels
    early = [x["p95Ms"] for x in ask if x["concurrency"] <= 10 and x.get("p95Ms")]
    early_med = sorted(early)[len(early) // 2] if early else None
    lat_onset = None
    if early_med:
        for item in ask:
            if item.get("p95Ms") and item["p95Ms"] >= early_med * 2:
                lat_onset = {
                    "concurrency": item["concurrency"],
                    "p95Ms": item["p95Ms"],
                    "earlyMedianP95Ms": early_med,
                    "ratio": round(item["p95Ms"] / early_med, 2),
                }
                break
    report["askLatency2xOnset"] = lat_onset

    print("RAG ladder [1,5,10,20]", flush=True)
    rag = []
    for c in [1, 5, 10, 20]:
        item = run_rag_level(c)
        rag.append(item)
        print(
            f"rag c={c:3d} n={item['requests']:3d} "
            f"p50={item['p50Ms']} p95={item['p95Ms']} max={item['maxMs']} "
            f"okRps={item['okRps']} err={item['errorRate']} samples={item['sampleErrors'][:2]}",
            flush=True,
        )
        time.sleep(3)
    report["rag"] = rag
    rag_base = rag[0]["p95Ms"] if rag else None
    report["ragCliff"] = s.cliff(rag, rag_base, 2.0)
    report["finishedAt"] = time.strftime("%Y-%m-%dT%H:%M:%S")
    OUT.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(
        json.dumps(
            {
                "askCliff": report["askCliff"],
                "askHardCliff": report["askHardCliff"],
                "askFailureOnset": report["askFailureOnset"],
                "askLatency2xOnset": report["askLatency2xOnset"],
                "askPeakOkRps": report["askPeakOkRps"],
                "ragCliff": report["ragCliff"],
                "lastAsk": ask[-1] if ask else None,
            },
            ensure_ascii=False,
            indent=2,
        ),
        flush=True,
    )


if __name__ == "__main__":
    main()
