"""One /api/nl2sql call while the model endpoint accepts and never answers."""

import json
import time
import urllib.request
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

BODY = json.dumps({"question": "有多少位艺术家？"}, ensure_ascii=False).encode("utf-8")
request = urllib.request.Request(
    "http://127.0.0.1:8080/api/nl2sql",
    data=BODY,
    headers={"Content-Type": "application/json"},
    method="POST",
)
started = time.perf_counter()
with urllib.request.urlopen(request, timeout=80) as response:
    payload = json.loads(response.read().decode("utf-8"))
elapsed = round((time.perf_counter() - started) * 1000)
data = payload.get("data") or {}
report = stamp({
    "elapsedMs": elapsed,
    "http": response.status,
    "success": payload.get("success"),
    "error": data.get("error"),
    "linkedTables": data.get("linkedTables"),
    "note": "LLM_BASE_URL pointed at a local port that accepts and does not answer. The client timeout stays 60 seconds.",
}, {"split": "dev"})
out = Path(__file__).resolve().parent / "timeout-results.json"
out.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
print(json.dumps({"elapsedMs": elapsed, "error": data.get("error"), "success": payload.get("success")}, ensure_ascii=False), flush=True)
