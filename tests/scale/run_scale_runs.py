"""Five timing runs for each structured size and each document size.

ScaleTrack copies are created for this run and dropped before exit.
The existing scale PDFs stay in the vector database. This script does not rebuild them.
"""

import json
import statistics
import subprocess
import sys
import time
import urllib.request
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

ROOT = Path(__file__).resolve().parent
RESULTS = ROOT / "scale-runs.json"
RAG = "http://127.0.0.1:8080/api/rag/ask"
DOCUMENTS = "http://127.0.0.1:8080/api/documents"
RUNS = 5
SIZES = (10, 100, 500)


def mysql(sql):
    completed = subprocess.run(
        ["docker", "exec", "-i", "mda-mysql", "mysql", "-uroot", "-proot", "--batch", "--raw", "--default-character-set=utf8mb4", "chinook"],
        input=sql.encode("utf-8"),
        capture_output=True,
        check=False,
    )
    text = completed.stdout.decode("utf-8", errors="replace")
    error = completed.stderr.decode("utf-8", errors="replace")
    if completed.returncode != 0:
        raise RuntimeError(error or text)
    return text


def profiled(table):
    samples = []
    query = f"SELECT GenreId, COUNT(*) AS cnt FROM {table} GROUP BY GenreId"
    for _ in range(RUNS):
        output = mysql("SET profiling=1;\n" + query + ";\nSHOW PROFILES;\n")
        duration = None
        for line in output.splitlines():
            if "SELECT GenreId" in line:
                parts = line.split("\t")
                if len(parts) >= 2:
                    duration = float(parts[1])
        if duration is None:
            raise RuntimeError(output)
        samples.append(round(duration * 1000, 1))
    return {"samplesMs": samples, "medianMs": statistics.median(samples), "sql": query, "runs": RUNS}


def prepare_tables():
    mysql(
        """
        DROP TABLE IF EXISTS ScaleTrack1k;
        DROP TABLE IF EXISTS ScaleTrack10k;
        DROP TABLE IF EXISTS ScaleTrack100k;
        CREATE TABLE ScaleTrack1k LIKE Track;
        CREATE TABLE ScaleTrack10k LIKE Track;
        CREATE TABLE ScaleTrack100k LIKE Track;
        INSERT INTO ScaleTrack1k SELECT * FROM Track ORDER BY TrackId LIMIT 1000;
        INSERT INTO ScaleTrack10k
        SELECT t.TrackId + s.n * 100000, t.Name, t.AlbumId, t.MediaTypeId, t.GenreId,
               t.Composer, t.Milliseconds, t.Bytes, t.UnitPrice
        FROM Track t
        JOIN (
          SELECT a.n + 10 * b.n AS n
          FROM (SELECT 0 n UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4
                UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7 UNION ALL SELECT 8 UNION ALL SELECT 9) a
          JOIN (SELECT 0 n UNION ALL SELECT 1) b
        ) s
        WHERE s.n < 3;
        DELETE FROM ScaleTrack10k ORDER BY TrackId DESC LIMIT 509;
        INSERT INTO ScaleTrack100k
        SELECT t.TrackId + s.n * 100000, t.Name, t.AlbumId, t.MediaTypeId, t.GenreId,
               t.Composer, t.Milliseconds, t.Bytes, t.UnitPrice
        FROM Track t
        JOIN (
          SELECT a.n + 10 * b.n AS n
          FROM (SELECT 0 n UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4
                UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7 UNION ALL SELECT 8 UNION ALL SELECT 9) a
          JOIN (SELECT 0 n UNION ALL SELECT 1 UNION ALL SELECT 2) b
        ) s
        WHERE s.n < 29;
        DELETE FROM ScaleTrack100k ORDER BY TrackId DESC LIMIT 1587;
        """
    )
    counts = {}
    for name in ("ScaleTrack1k", "ScaleTrack10k", "ScaleTrack100k"):
        line = mysql(f"SELECT COUNT(*) FROM {name};").strip().splitlines()[-1]
        counts[name] = int(line)
    return counts


def drop_tables():
    mysql(
        """
        DROP TABLE IF EXISTS ScaleTrack1k;
        DROP TABLE IF EXISTS ScaleTrack10k;
        DROP TABLE IF EXISTS ScaleTrack100k;
        """
    )


def chunk_count(file_name):
    sql = "SELECT COUNT(*) FROM document_chunk WHERE document_name = '" + file_name.replace("'", "") + "'"
    completed = subprocess.run(
        ["docker", "exec", "mda-postgres", "psql", "-U", "postgres", "-d", "mda_vector", "-t", "-A", "-c", sql],
        capture_output=True,
        check=True,
        text=True,
        encoding="utf-8",
    )
    return int(completed.stdout.strip().splitlines()[-1])


