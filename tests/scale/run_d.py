"""Measure three structured sizes and three document sizes on the live stack.

Scaled Track copies are created for the timing run and dropped before exit.
The PDF copies are scale fixtures, not the ten-document knowledge base.
"""

import json
import platform
import statistics
import subprocess
import sys
import time
import urllib.request
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

ROOT = Path(__file__).resolve().parent
sys.path.insert(0, str(ROOT))
RESULTS = ROOT / "d-results.json"
NL2SQL = "http://localhost:8080/api/nl2sql"
RAG = "http://localhost:8080/api/rag/ask"
DOCUMENTS = "http://localhost:8080/api/documents"
SQL_QUESTION = "每种音乐类型各有多少首歌曲？"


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
    for _ in range(3):
        output = mysql(
            "SET profiling=1;\n"
            + query
            + ";\nSHOW PROFILES;\n"
        )
        duration = None
        for line in output.splitlines():
            parts = line.split("\t")
            if len(parts) >= 2 and "SELECT GenreId" in line:
                duration = float(parts[1])
        if duration is None:
            raise RuntimeError(output)
        samples.append(round(duration * 1000, 1))
    return {"samplesMs": samples, "medianMs": statistics.median(samples), "sql": query}


def post_json(url, body, timeout):
    data = json.dumps(body, ensure_ascii=False).encode("utf-8")
    request = urllib.request.Request(url, data=data, headers={"Content-Type": "application/json"}, method="POST")
    started = time.perf_counter()
    with urllib.request.urlopen(request, timeout=timeout) as response:
        payload = json.loads(response.read().decode("utf-8"))
        status = response.status
    return status, payload, round((time.perf_counter() - started) * 1000)


def step_ms(trace, *names):
    total = 0
    for step in trace.get("steps") or []:
        if step.get("name") in names:
            total += int(step.get("elapsedMs") or 0)
    return total


def machine():
    cpu = platform.processor() or platform.machine()
    memory_gb = None
    completed = subprocess.run(
        ["powershell", "-NoProfile", "-Command", "(Get-CimInstance Win32_ComputerSystem).TotalPhysicalMemory"],
        capture_output=True,
        text=True,
        check=False,
    )
    raw = completed.stdout.strip()
    if raw.isdigit():
        memory_gb = round(int(raw) / 1024 / 1024 / 1024, 1)
    cores = subprocess.run(
        ["powershell", "-NoProfile", "-Command", "(Get-CimInstance Win32_Processor).NumberOfLogicalProcessors"],
        capture_output=True,
        text=True,
        check=False,
    )
    logical = cores.stdout.strip().splitlines()
    return {
        "os": platform.platform(),
        "processor": cpu,
        "logicalProcessors": int(logical[0]) if logical and logical[0].isdigit() else logical,
        "memoryGb": memory_gb,
    }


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
    for name in ("Track", "ScaleTrack1k", "ScaleTrack10k", "ScaleTrack100k"):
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


def nl2sql_trace():
    status, payload, elapsed = post_json(NL2SQL, {"question": SQL_QUESTION}, 120)
    data = payload.get("data") or {}
    trace = data.get("trace") or {}
    return {
        "http": status,
        "success": payload.get("success"),
        "elapsedMs": elapsed,
        "question": SQL_QUESTION,
        "sql": data.get("sql"),
        "rowCount": data.get("rowCount"),
        "error": data.get("error"),
        "intentMs": step_ms(trace, "Question", "ReadOnlyQuestionGuard"),
        "linkingMs": step_ms(trace, "Schema Linking", "Unknown Field Check"),
        "generationMs": step_ms(trace, "SQL Generation"),
        "executionMs": step_ms(trace, "SQL Execution"),
        "totalMs": trace.get("totalElapsedMs"),
        "steps": trace.get("steps"),
    }


def ingest(path):
    completed = subprocess.run(
        ["curl.exe", "-sS", "-m", "900", "-F", f"file=@{path}", DOCUMENTS],
        capture_output=True,
        check=False,
    )
    text = completed.stdout.decode("utf-8", errors="replace")
    if completed.returncode != 0:
        raise RuntimeError(completed.stderr.decode("utf-8", errors="replace") or text)
    payload = json.loads(text)
    return payload.get("data") or payload


