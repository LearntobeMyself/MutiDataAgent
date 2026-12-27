"""Compare full schema and linked schema on the B2 questions.

Both modes use the same prompt template, model, guard, and database.
Only the schema text placed in the prompt changes. One paired run.
Does not overwrite b2-results.json and does not change prompts or thresholds.
"""

import json
import re
import time
import urllib.request
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

ROOT = Path(__file__).resolve().parent
QUESTIONS = ROOT / "b2-questions.json"
RESULTS = ROOT / "schema-link-ablation-results.json"
ENDPOINT = "http://localhost:8080/api/nl2sql"
TABLE_REF = re.compile(r"\b(?:FROM|JOIN)\s+`?([A-Za-z_][A-Za-z0-9_]*)`?", re.IGNORECASE)
CTE_WITH = re.compile(r"(?i)\bWITH\s+([A-Za-z_][A-Za-z0-9_]*)\s+AS\b")
CTE_MORE = re.compile(r"(?i),\s*([A-Za-z_][A-Za-z0-9_]*)\s+AS\s*\(")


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


def sql_tables(sql):
    text = sql or ""
    names = {name.lower() for name in TABLE_REF.findall(text)}
    ctes = {name.lower() for name in CTE_WITH.findall(text)}
    ctes.update(name.lower() for name in CTE_MORE.findall(text))
    return names - ctes


def path_ok(item, sql):
    found = sql_tables(sql)
    required = {name.lower() for name in item["requiredTables"]}
    forbidden = {name.lower() for name in item.get("forbiddenTables", [])}
    upper = (sql or "").upper()
    keywords = all(keyword.upper() in upper for keyword in item.get("sqlMust", []))
    return required <= found and found.isdisjoint(forbidden) and keywords


def wrong_table_count(item, sql):
    found = sql_tables(sql)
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


def post(question, schema_scope):
    body = json.dumps(
        {"question": question, "schemaScope": schema_scope},
        ensure_ascii=False,
    ).encode("utf-8")
    request = urllib.request.Request(
        ENDPOINT,
        data=body,
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    started = time.perf_counter()
    with urllib.request.urlopen(request, timeout=180) as response:
        payload = json.loads(response.read().decode("utf-8"))
        status = response.status
    elapsed_ms = round((time.perf_counter() - started) * 1000)
    return status, payload, elapsed_ms


def one(item, schema_scope):
    status, payload, elapsed_ms = post(item["question"], schema_scope)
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
    }


def main():
    spec = json.loads(QUESTIONS.read_text(encoding="utf-8"))
    linked = []
    full = []
    for item in spec["questions"]:
        linked.append(one(item, "linked"))
        full.append(one(item, "full"))
    report = {
        "endpoint": ENDPOINT,
        "sourceQuestions": "tests/nl2sql/b2-questions.json",
        "runsKept": 1,
        "note": "同一套 Prompt 模板。linked 只放链接子集，full 放全部开放表。错误表是 SQL 里多出的表加上缺少的必要表。",
        "linked": summarize(linked),
        "full": summarize(full),
        "records": linked + full,
    }
    stamp(report, spec)
    RESULTS.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(
        f"linked correct={report['linked']['correct']} tokens={report['linked']['meanPromptTokens']} "
        f"genMs={report['linked']['meanGenerationMs']} wrongTables={report['linked']['wrongTables']}"
    )
    print(
        f"full correct={report['full']['correct']} tokens={report['full']['meanPromptTokens']} "
        f"genMs={report['full']['meanGenerationMs']} wrongTables={report['full']['wrongTables']}"
    )


if __name__ == "__main__":
    main()
