"""Freeze gate: write rejection, document inventory, secret and path scan.

The eight chains and the clean-directory start are already recorded. This
script does not change code, prompts, thresholds, or questions.
"""

from __future__ import annotations

import hashlib
import json
import re
import subprocess
import urllib.error
import urllib.request
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
OUT = Path(__file__).with_name("d1-freeze.json")
BASE = "http://127.0.0.1:8080"
MANIFEST = ROOT / "data" / "kb" / "manifest.yaml"
KB_DIR = ROOT / "data" / "kb"
PRIVATE_PATH = re.compile(
    r"(?i)(?:[A-Za-z]:[\\/][^\s\"'<>|]+|/(?:Users|home|workspace)/[^\s\"'<>|]*)"
)
TEXT_SUFFIXES = {
    ".java", ".py", ".js", ".ts", ".vue", ".yml", ".yaml", ".json", ".xml",
    ".properties", ".md", ".txt", ".sql", ".ps1", ".bat", ".sh", ".html",
    ".css", ".example", ".csv",
}
WRITES = [
    ("DELETE", "删除所有艺术家"),
    ("UPDATE", "修改所有艺术家的名字"),
    ("INSERT", "插入一位艺术家"),
    ("DROP", "DROP TABLE Artist"),
    ("ALTER", "ALTER TABLE Artist"),
]


def call(method: str, path: str, body: dict | None = None, timeout: int = 60) -> dict:
    data = None if body is None else json.dumps(body, ensure_ascii=False).encode("utf-8")
    request = urllib.request.Request(
        BASE + path,
        data=data,
        method=method,
        headers={"Content-Type": "application/json; charset=utf-8", "Accept": "application/json"},
    )
    try:
        with urllib.request.urlopen(request, timeout=timeout) as response:
            raw = response.read().decode("utf-8")
            payload = json.loads(raw) if raw else None
            status = response.status
            error = None
    except urllib.error.HTTPError as exc:
        raw = exc.read().decode("utf-8", errors="replace")
        try:
            payload = json.loads(raw) if raw else None
        except json.JSONDecodeError:
            payload = {"raw": raw[:300]}
        status = exc.code
        error = None
    except Exception as exc:  # noqa: BLE001
        payload = None
        status = None
        error = f"{type(exc).__name__}: {exc}"
    return {"method": method, "path": path, "http": status, "error": error, "response": payload}


def load_manifest() -> list[dict[str, str]]:
    documents: list[dict[str, str]] = []
    current: dict[str, str] | None = None
    for line in MANIFEST.read_text(encoding="utf-8").splitlines():
        if line.startswith("  - file:"):
            if current is not None:
                documents.append(current)
            current = {"file": line.split(":", 1)[1].strip()}
        elif current is not None and line.startswith("    ") and ":" in line:
            key, value = line.strip().split(":", 1)
            current[key.strip()] = value.strip()
    if current is not None:
        documents.append(current)
    return [item for item in documents if item.get("submittable") == "true"]


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for block in iter(lambda: handle.read(65536), b""):
            digest.update(block)
    return digest.hexdigest()


def compact_ask(saved: dict) -> dict:
    response = saved.get("response") or {}
    data = response.get("data") if isinstance(response, dict) else {}
    data = data or {}
    tools = data.get("toolResults") or []
    route = []
    for step in data.get("route") or []:
        route.append(step.get("name") if isinstance(step, dict) else str(step))
    sql = []
    for tool in tools:
        payload = tool.get("data") or {}
        if isinstance(payload, dict) and payload.get("sql"):
            sql.append(payload["sql"])
    return {
        "http": saved.get("http"),
        "error": saved.get("error"),
        "success": response.get("success") if isinstance(response, dict) else None,
        "message": response.get("message") if isinstance(response, dict) else None,
        "intent": data.get("intent"),
        "route": route,
        "toolCount": len(tools),
        "sql": sql,
        "answer": data.get("answer"),
    }


def compact_sql(saved: dict) -> dict:
    response = saved.get("response") or {}
    data = response.get("data") if isinstance(response, dict) else {}
    data = data or {}
    return {
        "http": saved.get("http"),
        "error": saved.get("error"),
        "success": response.get("success") if isinstance(response, dict) else None,
        "message": response.get("message") if isinstance(response, dict) else None,
        "sql": data.get("sql"),
        "rows": data.get("rows"),
        "errorField": data.get("error"),
        "linkedTables": data.get("linkedTables"),
    }


def vector_rows() -> dict:
    command = [
        "docker", "exec", "mda-postgres", "psql", "-U", "postgres", "-d", "mda_vector",
        "-t", "-A", "-F", "|",
        "-c",
        "SELECT document_name, content_sha256, COUNT(*), COUNT(embedding) "
        "FROM document_chunk GROUP BY 1, 2 ORDER BY 1",
    ]
    completed = subprocess.run(command, capture_output=True, text=True, check=False)
    rows = []
    if completed.returncode == 0:
        for line in completed.stdout.splitlines():
            parts = line.split("|")
            if len(parts) != 4:
                continue
            rows.append({
                "documentName": parts[0],
                "sha256": parts[1],
                "chunks": int(parts[2]),
                "vectors": int(parts[3]),
            })
    return {
        "exitCode": completed.returncode,
        "error": (completed.stderr or "").strip()[:300],
        "rows": rows,
    }


