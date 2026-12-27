"""Replay the finals simulation without putting gold into the request.

Saves the full response as JSON, so a long answer is not cut off by a spreadsheet cell.
"""

from __future__ import annotations

import json
import sys
import time
import urllib.request
from pathlib import Path

from openpyxl import load_workbook

from score_final_judge_simulation import GOLD_XLSX, load_sheet, score_case, unwrap

ROOT = Path(__file__).resolve().parent
INPUT_XLSX = ROOT / "final-judge-simulation-runner-input.xlsx"
ASK_URL = "http://127.0.0.1:8080/api/ask"


def load_questions() -> list[dict]:
    wb = load_workbook(INPUT_XLSX, read_only=True, data_only=True)
    ws = wb["盲测输入"]
    rows = list(ws.iter_rows(values_only=True))
    wb.close()
    header = [str(cell) if cell is not None else "" for cell in rows[0]]
    records = []
    for row in rows[1:]:
        if not row or row[0] in (None, ""):
            continue
        records.append({header[i]: row[i] if i < len(row) else None for i in range(len(header))})
    records.sort(key=lambda item: int(item["runOrder"]))
    return records


def post(question: str, session_id: str, request_id: str, catalog) -> tuple[int, str]:
    body = {
        "question": question,
        "sessionId": session_id,
        "requestId": request_id,
    }
    if catalog is not None and str(catalog).strip():
        body["catalog"] = str(catalog).strip()
    payload = json.dumps(body, ensure_ascii=False).encode("utf-8")
    request = urllib.request.Request(
        ASK_URL,
        data=payload,
        headers={"Content-Type": "application/json", "Accept": "application/json"},
    )
    with urllib.request.urlopen(request, timeout=180) as response:
        return response.status, response.read().decode("utf-8")


def run_once(label: str) -> dict:
    gold = {str(row["caseId"]): row for row in load_sheet(GOLD_XLSX, "测试用例")}
    cases = []
    for item in load_questions():
        case_id = str(item["caseId"])
        session_id = f"{item.get('sessionId') or 'single'}-{label}"
        request_id = f"{item.get('requestId') or case_id}-{label}-{time.time_ns()}"
        question = "" if item.get("question") is None else str(item["question"])
        status, raw = post(question, session_id, request_id, item.get("catalog"))
        data = unwrap(raw)
        scored = score_case(gold[case_id], data)
        scored["question"] = question
        scored["http"] = status
        cases.append(scored)
        print(
            f"{case_id} {'PASS' if scored['pass'] else 'FAIL'} http={status}",
            flush=True,
        )
    passed = sum(1 for item in cases if item["pass"])
    report = {
        "label": label,
        "total": len(cases),
        "passed": passed,
        "failed": len(cases) - passed,
        "failures": [
            {
                "caseId": item["caseId"],
                "failures": item["failures"],
                "notes": item["notes"],
            }
            for item in cases
            if not item["pass"]
        ],
    }
    out = ROOT / f"final-judge-pass-{label}.json"
    out.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps({"label": label, "passed": passed, "failed": report["failed"]}, ensure_ascii=False), flush=True)
    return report


def main() -> int:
    label = sys.argv[1] if len(sys.argv) > 1 else "fix1"
    runs = int(sys.argv[2]) if len(sys.argv) > 2 else 1
    summaries = []
    for index in range(1, runs + 1):
        run_label = label if runs == 1 else f"{label}-r{index}"
        summaries.append(run_once(run_label))
    if runs > 1:
        rates = [item["passed"] for item in summaries]
        average = sum(rates) / len(rates)
        print(json.dumps({"runs": rates, "average": average}, ensure_ascii=False), flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
