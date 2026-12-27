"""Five concurrent /api/ask calls for 60 seconds.

Records throughput, error rate, latency, host Java memory, Docker CPU, and
database connection counts. The question is a read-only count.
"""

import json
import subprocess
import threading
import time
import urllib.error
import urllib.request
from pathlib import Path

import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

ROOT = Path(__file__).resolve().parent
RESULTS = ROOT / "concurrency-results.json"
ASK = "http://127.0.0.1:8080/api/ask"
QUESTION = "有多少位艺术家？"
WORKERS = 5
SECONDS = 60


def percentile(samples, percent):
    ordered = sorted(samples)
    if not ordered:
        return None
    if len(ordered) == 1:
        return ordered[0]
    rank = (percent / 100) * (len(ordered) - 1)
    low = int(rank)
    high = min(low + 1, len(ordered) - 1)
    weight = rank - low
    value = ordered[low] * (1 - weight) + ordered[high] * weight
    return round(value, 1)


def post():
    data = json.dumps({"question": QUESTION}, ensure_ascii=False).encode("utf-8")
    request = urllib.request.Request(ASK, data=data, headers={"Content-Type": "application/json"}, method="POST")
    started = time.perf_counter()
    try:
        with urllib.request.urlopen(request, timeout=90) as response:
            payload = json.loads(response.read().decode("utf-8"))
            status = response.status
    except urllib.error.HTTPError as ex:
        body = ex.read().decode("utf-8", errors="replace")
        elapsed = round((time.perf_counter() - started) * 1000)
        return {"ok": False, "http": ex.code, "ms": elapsed, "error": body[:300]}
    except Exception as ex:
        elapsed = round((time.perf_counter() - started) * 1000)
        return {"ok": False, "http": None, "ms": elapsed, "error": str(ex)[:300]}
    elapsed = round((time.perf_counter() - started) * 1000)
    inner = payload.get("data") or {}
    result = inner.get("result") or {}
    ok = payload.get("success") is True and inner.get("intent") == "SQL" and result.get("rowCount") == 1
    return {
        "ok": ok,
        "http": status,
        "ms": elapsed,
        "intent": inner.get("intent"),
        "rowCount": result.get("rowCount"),
        "error": inner.get("error") or result.get("error"),
    }


def worker(deadline, rows, lock):
    while time.perf_counter() < deadline:
        item = post()
        with lock:
            rows.append(item)


def run_cmd(args):
    completed = subprocess.run(args, capture_output=True, text=True, encoding="utf-8", errors="replace", check=False)
    return completed.stdout


def sample_resources():
    docker = run_cmd(["docker", "stats", "--no-stream", "--format", "{{.Name}}\t{{.CPUPerc}}\t{{.MemUsage}}"])
    containers = []
    for line in docker.splitlines():
        parts = line.split("\t")
        if len(parts) == 3 and parts[0].startswith("mda-"):
            containers.append({"name": parts[0], "cpu": parts[1], "memory": parts[2]})
    mysql = run_cmd([
        "docker", "exec", "mda-mysql", "mysql", "-uroot", "-proot", "-N", "-e", "SHOW STATUS LIKE 'Threads_connected'",
    ])
    threads = None
    for line in mysql.splitlines():
        bits = line.split()
        if len(bits) >= 2 and bits[0] == "Threads_connected":
            threads = int(bits[1])
    postgres = run_cmd([
        "docker", "exec", "mda-postgres", "psql", "-U", "postgres", "-d", "mda_vector", "-t", "-A",
        "-c", "SELECT count(*) FROM pg_stat_activity",
    ])
    pg_connections = None
    pg_lines = [line.strip() for line in postgres.splitlines() if line.strip().isdigit()]
    if pg_lines:
        pg_connections = int(pg_lines[-1])
    java = run_cmd([
        "powershell", "-NoProfile", "-Command",
        "Get-Process java -ErrorAction SilentlyContinue | Select-Object Id,WorkingSet64,CPU | ConvertTo-Json -Compress",
    ])
    return {
        "at": time.strftime("%H:%M:%S"),
        "containers": containers,
        "mysqlThreadsConnected": threads,
        "postgresConnections": pg_connections,
        "java": json.loads(java) if java.strip().startswith(("{", "[")) else java.strip(),
    }


def main():
    rows = []
    lock = threading.Lock()
    samples = [sample_resources()]
    started = time.perf_counter()
    deadline = started + SECONDS
    threads = [threading.Thread(target=worker, args=(deadline, rows, lock)) for _ in range(WORKERS)]
    for thread in threads:
        thread.start()
    while any(thread.is_alive() for thread in threads):
        time.sleep(10)
        if any(thread.is_alive() for thread in threads):
            samples.append(sample_resources())
    for thread in threads:
        thread.join()
    samples.append(sample_resources())
    wall = round(time.perf_counter() - started, 3)
    ok = sum(1 for row in rows if row["ok"])
    failed = len(rows) - ok
    latencies = [row["ms"] for row in rows]
    report = stamp({
        "workers": WORKERS,
        "seconds": SECONDS,
        "question": QUESTION,
        "completed": len(rows),
        "success": ok,
        "failed": failed,
        "errorRate": round(failed / len(rows), 4) if rows else None,
        "throughputPerSecond": round(len(rows) / wall, 3) if wall else None,
        "successPerSecond": round(ok / wall, 3) if wall else None,
        "wallSeconds": wall,
        "latencyP50Ms": percentile(latencies, 50),
        "latencyP95Ms": percentile(latencies, 95),
        "resources": samples,
        "failures": [row for row in rows if not row["ok"]][:10],
        "note": "Five workers call /api/ask until 60 seconds. Requests already started are allowed to finish. Error rate is failed divided by completed.",
    }, {"split": "dev"})
    RESULTS.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps({
        "completed": len(rows),
        "success": ok,
        "failed": failed,
        "errorRate": report["errorRate"],
        "throughputPerSecond": report["throughputPerSecond"],
        "latencyP50Ms": report["latencyP50Ms"],
        "latencyP95Ms": report["latencyP95Ms"],
        "wallSeconds": wall,
        "mysqlThreads": [item.get("mysqlThreadsConnected") for item in samples],
        "postgresConnections": [item.get("postgresConnections") for item in samples],
    }, ensure_ascii=False), flush=True)


if __name__ == "__main__":
    main()
