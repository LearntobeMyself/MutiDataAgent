#!/usr/bin/env python3
"""Capture and validate reproducible R8 API result records.

This runner intentionally contains no private judge questions or expected
answers. It records one caller-supplied real API probe at a time and preserves
the complete response, evidence IDs, segmented latency, Git state, and machine
metadata. A failed probe is still written so evidence is never overwritten or
silently discarded.
"""

from __future__ import annotations

import argparse
import json
import os
import platform
import re
import subprocess
import sys
import time
import urllib.error
import urllib.request
from datetime import datetime, timezone
from pathlib import Path
from typing import Any


ROOT = Path(__file__).resolve().parents[2]
HERE = Path(__file__).resolve().parent
MANIFEST = HERE / "manifest.json"
SCHEMA_VERSION = "r8-result-v1"
SHA40 = re.compile(r"^[0-9a-f]{40}$")

REQUIRED_FIELDS = (
    "schemaVersion",
    "commitSha",
    "worktreeClean",
    "model",
    "machine",
    "startedAt",
    "endpoint",
    "questionId",
    "request",
    "response",
    "expectedEvidence",
    "actualChunkIds",
    "embeddingMs",
    "retrievalMs",
    "llmMs",
    "wallClockMs",
    "passed",
)


def git_output(*args: str) -> str:
    return subprocess.check_output(
        ["git", *args],
        cwd=ROOT,
        text=True,
        encoding="utf-8",
        errors="replace",
    ).strip()


def git_metadata() -> tuple[str, bool]:
    try:
        sha = git_output("rev-parse", "HEAD").lower()
        clean = not bool(git_output("status", "--porcelain", "--untracked-files=all"))
        return sha, clean
    except (OSError, subprocess.CalledProcessError) as exc:
        raise RuntimeError(f"无法读取 Git 元数据: {exc}") from exc


def machine_metadata() -> dict[str, Any]:
    return {
        "os": platform.platform(),
        "python": platform.python_version(),
        "processor": platform.processor() or platform.machine(),
        "logicalCpu": os.cpu_count(),
    }


def parse_json_object(raw: str, option_name: str) -> dict[str, Any]:
    candidate = Path(raw)
    try:
        text = candidate.read_text(encoding="utf-8") if candidate.is_file() else raw
        value = json.loads(text)
    except (OSError, json.JSONDecodeError) as exc:
        raise ValueError(f"{option_name} 不是合法 JSON 对象: {exc}") from exc
    if not isinstance(value, dict):
        raise ValueError(f"{option_name} 必须是 JSON 对象")
    return value


def post_json(
    base_url: str,
    endpoint: str,
    request_body: dict[str, Any],
    timeout: float,
) -> tuple[int | None, dict[str, Any], int]:
    url = base_url.rstrip("/") + endpoint
    body = json.dumps(request_body, ensure_ascii=False).encode("utf-8")
    headers = {"Content-Type": "application/json"}
    token = os.environ.get("API_TOKEN", "").strip()
    if token:
        headers["Authorization"] = f"Bearer {token}"
    request = urllib.request.Request(url, data=body, headers=headers, method="POST")
    started = time.perf_counter()
    try:
        with urllib.request.urlopen(request, timeout=timeout) as response:
            raw = response.read().decode("utf-8", errors="replace")
            payload = json.loads(raw) if raw else {}
            status = response.status
    except urllib.error.HTTPError as exc:
        raw = exc.read().decode("utf-8", errors="replace")
        try:
            payload = json.loads(raw) if raw else {}
        except json.JSONDecodeError:
            payload = {"rawBody": raw}
        status = exc.code
    except Exception as exc:
        payload = {"transportError": f"{type(exc).__name__}: {exc}"}
        status = None
    wall_clock_ms = round((time.perf_counter() - started) * 1000)
    if not isinstance(payload, dict):
        payload = {"rawPayload": payload}
    return status, payload, wall_clock_ms


