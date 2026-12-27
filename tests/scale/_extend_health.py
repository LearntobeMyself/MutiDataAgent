import json
from pathlib import Path

import run_stress_ladder as s

report = json.loads(Path("stress-ladder-results.json").read_text(encoding="utf-8"))
extra = [1200, 1600, 2000]
print("HEALTH high", extra, flush=True)
for c in extra:
    item = s.run_health_level(c, c)
    report["health"].append(item)
    print(
        f"health c={c:4d} n={item['requests']:4d} "
        f"p50={item['p50Ms']} p95={item['p95Ms']} p99={item['p99Ms']} "
        f"rps={item['throughputRps']} err={item['errorRate']}",
        flush=True,
    )

base = report["health"][0]["p95Ms"]
peak = max(report["health"], key=lambda x: x.get("throughputRps") or 0)
report["healthPeakThroughput"] = {
    "concurrency": peak["concurrency"],
    "rps": peak["throughputRps"],
    "p95Ms": peak["p95Ms"],
}
report["healthCliff"] = s.cliff(report["health"], base, 2.0)
report["healthHardCliff"] = s.cliff(report["health"], base, 5.0)

thr_cliff = None
for item in report["health"]:
    if item["concurrency"] >= peak["concurrency"] and item["throughputRps"] < peak["throughputRps"] * 0.8:
        thr_cliff = {
            "concurrency": item["concurrency"],
            "rps": item["throughputRps"],
            "peakRps": peak["throughputRps"],
            "dropPct": round((1 - item["throughputRps"] / peak["throughputRps"]) * 100, 1),
        }
        break
report["healthThroughputDrop20"] = thr_cliff

Path("stress-ladder-results.json").write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
print(
    json.dumps(
        {
            "peak": report["healthPeakThroughput"],
            "thrDrop": thr_cliff,
            "cliff": report["healthCliff"],
            "hard": report["healthHardCliff"],
        },
        ensure_ascii=False,
        indent=2,
    ),
    flush=True,
)
