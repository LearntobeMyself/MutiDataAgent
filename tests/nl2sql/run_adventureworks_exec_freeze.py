"""Freeze one three-run AdventureWorks scorecard without touching product code.

Uses the same scoring as run_adventureworks_exec.py. Writes a new results file
named with the current commit and does not overwrite older scorecards.
Does not change prompts, the lexicon, thresholds, Top-K, or the question file.
"""

import hashlib
import json
import os
import platform
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp
import run_adventureworks_exec as runner

FOCUS = ["AWX-10", "AWX-18", "AWX-28", "AWX-41", "AWX-48"]


def dataset_sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def machine():
    return {
        "platform": platform.platform(),
        "processor": platform.processor(),
        "machine": platform.machine(),
        "logicalProcessors": os.cpu_count(),
        "python": platform.python_version(),
        "node": platform.node(),
    }


def path_count(records):
    return sum(1 for record in records if record["quoteMatch"] and record["linkMatch"])


def focus_rows(runs):
    rows = []
    for run in runs:
        for record in run["records"]:
            if record["id"] not in FOCUS:
                continue
            copied = dict(record)
            copied["run"] = run["run"]
            copied["crossJoinInSql"] = "CROSS JOIN" in (record.get("actualSql") or "").upper()
            rows.append(copied)
    return rows


def main():
    spec = json.loads(runner.QUESTIONS.read_text(encoding="utf-8"))
    runner.check_coverage(spec)
    runs = []
    for index in range(1, runner.RUNS + 1):
        run = runner.one_run(spec, index)
        run["requiredTablesAndPath"] = path_count(run["records"])
        run["requiredTablesAndPathAccuracy"] = round(run["requiredTablesAndPath"] / run["total"], 3)
        run["pathFailures"] = [
            record["id"] for record in run["records"] if not (record["quoteMatch"] and record["linkMatch"])
        ]
        runs.append(run)
    executed = [run["executed"] for run in runs]
    linked = [run["linked"] for run in runs]
    paths = [run["requiredTablesAndPath"] for run in runs]
    execution = [run["executionAccuracy"] for run in runs]
    tables = [run["tableAccuracy"] for run in runs]
    report = {
        "endpoint": runner.ASK,
        "catalog": "adventureworks",
        "sourceQuestions": "tests/nl2sql/adventureworks-exec-questions.json",
        "datasetSha256": dataset_sha(runner.QUESTIONS),
        "runsKept": runner.RUNS,
        "runsPlanned": runner.RUNS,
        "complete": True,
        "bestRunIsNotTheScore": True,
        "quoteCheck": 'required tables must appear as "Schema"."Table"',
        "scoring": "same result_matches, path_ok, and link_ok as run_adventureworks_exec.py",
        "machine": machine(),
        "executed": {"min": min(executed), "max": max(executed), "mean": round(sum(executed) / len(executed), 3)},
        "linked": {"min": min(linked), "max": max(linked), "mean": round(sum(linked) / len(linked), 3)},
        "requiredTablesAndPath": {"min": min(paths), "max": max(paths), "mean": round(sum(paths) / len(paths), 3)},
        "executionAccuracy": {"min": min(execution), "max": max(execution), "mean": round(sum(execution) / len(execution), 3)},
        "tableAccuracy": {"min": min(tables), "max": max(tables), "mean": round(sum(tables) / len(tables), 3)},
        "focus": focus_rows(runs),
        "runs": runs,
    }
    stamp(report, spec)
    short = report["gitCommit"][:7]
    results = runner.ROOT / f"adventureworks-exec-{short}-results.json"
    results.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(
        f"file={results.name} commit={report['gitCommit']} "
        f"executed min={report['executed']['min']} mean={report['executed']['mean']} max={report['executed']['max']} "
        f"linked min={report['linked']['min']} path min={report['requiredTablesAndPath']['min']} of {runs[0]['total']}"
    )


if __name__ == "__main__":
    main()