def rag_payloads(payload: dict[str, Any]) -> list[dict[str, Any]]:
    data = payload.get("data")
    if not isinstance(data, dict):
        return []
    found: list[dict[str, Any]] = []
    if isinstance(data.get("sources"), list):
        found.append(data)
    result = data.get("result")
    if isinstance(result, dict) and isinstance(result.get("sources"), list):
        found.append(result)
    tool_results = data.get("toolResults")
    if isinstance(tool_results, list):
        for tool_result in tool_results:
            if not isinstance(tool_result, dict):
                continue
            tool_data = tool_result.get("data")
            if isinstance(tool_data, dict) and isinstance(tool_data.get("sources"), list):
                found.append(tool_data)
    return found


def evidence_and_timings(payload: dict[str, Any]) -> tuple[list[str], dict[str, int]]:
    chunk_ids: list[str] = []
    timings = {"embeddingMs": 0, "retrievalMs": 0, "llmMs": 0}
    for rag in rag_payloads(payload):
        for source in rag.get("sources") or []:
            if not isinstance(source, dict):
                continue
            chunk_id = source.get("chunkId")
            if isinstance(chunk_id, str) and chunk_id and chunk_id not in chunk_ids:
                chunk_ids.append(chunk_id)
        elapsed = rag.get("elapsedMs")
        if not isinstance(elapsed, dict):
            continue
        for key in timings:
            value = elapsed.get(key.removesuffix("Ms"))
            if value is None:
                value = elapsed.get(key)
            if isinstance(value, (int, float)) and not isinstance(value, bool):
                timings[key] = max(timings[key], round(value))
    return chunk_ids, timings


def validate_record(record: Any) -> list[str]:
    if not isinstance(record, dict):
        return ["记录必须是 JSON 对象"]
    errors = [f"缺少字段: {name}" for name in REQUIRED_FIELDS if name not in record]
    if errors:
        return errors
    if record["schemaVersion"] != SCHEMA_VERSION:
        errors.append(f"schemaVersion 必须是 {SCHEMA_VERSION}")
    if not isinstance(record["commitSha"], str) or not SHA40.fullmatch(record["commitSha"]):
        errors.append("commitSha 必须是 40 位小写十六进制 Git SHA")
    if not isinstance(record["worktreeClean"], bool):
        errors.append("worktreeClean 必须是布尔值")
    if not isinstance(record["model"], str) or not record["model"].strip():
        errors.append("model 不能为空")
    if not isinstance(record["machine"], dict) or not record["machine"]:
        errors.append("machine 必须是非空对象")
    try:
        datetime.fromisoformat(str(record["startedAt"]).replace("Z", "+00:00"))
    except ValueError:
        errors.append("startedAt 必须是 ISO-8601 时间")
    if not isinstance(record["endpoint"], str) or not record["endpoint"].startswith("/api/"):
        errors.append("endpoint 必须以 /api/ 开头")
    if not isinstance(record["questionId"], str) or not record["questionId"].strip():
        errors.append("questionId 不能为空")
    for name in ("request", "response", "expectedEvidence"):
        if not isinstance(record[name], dict):
            errors.append(f"{name} 必须是对象")
    if not isinstance(record["actualChunkIds"], list) or not all(
        isinstance(item, str) and item for item in record["actualChunkIds"]
    ):
        errors.append("actualChunkIds 必须是字符串数组")
    for name in ("embeddingMs", "retrievalMs", "llmMs", "wallClockMs"):
        value = record[name]
        if isinstance(value, bool) or not isinstance(value, (int, float)) or value < 0:
            errors.append(f"{name} 必须是非负数字")
    if not isinstance(record["passed"], bool):
        errors.append("passed 必须是布尔值")
    return errors


def records_from_file(path: Path) -> list[Any]:
    value = json.loads(path.read_text(encoding="utf-8"))
    if isinstance(value, dict) and isinstance(value.get("records"), list):
        return value["records"]
    if isinstance(value, list):
        return value
    return [value]


