"""Compare linked and full schema on the frozen AdventureWorks holdout.

Both modes use the same prompt template, model, guard, catalog, and database.
Only the schema text placed in the prompt changes. One paired run.
Does not overwrite adventureworks-exec-results.json and does not change prompts,
the lexicon, thresholds, or Top-K.
"""

import json
import os
import re
import time
import urllib.error
import urllib.request
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

ROOT = Path(__file__).resolve().parent
QUESTIONS = ROOT / "adventureworks-exec-questions.json"
RESULTS = ROOT / "adventureworks-ablation-results.json"
ENDPOINT = "http://localhost:8080/api/nl2sql"
QUOTED_TABLE = re.compile(r'"([A-Za-z_][A-Za-z0-9_]*)"\."([A-Za-z_][A-Za-z0-9_]*)"')


def cell_text(value):
    if value is None:
        return ""
    return str(value).strip()


def numbers_in(rows):
    found = []
    for row in rows or []:
        for value in row.values():
            text = cell_text(value).replace(",", "")
            try:
                found.append(float(text))
            except ValueError:
                continue
    return found


def strings_in(rows):
    values = []
    for row in rows or []:
        for value in row.values():
            text = cell_text(value)
            if text:
                values.append(text)
    return values


def result_matches(expected, rows):
    if "value" in expected:
        target = float(expected["value"])
        return any(abs(number - target) < 0.01 for number in numbers_in(rows))
    blob = "\n".join(strings_in(rows))
    return all(item in blob for item in expected.get("contains", []))


def quoted(table):
    schema, name = table.split(".", 1)
    return f'"{schema}"."{name}"'


def sql_tables(sql):
    return {f"{schema}.{name}" for schema, name in QUOTED_TABLE.findall(sql or "")}


def path_ok(item, sql):
    text = sql or ""
    required = all(quoted(table) in text for table in item["requiredTables"])
    forbidden = any(quoted(table) in text or table in text for table in item.get("forbiddenTables", []))
    upper = text.upper()
    keywords = all(keyword.upper() in upper for keyword in item.get("sqlMust", []))
    return required and not forbidden and keywords


def wrong_table_count(item, sql):
    found = {name.lower() for name in sql_tables(sql)}
    required = {name.lower() for name in item["requiredTables"]}
    return len(found - required) + len(required - found)


def generation_stats(data):
    tokens = 0
    chars = 0
    latency = 0
    saw_tokens = False
    for step in ((data.get("trace") or {}).get("steps") or []):
        if step.get("name") != "SQL Generation" or step.get("status") != "SUCCESS":
            continue
        details = step.get("details") or {}
        latency += step.get("elapsedMs") or 0
        chars += details.get("promptChars") or 0
        if details.get("promptTokens") is not None:
            tokens += int(details["promptTokens"])
            saw_tokens = True
    return latency, chars, tokens if saw_tokens else None


def api_token():
    token = os.environ.get("API_TOKEN", "").strip()
    if token:
        return token
    env = ROOT.parents[1] / ".env"
    if not env.exists():
        return ""
    for line in env.read_text(encoding="utf-8").splitlines():
        if line.startswith("API_TOKEN="):
            return line.split("=", 1)[1].strip().strip('"').strip("'")
    return ""


def post(question, schema_scope):
    body = json.dumps(
        {
            "question": question,
            "catalog": "adventureworks",
            "schemaScope": schema_scope,
        },
        ensure_ascii=False,
    ).encode("utf-8")
    headers = {"Content-Type": "application/json"}
    token = api_token()
    if token:
        headers["Authorization"] = "Bearer " + token
    request = urllib.request.Request(
        ENDPOINT,
        data=body,
        headers=headers,
        method="POST",
    )
    started = time.perf_counter()
    with urllib.request.urlopen(request, timeout=120) as response:
        payload = json.loads(response.read().decode("utf-8"))
        status = response.status
    return status, payload, round((time.perf_counter() - started) * 1000)


def failed(item, schema_scope, elapsed_ms, error):
    print(
        f"{schema_scope} {item['id']} success=False result=False path=False "
        f"wrongTables=0 promptTokens=None genMs=0 error={error}",
        flush=True,
    )
    return {
        "id": item["id"],
        "schemaScope": schema_scope,
        "success": False,
        "resultMatch": False,
        "pathMatch": False,
        "wrongTables": 0,
        "promptTokens": None,
        "promptChars": 0,
        "generationMs": 0,
        "elapsedMs": elapsed_ms,
        "actualSql": "",
        "actualTables": [],
        "actualRows": [],
        "error": error,
    }


