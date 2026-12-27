import json
import time
from pathlib import Path

from _extend_ask_hard import run_rag_level
import run_stress_ladder as s

OUT = Path("stress-ladder-results.json")
report = json.loads(OUT.read_text(encoding="utf-8"))

# confirm health
status, ms, err = s.get_health()
print(f"health status={status} ms={ms:.1f} err={err}", flush=True)
if status != 200:
    raise SystemExit("API not healthy")

rag = []
for c in [1, 5, 10, 15, 20]:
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
base = rag[0]["p95Ms"] if rag else None
report["ragCliff"] = s.cliff(rag, base, 2.0)
limit = None
for item in rag:
    if (item.get("failed") or 0) > 0 or (item.get("errorRate") or 0) >= 0.1:
        limit = {
            "concurrency": item["concurrency"],
            "failed": item["failed"],
            "errorRate": item["errorRate"],
            "p95Ms": item["p95Ms"],
        }
        break
report["ragFailureOnset"] = limit
peak = max(rag, key=lambda x: x.get("okRps") or 0)
report["ragPeakOkRps"] = {
    "concurrency": peak["concurrency"],
    "okRps": peak["okRps"],
    "p95Ms": peak["p95Ms"],
}
report["askProcessNote"] = (
    "At concurrency 120 SQL asks, clients saw WinError 10054 connection resets "
    "and the Spring Boot process restarted (new PID listening on :8080)."
)
report["finishedAt"] = time.strftime("%Y-%m-%dT%H:%M:%S")
OUT.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
print(
    json.dumps(
        {
            "ragCliff": report["ragCliff"],
            "ragFailureOnset": report["ragFailureOnset"],
            "ragPeakOkRps": report["ragPeakOkRps"],
        },
        ensure_ascii=False,
        indent=2,
    ),
    flush=True,
)
