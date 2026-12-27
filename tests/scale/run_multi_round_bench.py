"""Repeat concurrency benches for several rounds and report mean ± stdev.

Rounds are independent cold-ish waves with a short cooldown between them.
Default: 3 rounds of RAG (hot + distinct) and SQL ask bursts.
"""

from __future__ import annotations

import argparse
import json
import statistics
import time
from pathlib import Path

import run_rag_concurrency_bench as rag
import run_stress_ladder as stress

OUT = Path(__file__).resolve().parent / "multi-round-bench-results.json"
LEVELS = [1, 5, 10, 20]
SQL_LEVELS = [1, 5, 20, 50]


def mean_stdev(values: list[float]) -> dict:
    if not values:
        return {"mean": None, "stdev": None, "min": None, "max": None, "n": 0}
    if len(values) == 1:
        return {
            "mean": round(values[0], 1),
            "stdev": 0.0,
            "min": round(values[0], 1),
            "max": round(values[0], 1),
            "n": 1,
        }
    return {
        "mean": round(statistics.fmean(values), 1),
        "stdev": round(statistics.stdev(values), 1),
        "min": round(min(values), 1),
        "max": round(max(values), 1),
        "n": len(values),
    }


def aggregate(rounds: list[dict], series: str) -> list[dict]:
    by_c: dict[int, list[dict]] = {}
    for report in rounds:
        for item in report.get(series) or []:
            by_c.setdefault(item["concurrency"], []).append(item)
    out = []
    for concurrency, items in sorted(by_c.items()):
        p95s = [x["p95Ms"] for x in items if x.get("p95Ms") is not None]
        p50s = [x["p50Ms"] for x in items if x.get("p50Ms") is not None]
        errs = [x["errorRate"] for x in items if x.get("errorRate") is not None]
        oks = [x["ok"] for x in items if x.get("ok") is not None]
        reqs = [x["requests"] for x in items if x.get("requests") is not None]
        out.append(
            {
                "concurrency": concurrency,
                "rounds": len(items),
                "p50Ms": mean_stdev(p50s),
                "p95Ms": mean_stdev(p95s),
                "errorRate": mean_stdev([e * 1000 for e in errs]) if errs else mean_stdev([]),
                "errorRateNote": "mean/stdev of errorRate*1000 for readability; divide by 1000",
                "okSum": sum(oks) if oks else 0,
                "requestSum": sum(reqs) if reqs else 0,
                "perRound": [
                    {
                        "p50Ms": x.get("p50Ms"),
                        "p95Ms": x.get("p95Ms"),
                        "errorRate": x.get("errorRate"),
                        "ok": x.get("ok"),
                        "requests": x.get("requests"),
                    }
                    for x in items
                ],
            }
        )
        # fix errorRate aggregation properly
        out[-1]["errorRate"] = mean_stdev(errs)
        del out[-1]["errorRateNote"]
    return out


def run_sql_level(concurrency: int) -> dict:
    return stress.run_ask_level(concurrency, requests_per_worker=1)


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--rounds", type=int, default=3)
    parser.add_argument("--levels", default="1,5,10,20")
    parser.add_argument("--sql-levels", default="1,5,20,50")
    parser.add_argument("--skip-sql", action="store_true")
    parser.add_argument("--skip-rag", action="store_true")
    args = parser.parse_args()
    levels = [int(x) for x in args.levels.split(",") if x.strip()]
    sql_levels = [int(x) for x in args.sql_levels.split(",") if x.strip()]

    report = {
        "startedAt": time.strftime("%Y-%m-%dT%H:%M:%S"),
        "rounds": args.rounds,
        "levels": levels,
        "sqlLevels": sql_levels,
        "ragRounds": [],
        "sqlRounds": [],
    }

    if not args.skip_rag:
        for r in range(1, args.rounds + 1):
            print(f"=== RAG round {r}/{args.rounds} ===", flush=True)
            one = {
                "round": r,
                "startedAt": time.strftime("%Y-%m-%dT%H:%M:%S"),
                "hot": [],
                "distinct": [],
            }
            for c in levels:
                item = rag.run_level("hot", [rag.HOT], c)
                one["hot"].append(item)
                print(
                    f"r{r} hot c={c:3d} ok={item['ok']}/{item['requests']} "
                    f"p50={item['p50Ms']} p95={item['p95Ms']}",
                    flush=True,
                )
                time.sleep(2)
            for c in levels:
                item = rag.run_level("distinct", rag.DISTINCT, c)
                one["distinct"].append(item)
                print(
                    f"r{r} dist c={c:3d} ok={item['ok']}/{item['requests']} "
                    f"p50={item['p50Ms']} p95={item['p95Ms']}",
                    flush=True,
                )
                time.sleep(2)
            one["finishedAt"] = time.strftime("%Y-%m-%dT%H:%M:%S")
            report["ragRounds"].append(one)
            time.sleep(5)

    if not args.skip_sql:
        for r in range(1, args.rounds + 1):
            print(f"=== SQL round {r}/{args.rounds} ===", flush=True)
            one = {"round": r, "levels": []}
            for c in sql_levels:
                item = run_sql_level(c)
                one["levels"].append(item)
                print(
                    f"r{r} sql c={c:3d} ok={item['ok']}/{item['requests']} "
                    f"p50={item['p50Ms']} p95={item['p95Ms']} err={item['errorRate']}",
                    flush=True,
                )
                time.sleep(2)
            report["sqlRounds"].append(one)
            time.sleep(5)

    report["ragHotSummary"] = aggregate(report["ragRounds"], "hot")
    report["ragDistinctSummary"] = aggregate(report["ragRounds"], "distinct")
    by_c: dict[int, list[dict]] = {}
    for r in report["sqlRounds"]:
        for item in r["levels"]:
            by_c.setdefault(item["concurrency"], []).append(item)
    sql_summary = []
    for concurrency, items in sorted(by_c.items()):
        p95s = [x["p95Ms"] for x in items if x.get("p95Ms") is not None]
        p50s = [x["p50Ms"] for x in items if x.get("p50Ms") is not None]
        errs = [x["errorRate"] for x in items if x.get("errorRate") is not None]
        sql_summary.append(
            {
                "concurrency": concurrency,
                "rounds": len(items),
                "p50Ms": mean_stdev(p50s),
                "p95Ms": mean_stdev(p95s),
                "errorRate": mean_stdev(errs),
                "okSum": sum(x.get("ok") or 0 for x in items),
                "requestSum": sum(x.get("requests") or 0 for x in items),
                "perRound": [
                    {
                        "p50Ms": x.get("p50Ms"),
                        "p95Ms": x.get("p95Ms"),
                        "errorRate": x.get("errorRate"),
                        "ok": x.get("ok"),
                        "requests": x.get("requests"),
                    }
                    for x in items
                ],
            }
        )
    report["sqlSummary"] = sql_summary
    report["finishedAt"] = time.strftime("%Y-%m-%dT%H:%M:%S")
    OUT.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print("wrote", OUT, flush=True)
    print(
        json.dumps(
            {
                "ragHotSummary": report["ragHotSummary"],
                "ragDistinctSummary": report["ragDistinctSummary"],
                "sqlSummary": report["sqlSummary"],
            },
            ensure_ascii=False,
            indent=2,
        ),
        flush=True,
    )


if __name__ == "__main__":
    main()