def rag_tier(page_count):
    marker = f"SCALE-{page_count}-0001"
    question = f"规模实验 {marker} 这一页写了什么标记语？"
    status, payload, elapsed = post_json(RAG, {"question": question}, 180)
    data = payload.get("data") or {}
    trace = data.get("trace") or {}
    elapsed_parts = data.get("elapsedMs") or {}
    sources = [source for source in (data.get("sources") or []) if source.get("aboveThreshold")]
    return {
        "pages": page_count,
        "question": question,
        "http": status,
        "success": payload.get("success"),
        "httpMs": elapsed,
        "embeddingMs": elapsed_parts.get("embedding"),
        "retrievalMs": elapsed_parts.get("retrieval"),
        "llmMs": elapsed_parts.get("llm"),
        "totalMs": elapsed_parts.get("total"),
        "traceTotalMs": trace.get("totalElapsedMs"),
        "returnedCount": (data.get("retrieval") or {}).get("returnedCount"),
        "above": [
            {
                "documentName": source.get("documentName"),
                "page": source.get("page"),
                "similarity": source.get("similarity"),
            }
            for source in sources
        ],
        "answer": data.get("answer"),
        "error": data.get("error"),
    }


def main():
    info = machine()
    counts = prepare_tables()
    try:
        executions = {
            "ScaleTrack1k": profiled("ScaleTrack1k"),
            "ScaleTrack10k": profiled("ScaleTrack10k"),
            "ScaleTrack100k": profiled("ScaleTrack100k"),
        }
        api = nl2sql_trace()
    finally:
        drop_tables()
    remaining = mysql("SHOW TABLES LIKE 'ScaleTrack%';").strip()
    from build_scale_pdfs import SIZES, build

    documents = []
    rag = []
    for size in SIZES:
        path = build(size)
        stored = ingest(path)
        documents.append({"file": path.name, "bytes": path.stat().st_size, "ingest": stored})
        rag.append(rag_tier(size))
    result = {
        "machine": info,
        "chinookTrackRows": counts.get("Track"),
        "scaleRows": {key: counts[key] for key in counts if key != "Track"},
        "scaleTablesDropped": remaining == "",
        "nl2sql": api,
        "sqlExecution": executions,
        "documents": documents,
        "rag": rag,
        "notes": {
            "scaleTables": "ScaleTrack* 复制 Track 的表结构，用 Track 行重复填充，测完即删除。",
            "linkingAndGeneration": "Schema Linking 和 SQL 生成不扫描数据行，三档共用同一次 /api/nl2sql。",
            "pdfs": "10、100、500 页是同一句规模实验文本的装订副本，不计入 10 份异构知识库。",
            "concurrency": "SQL 连接池最大 5，查询超时 10 秒。并发估计是 5 除以单次执行秒数，不是压测结果。答案生成是单次 LLM 调用。",
            "existingLimits": "SQL 超时 10 秒，普通查询 LIMIT 100，聚合 LIMIT 1000，只把链接到的表给模型，相似度阈值 0.4，embedding 批大小 4。",
        },
    }
    stamp(result)
    RESULTS.write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps({
        "rows": result["scaleRows"],
        "dropped": result["scaleTablesDropped"],
        "nl2sql": {key: api[key] for key in ("success", "intentMs", "linkingMs", "generationMs", "executionMs", "totalMs", "error")},
        "sql": {name: item["medianMs"] for name, item in executions.items()},
        "rag": [
            {key: item[key] for key in ("pages", "success", "embeddingMs", "retrievalMs", "llmMs", "totalMs", "returnedCount", "error")}
            for item in rag
        ],
    }, ensure_ascii=False, indent=2))
    if not result["scaleTablesDropped"] or api.get("success") is not True:
        raise SystemExit(1)
    if any(item.get("success") is not True or not item.get("returnedCount") for item in rag):
        raise SystemExit(1)


if __name__ == "__main__":
    main()
