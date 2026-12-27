"""Run the Chinook 11-table basic frozen set three times through /api/ask.

Keeps every run. Does not replace the score with the best run, and does not
change prompts, the lexicon, thresholds, or Top-K.
"""

import json
import re
import time
import urllib.request
import uuid
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

ROOT = Path(__file__).resolve().parent
QUESTIONS = ROOT / "chinook-basic-questions.json"
RESULTS = ROOT / "chinook-basic-results.json"
ASK = "http://localhost:8080/api/ask"
RUNS = 3
MAX_ROWS = 3
TABLES = [
    "Artist",
    "Album",
    "Track",
    "Genre",
    "MediaType",
    "Playlist",
    "PlaylistTrack",
    "Customer",
    "Employee",
    "Invoice",
    "InvoiceLine",
]
FOREIGN_KEYS = [
    "Album.ArtistId->Artist.ArtistId",
    "Track.AlbumId->Album.AlbumId",
    "Track.GenreId->Genre.GenreId",
    "Track.MediaTypeId->MediaType.MediaTypeId",
    "Customer.SupportRepId->Employee.EmployeeId",
    "Employee.ReportsTo->Employee.EmployeeId",
    "Invoice.CustomerId->Customer.CustomerId",
    "InvoiceLine.InvoiceId->Invoice.InvoiceId",
    "InvoiceLine.TrackId->Track.TrackId",
    "PlaylistTrack.PlaylistId->Playlist.PlaylistId",
    "PlaylistTrack.TrackId->Track.TrackId",
]
TABLE_REF = re.compile(r"\b(?:FROM|JOIN)\s+`?([A-Za-z_][A-Za-z0-9_]*)`?", re.IGNORECASE)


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
    if len(rows or []) > MAX_ROWS:
        return False
    if "value" in expected:
        target = float(expected["value"])
        return any(abs(number - target) < 0.01 for number in numbers_in(rows))
    blob = "\n".join(strings_in(rows))
    return all(item in blob for item in expected.get("contains", []))


def sql_tables(sql):
    return {name.lower() for name in TABLE_REF.findall(sql or "")}


def path_ok(item, sql):
    found = sql_tables(sql)
    required = {name.lower() for name in item["requiredTables"]}
    forbidden = {name.lower() for name in item.get("forbiddenTables", [])}
    return required <= found and found.isdisjoint(forbidden)


def sql_payload(data):
    for tool in data.get("toolResults") or []:
        if tool.get("toolName") == "sql":
            return tool.get("data") or {}
    result = data.get("result")
    if isinstance(result, dict) and "rows" in result:
        return result
    return {}


def post(question):
    body = json.dumps(
        {"question": question, "sessionId": "cb-basic-" + uuid.uuid4().hex},
        ensure_ascii=False,
    ).encode("utf-8")
    request = urllib.request.Request(
        ASK,
        data=body,
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    started = time.perf_counter()
    with urllib.request.urlopen(request, timeout=180) as response:
        payload = json.loads(response.read().decode("utf-8"))
        status = response.status
    return status, payload, round((time.perf_counter() - started) * 1000)


def check_coverage(spec):
    questions = spec["questions"]
    if len(questions) < 15:
        raise SystemExit(f"need at least 15 questions, found {len(questions)}")
    located = {name for item in questions for name in item.get("locates", [])}
    missing_tables = [name for name in TABLES if name not in located]
    if missing_tables:
        raise SystemExit("missing table location: " + ", ".join(missing_tables))
    found_fk = {item.get("fk") for item in questions}
    missing_fk = [name for name in FOREIGN_KEYS if name not in found_fk]
    if missing_fk:
        raise SystemExit("missing foreign key: " + ", ".join(missing_fk))
    kinds = {item["kind"] for item in questions}
    for kind in ("empty", "null", "duplicate", "distinct"):
        if kind not in kinds:
            raise SystemExit(f"missing kind: {kind}")


def one_run(spec, run_index):
    records = []
    for item in spec["questions"]:
        status, payload, elapsed_ms = post(item["question"])
        data = payload.get("data") or {}
        sql_data = sql_payload(data)
        rows = sql_data.get("rows") or []
        sql = sql_data.get("sql") or ""
        matched = result_matches(item["expected"], rows)
        linked = path_ok(item, sql)
        ok = status == 200 and payload.get("success") is True and matched and linked
        records.append(
            {
                "id": item["id"],
                "kind": item["kind"],
                "question": item["question"],
                "success": ok,
                "resultMatch": matched,
                "pathMatch": linked,
                "actualSql": sql,
                "actualRows": rows,
                "answer": data.get("answer"),
                "error": sql_data.get("error") or (None if payload.get("success") else payload.get("message")),
                "elapsedMs": elapsed_ms,
            }
        )
        print(
            f"run {run_index} {item['id']} success={ok} result={matched} path={linked} elapsedMs={elapsed_ms}",
            flush=True,
        )
    correct = sum(1 for record in records if record["success"])
    return {
        "run": run_index,
        "correct": correct,
        "total": len(records),
        "accuracy": round(correct / len(records), 3) if records else 0,
        "failures": [record["id"] for record in records if not record["success"]],
        "records": records,
    }


def main():
    spec = json.loads(QUESTIONS.read_text(encoding="utf-8"))
    check_coverage(spec)
    runs = [one_run(spec, index) for index in range(1, RUNS + 1)]
    accuracies = [run["accuracy"] for run in runs]
    corrects = [run["correct"] for run in runs]
    report = stamp(
        {
            "endpoint": ASK,
            "sourceQuestions": "tests/nl2sql/chinook-basic-questions.json",
            "runsKept": RUNS,
            "bestRunIsNotTheScore": True,
            "tables": TABLES,
            "foreignKeys": FOREIGN_KEYS,
            "correct": {"min": min(corrects), "max": max(corrects), "mean": round(sum(corrects) / len(corrects), 3)},
            "accuracy": {"min": min(accuracies), "max": max(accuracies), "mean": round(sum(accuracies) / len(accuracies), 3)},
            "runs": runs,
        },
        spec,
    )
    RESULTS.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(
        f"correct min={report['correct']['min']} mean={report['correct']['mean']} max={report['correct']['max']} "
        f"of {runs[0]['total']}"
    )
    if report["accuracy"]["min"] < 0.9:
        raise SystemExit(1)


if __name__ == "__main__":
    main()