def validate_file(path: Path) -> int:
    try:
        records = records_from_file(path)
    except (OSError, json.JSONDecodeError) as exc:
        print(f"INVALID {path}: {exc}", file=sys.stderr)
        return 1
    all_errors: list[str] = []
    for index, record in enumerate(records):
        all_errors.extend(f"record[{index}]: {error}" for error in validate_record(record))
    if all_errors:
        print(f"INVALID {path}", file=sys.stderr)
        for error in all_errors:
            print(f"- {error}", file=sys.stderr)
        return 1
    print(f"VALID {path} records={len(records)}")
    return 0


def default_output(question_id: str) -> Path:
    timestamp = datetime.now().strftime("%Y%m%d-%H%M%S")
    safe_id = re.sub(r"[^A-Za-z0-9_.-]+", "-", question_id).strip("-") or "case"
    return HERE / "results" / f"raw-{timestamp}-{safe_id}.json"


def capture(args: argparse.Namespace) -> int:
    request_body = parse_json_object(args.request, "--request")
    expected = parse_json_object(args.expected_evidence, "--expected-evidence")
    commit_sha, clean = git_metadata()
    started_at = datetime.now(timezone.utc).isoformat().replace("+00:00", "Z")
    status, payload, wall_clock_ms = post_json(
        args.base_url,
        args.endpoint,
        request_body,
        args.timeout,
    )
    chunk_ids, timings = evidence_and_timings(payload)
    record = {
        "schemaVersion": SCHEMA_VERSION,
        "commitSha": commit_sha,
        "worktreeClean": clean,
        "model": args.model or os.environ.get("LLM_MODEL") or "unknown",
        "machine": machine_metadata(),
        "startedAt": started_at,
        "endpoint": args.endpoint,
        "questionId": args.question_id,
        "request": request_body,
        "response": {"httpStatus": status, "body": payload},
        "expectedEvidence": expected,
        "actualChunkIds": chunk_ids,
        **timings,
        "wallClockMs": wall_clock_ms,
        "passed": args.passed,
    }
    errors = validate_record(record)
    if errors:
        for error in errors:
            print(f"INVALID: {error}", file=sys.stderr)
        return 2
    output = Path(args.output) if args.output else default_output(args.question_id)
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_text(json.dumps(record, ensure_ascii=False, indent=2), encoding="utf-8")
    print(
        json.dumps(
            {
                "output": str(output),
                "questionId": args.question_id,
                "httpStatus": status,
                "passed": args.passed,
                "worktreeClean": clean,
                "actualChunkIds": len(chunk_ids),
                "wallClockMs": wall_clock_ms,
            },
            ensure_ascii=False,
        )
    )
    return 0


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description=__doc__)
    subparsers = parser.add_subparsers(dest="command", required=True)

    validate = subparsers.add_parser("validate", help="校验一个或多个 R8 结果记录")
    validate.add_argument("path", type=Path)

    capture_parser = subparsers.add_parser("capture", help="调用真实 API 并保存一条 R8 记录")
    capture_parser.add_argument("--base-url", default="http://127.0.0.1:8080")
    capture_parser.add_argument(
        "--endpoint",
        required=True,
        choices=("/api/rag/ask", "/api/nl2sql", "/api/ask"),
    )
    capture_parser.add_argument("--question-id", required=True)
    capture_parser.add_argument(
        "--request",
        required=True,
        help="请求 JSON 对象，或包含该对象的文件路径",
    )
    capture_parser.add_argument(
        "--expected-evidence",
        default="{}",
        help="预期证据 JSON 对象，或包含该对象的文件路径",
    )
    capture_parser.add_argument("--model")
    capture_parser.add_argument("--timeout", type=float, default=180)
    capture_parser.add_argument("--output")
    verdict = capture_parser.add_mutually_exclusive_group(required=True)
    verdict.add_argument("--passed", dest="passed", action="store_true")
    verdict.add_argument("--failed", dest="passed", action="store_false")
    return parser


def main() -> int:
    parser = build_parser()
    args = parser.parse_args()
    if args.command == "validate":
        return validate_file(args.path)
    if args.command == "capture":
        return capture(args)
    parser.error(f"未知命令: {args.command}")
    return 2


if __name__ == "__main__":
    raise SystemExit(main())