def ingest_if_missing(page_count):
    file_name = f"scale-{page_count}.pdf"
    existing = chunk_count(file_name)
    if existing > 0:
        return {"file": file_name, "chunkCount": existing, "status": "ALREADY_PRESENT"}
    path = ROOT / file_name
    completed = subprocess.run(
        ["curl.exe", "-sS", "-m", "900", "-F", f"file=@{path}", DOCUMENTS],
        capture_output=True,
        check=False,
    )
    text = completed.stdout.decode("utf-8", errors="replace")
    if completed.returncode != 0:
        raise RuntimeError(completed.stderr.decode("utf-8", errors="replace") or text)
    payload = json.loads(text)
    data = payload.get("data") or {}
    return {
        "file": file_name,
        "chunkCount": chunk_count(file_name),
        "status": data.get("status"),
        "documentId": data.get("documentId"),
    }


def post_json(url, body):
    data = json.dumps(body, ensure_ascii=False).encode("utf-8")
    request = urllib.request.Request(url, data=data, headers={"Content-Type": "application/json"}, method="POST")
    started = time.perf_counter()
    with urllib.request.urlopen(request, timeout=180) as response:
        payload = json.loads(response.read().decode("utf-8"))
    return payload, round((time.perf_counter() - started) * 1000)


def rag_runs(page_count):
    file_name = f"scale-{page_count}.pdf"
    marker = f"SCALE-{page_count}-0001"
    question = f"规模实验 {marker} 这一页写了什么标记语？"
    samples = []
    for _ in range(RUNS):
        payload, http_ms = post_json(RAG, {"question": question, "documentNames": [file_name]})
        data = payload.get("data") or {}
        elapsed = data.get("elapsedMs") or {}
        samples.append({
            "success": payload.get("success"),
            "httpMs": http_ms,
            "embeddingMs": elapsed.get("embedding"),
            "retrievalMs": elapsed.get("retrieval"),
            "llmMs": elapsed.get("llm"),
            "totalMs": elapsed.get("total"),
            "returnedCount": (data.get("retrieval") or {}).get("returnedCount"),
            "error": data.get("error"),
        })
    totals = [item["totalMs"] for item in samples if isinstance(item["totalMs"], int)]
    return {
        "pages": page_count,
        "file": file_name,
        "question": question,
        "documentNames": [file_name],
        "runs": RUNS,
        "samples": samples,
        "totalMedianMs": statistics.median(totals) if totals else None,
    }


def main():
    counts = prepare_tables()
    try:
        executions = {
            "ScaleTrack1k": profiled("ScaleTrack1k"),
            "ScaleTrack10k": profiled("ScaleTrack10k"),
            "ScaleTrack100k": profiled("ScaleTrack100k"),
        }
    finally:
        drop_tables()
    remaining = mysql("SHOW TABLES LIKE 'ScaleTrack%';").strip()
    documents = [ingest_if_missing(size) for size in SIZES]
    rag = [rag_runs(size) for size in SIZES]
    report = stamp({
        "runsPerTier": RUNS,
        "scaleRows": counts,
        "scaleTablesDropped": remaining == "",
        "sqlExecution": executions,
        "documents": documents,
        "rag": rag,
        "threshold": 0.4,
        "topK": 5,
        "note": "SQL samples are MySQL SHOW PROFILES on the copied tables. Document asks stay inside the named scale PDF. Threshold and Top-K were not changed.",
    }, {"split": "dev"})
    RESULTS.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps({
        "rows": counts,
        "dropped": report["scaleTablesDropped"],
        "sql": {name: item["samplesMs"] for name, item in executions.items()},
        "rag": [
            {
                "pages": item["pages"],
                "medianMs": item["totalMedianMs"],
                "totals": [sample["totalMs"] for sample in item["samples"]],
                "success": [sample["success"] for sample in item["samples"]],
            }
            for item in rag
        ],
    }, ensure_ascii=False), flush=True)
    if not report["scaleTablesDropped"]:
        raise SystemExit(1)
    if counts != {"ScaleTrack1k": 1000, "ScaleTrack10k": 10000, "ScaleTrack100k": 100000}:
        raise SystemExit(1)
    if any(any(sample.get("success") is not True for sample in item["samples"]) for item in rag):
        raise SystemExit(1)


if __name__ == "__main__":
    main()