def one(item, schema_scope):
    try:
        status, payload, elapsed_ms = post(item["question"], schema_scope)
    except (TimeoutError, urllib.error.URLError, json.JSONDecodeError):
        try:
            status, payload, elapsed_ms = post(item["question"], schema_scope)
        except (TimeoutError, urllib.error.URLError, json.JSONDecodeError) as again:
            return failed(item, schema_scope, 0, type(again).__name__ + ": " + str(again))
    data = payload.get("data") or {}
    rows = data.get("rows") or []
    sql = data.get("sql") or ""
    matched = result_matches(item["expected"], rows)
    linked = path_ok(item, sql)
    ok = status == 200 and payload.get("success") is True and matched and linked
    latency, chars, tokens = generation_stats(data)
    wrong = wrong_table_count(item, sql)
    print(
        f"{schema_scope} {item['id']} success={ok} result={matched} path={linked} "
        f"wrongTables={wrong} promptTokens={tokens} genMs={latency}",
        flush=True,
    )
    return {
        "id": item["id"],
        "schemaScope": schema_scope,
        "success": ok,
        "resultMatch": matched,
        "pathMatch": linked,
        "wrongTables": wrong,
        "promptTokens": tokens,
        "promptChars": chars,
        "generationMs": latency,
        "elapsedMs": elapsed_ms,
        "actualSql": sql,
        "actualTables": sorted(sql_tables(sql)),
        "actualRows": rows[:3],
        "error": data.get("error") or (None if payload.get("success") else payload.get("message")),
    }


def summarize(records):
    total = len(records)
    correct = sum(1 for record in records if record["success"])
    wrong = sum(record["wrongTables"] for record in records)
    latency = sorted(record["generationMs"] for record in records)
    tokens = [record["promptTokens"] for record in records if record["promptTokens"] is not None]
    chars = [record["promptChars"] for record in records]
    mid = len(latency) // 2
    median = latency[mid] if len(latency) % 2 == 1 else (latency[mid - 1] + latency[mid]) / 2
    return {
        "questions": total,
        "correct": correct,
        "accuracy": round(correct / total, 3) if total else 0,
        "wrongTables": wrong,
        "meanWrongTables": round(wrong / total, 3) if total else 0,
        "meanGenerationMs": round(sum(latency) / total, 1) if total else 0,
        "medianGenerationMs": round(median, 1) if latency else 0,
        "meanPromptTokens": round(sum(tokens) / len(tokens), 1) if tokens else None,
        "meanPromptChars": round(sum(chars) / len(chars), 1) if chars else 0,
    }


def write_report(spec, linked, full):
    report = {
        "endpoint": ENDPOINT,
        "catalog": "adventureworks",
        "sourceQuestions": "tests/nl2sql/adventureworks-exec-questions.json",
        "runsKept": 1,
        "note": "同一套 Prompt 模板。linked 只放链接子集，full 放 AdventureWorks 开放目录的全部表。错误表是 SQL 里多出的表加上缺少的必要表。promptChars 是字符数，不是 promptTokens。传输超时重试一次，仍失败则该题记失败并继续。",
        "linked": summarize(linked),
        "full": summarize(full),
        "records": linked + full,
    }
    stamp(report, spec)
    RESULTS.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    return report


def main():
    spec = json.loads(QUESTIONS.read_text(encoding="utf-8"))
    questions = spec["questions"]
    if len(questions) < 50:
        raise SystemExit(f"need at least 50 questions, found {len(questions)}")
    linked = []
    full = []
    report = None
    for item in questions:
        linked.append(one(item, "linked"))
        full.append(one(item, "full"))
        report = write_report(spec, linked, full)
    print(
        f"linked correct={report['linked']['correct']} tokens={report['linked']['meanPromptTokens']} "
        f"chars={report['linked']['meanPromptChars']} genMs={report['linked']['meanGenerationMs']} "
        f"wrongTables={report['linked']['wrongTables']}"
    )
    print(
        f"full correct={report['full']['correct']} tokens={report['full']['meanPromptTokens']} "
        f"chars={report['full']['meanPromptChars']} genMs={report['full']['meanGenerationMs']} "
        f"wrongTables={report['full']['wrongTables']}"
    )


if __name__ == "__main__":
    main()