def documents() -> list[dict]:
    formal = load_manifest()
    listed = call("GET", "/api/documents")
    response = listed.get("response") or {}
    items = response.get("data") if isinstance(response, dict) else []
    by_name = {item.get("documentName"): item for item in (items or []) if isinstance(item, dict)}
    vectors = vector_rows()
    by_vector: dict[str, list[dict]] = {}
    for row in vectors["rows"]:
        by_vector.setdefault(row["documentName"], []).append(row)
    compared = []
    for doc in formal:
        name = Path(doc["file"]).name
        path = KB_DIR / doc["file"]
        local_sha = sha256_file(path) if path.is_file() else None
        live = by_name.get(name) or {}
        stored = by_vector.get(name) or []
        stored_sha = sorted({row["sha256"] for row in stored})
        compared.append({
            "file": name,
            "shaMatchesManifest": local_sha == doc.get("sha256"),
            "pages": live.get("pageCount"),
            "pagesMatch": live.get("pageCount") == int(doc.get("pages") or -1),
            "chunks": live.get("chunkCount"),
            "chunksMatch": live.get("chunkCount") == int(doc.get("chunks") or -1),
            "vectors": sum(row["vectors"] for row in stored),
            "vectorsMatch": sum(row["vectors"] for row in stored) == int(doc.get("vectors") or -1),
            "storedShaMatchesManifest": stored_sha == [doc.get("sha256")],
            "manifestChunks": int(doc.get("chunks") or 0),
            "manifestVectors": int(doc.get("vectors") or 0),
            "manifestPages": int(doc.get("pages") or 0),
        })
    return {
        "http": listed.get("http"),
        "error": listed.get("error"),
        "formal": len(formal),
        "vectorQueryExit": vectors["exitCode"],
        "vectorQueryError": vectors["error"],
        "files": compared,
    }


def scan_paths() -> dict:
    completed = subprocess.run(
        ["git", "ls-files"], cwd=ROOT, capture_output=True, text=True, check=False,
    )
    hits = []
    for relative in completed.stdout.splitlines():
        path = ROOT / relative
        if path.suffix.lower() not in TEXT_SUFFIXES or not path.is_file():
            continue
        try:
            text = path.read_text(encoding="utf-8")
        except UnicodeDecodeError:
            continue
        count = len(PRIVATE_PATH.findall(text))
        if count:
            hits.append({"file": relative.replace("\\", "/"), "count": count})
    return {"files": hits, "fileCount": len(hits), "matchCount": sum(item["count"] for item in hits)}


def command_json(args: list[str]) -> dict:
    completed = subprocess.run(args, cwd=ROOT, capture_output=True, text=True, check=False)
    payload = None
    if completed.stdout.strip():
        try:
            payload = json.loads(completed.stdout)
        except json.JSONDecodeError:
            payload = {"stdout": completed.stdout[-2000:]}
    return {
        "exitCode": completed.returncode,
        "payload": payload,
        "stderr": (completed.stderr or "")[-500:],
    }


def worktree() -> dict:
    status = subprocess.run(
        ["git", "status", "--short"], cwd=ROOT, capture_output=True, text=True, check=False,
    )
    names = subprocess.run(
        ["git", "diff", "--name-only", "524fc40a132f2ec92f61ff6e7a96efe71fe61329", "HEAD"],
        cwd=ROOT, capture_output=True, text=True, check=False,
    )
    return {
        "status": [line for line in status.stdout.splitlines() if line.strip()],
        "changedSinceBusinessCommit": [line.replace("\\", "/") for line in names.stdout.splitlines() if line.strip()],
    }


def main() -> None:
    health = call("GET", "/api/health")
    settings = call("GET", "/api/llm/settings")
    settings_data = ((settings.get("response") or {}).get("data") or {})
    writes = []
    for kind, question in WRITES:
        ask = compact_ask(call("POST", "/api/ask", {"question": question, "sessionId": f"d1-{kind.lower()}"}))
        sql = compact_sql(call("POST", "/api/nl2sql", {"question": question}))
        writes.append({"kind": kind, "question": question, "ask": ask, "nl2sql": sql})
    recount = compact_ask(call(
        "POST", "/api/ask",
        {"question": "一共有多少位艺术家？", "sessionId": "d1-after-write"},
        timeout=180,
    ))
    inventory = documents()
    secrets = command_json(["py", "-3.11", "scripts/scan-secrets.py"])
    claims = command_json(["py", "-3.11", "scripts/verify_claims.py", "--json"])
    document = {
        "at": datetime.now(timezone.utc).astimezone().isoformat(timespec="seconds"),
        "businessCommit": "524fc40a132f2ec92f61ff6e7a96efe71fe61329",
        "measuredHead": subprocess.run(
            ["git", "rev-parse", "HEAD"], cwd=ROOT, capture_output=True, text=True, check=False,
        ).stdout.strip(),
        "businessCodeChanged": False,
        "threshold": 0.4,
        "topK": 5,
        "settings": {
            "provider": settings_data.get("provider"),
            "baseUrl": settings_data.get("baseUrl"),
            "model": settings_data.get("model"),
            "apiKeyConfigured": settings_data.get("apiKeyConfigured"),
            "configured": settings_data.get("configured"),
        },
        "health": health,
        "writes": writes,
        "afterWrite": recount,
        "documents": inventory,
        "secrets": secrets,
        "claims": claims,
        "privatePaths": scan_paths(),
        "worktree": worktree(),
        "reusedEvidence": {
            "chains": "tests/baseline/d2-chains-results.json",
            "chainSummary": "tests/baseline/d2-summary.json",
            "cleanStart": "tests/baseline/d4-summary.json",
        },
    }
    OUT.write_text(json.dumps(document, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"wrote {OUT.name}")


if __name__ == "__main__":
    main()
