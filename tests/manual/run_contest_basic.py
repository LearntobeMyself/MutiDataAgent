"""Ten concurrent passes of the contest's countable basic cases.

A1 is the 10 single-table Chinook questions. A2 is the 10 single-document
speaker-manual questions. The HTTP body is only the question, a fresh session
id, and a fresh request id. Expected values stay in the question files.
"""

from __future__ import annotations

import json
import sys
import threading
import time
import urllib.error
import urllib.request
from concurrent.futures import ThreadPoolExecutor, as_completed
from pathlib import Path

from openpyxl import Workbook

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
from rag_score import judge  # noqa: E402

ASK_URL = "http://127.0.0.1:8080/api/ask"
RUNS = 10
WORKERS = 10
A1 = json.loads((ROOT / "nl2sql" / "a1-questions.json").read_text(encoding="utf-8"))
A2 = json.loads((ROOT / "rag" / "a2-questions.json").read_text(encoding="utf-8"))
OUT_JSON = Path(__file__).resolve().parent / "contest-basic-results.json"
OUT_XLSX = Path(__file__).resolve().parent / "contest-basic-review.xlsx"

gate = threading.Semaphore(WORKERS)
start_lock = threading.Lock()
next_start = [0.0]


def wait_turn() -> None:
    with start_lock:
        now = time.monotonic()
        slot = max(now, next_start[0])
        next_start[0] = slot + 1.1
    delay = slot - time.monotonic()
    if delay > 0:
        time.sleep(delay)


def post(question: str, session_id: str, request_id: str) -> dict:
    body = json.dumps(
        {"question": question, "sessionId": session_id, "requestId": request_id},
        ensure_ascii=False,
    ).encode("utf-8")
    request = urllib.request.Request(
        ASK_URL,
        data=body,
        headers={"Content-Type": "application/json", "Accept": "application/json"},
    )
    for attempt in range(4):
        wait_turn()
        try:
            with gate:
                with urllib.request.urlopen(request, timeout=180) as response:
                    return json.loads(response.read().decode("utf-8"))
        except urllib.error.HTTPError as exc:
            if exc.code == 429 and attempt < 3:
                time.sleep(2 + attempt)
                continue
            raise
    raise RuntimeError("unreachable")


def cell_text(value) -> str:
    return "" if value is None else str(value).strip()


def sql_payload(data: dict) -> dict:
    for tool in data.get("toolResults") or []:
        if isinstance(tool, dict) and tool.get("toolName") == "sql":
            payload = tool.get("data")
            return payload if isinstance(payload, dict) else {}
    return {}


def rag_payload(data: dict) -> dict:
    for tool in data.get("toolResults") or []:
        if isinstance(tool, dict) and tool.get("toolName") == "rag":
            payload = tool.get("data")
            return payload if isinstance(payload, dict) else {}
    return {}


def numbers_in(rows) -> list[float]:
    found = []
    for row in rows or []:
        if not isinstance(row, dict):
            continue
        for value in row.values():
            text = cell_text(value).replace(",", "")
            try:
                found.append(float(text))
            except ValueError:
                continue
    return found


def strings_in(rows) -> list[str]:
    values = []
    for row in rows or []:
        if not isinstance(row, dict):
            continue
        for value in row.values():
            text = cell_text(value)
            if text:
                values.append(text)
    return values


def score_a1(item: dict, data: dict) -> tuple[bool, str]:
    expected = item["expected"]
    kind = item["kind"]
    rows = sql_payload(data).get("rows") or []
    answer = data.get("answer") or ""
    if kind in ("count", "field"):
        target = float(expected["value"])
        row_ok = any(abs(number - target) < 1e-9 for number in numbers_in(rows))
        text_ok = str(expected["value"]) in answer.replace(",", "")
    elif kind == "filter":
        blob = "\n".join(strings_in(rows))
        row_ok = all(piece in blob for piece in expected["contains"])
        text_ok = all(piece in answer for piece in expected["contains"])
    elif kind == "sort":
        ordered = expected["ordered"]
        row_ok = strings_in(rows)[: len(ordered)] == ordered
        text_ok = all(piece in answer for piece in ordered)
    else:
        return False, "未知题型"
    if row_ok and text_ok:
        return True, ""
    bits = []
    if not row_ok:
        bits.append("执行结果不符")
    if not text_ok:
        bits.append("回答文本不符")
    return False, "；".join(bits)


def score_a2(item: dict, data: dict) -> tuple[bool, str]:
    rag = rag_payload(data)
    sources = rag.get("sources") or []
    retrieval = rag.get("retrieval") or {}
    judged = judge(
        item,
        A2["documentName"],
        data.get("answer") or "",
        sources,
        retrieval.get("topK") or 5,
    )
    if judged["correct"]:
        return True, ""
    missing = []
    if not judged["pageHit"]:
        missing.append("页码未命中")
    if not judged["answerFact"]:
        missing.append("回答缺少事实")
    if not judged["recallAt5"]:
        missing.append("页内没有证据句")
    return False, "；".join(missing) or "未通过"


def cases() -> list[dict]:
    rows = []
    for item in A1["questions"]:
        rows.append({"track": "NL2SQL", **item})
    for item in A2["questions"]:
        rows.append({"track": "RAG", **item})
    return rows


def one_pass(run: int) -> list[dict]:
    records = []
    for item in cases():
        session_id = f"contest-{item['id']}-r{run}-{time.time_ns()}"
        request_id = f"req-{item['id']}-r{run}-{time.time_ns()}"
        started = time.perf_counter()
        payload = post(item["question"], session_id, request_id)
        elapsed = round((time.perf_counter() - started) * 1000)
        data = payload.get("data") or {}
        ok, deviation = (
            score_a1(item, data) if item["track"] == "NL2SQL" else score_a2(item, data)
        )
        if payload.get("success") is not True:
            ok = False
            deviation = deviation or "接口未成功"
        record = {
            "run": run,
            "id": item["id"],
            "track": item["track"],
            "question": item["question"],
            "pass": ok,
            "deviation": deviation,
            "answer": data.get("answer") or "",
            "ms": elapsed,
        }
        records.append(record)
        print(f"r{run} {item['id']} {'PASS' if ok else 'FAIL'}", flush=True)
    return records


def main() -> None:
    all_rows: list[dict] = []
    with ThreadPoolExecutor(max_workers=WORKERS) as pool:
        futures = [pool.submit(one_pass, run) for run in range(1, RUNS + 1)]
        for future in as_completed(futures):
            all_rows.extend(future.result())
    by_run: dict[int, list[dict]] = {}
    by_case: dict[str, list[dict]] = {}
    for row in all_rows:
        by_run.setdefault(row["run"], []).append(row)
        by_case.setdefault(row["id"], []).append(row)
    run_scores = [sum(1 for row in by_run[run] if row["pass"]) for run in range(1, RUNS + 1)]
    per_case = []
    for item in cases():
        rows = by_case[item["id"]]
        passed = sum(1 for row in rows if row["pass"])
        deviations = sorted({row["deviation"] for row in rows if row["deviation"]})
        per_case.append(
            {
                "id": item["id"],
                "track": item["track"],
                "question": item["question"],
                "passed": passed,
                "deviation": " | ".join(deviations),
            }
        )
    sql_hits = sum(row["passed"] for row in per_case if row["track"] == "NL2SQL")
    rag_hits = sum(row["passed"] for row in per_case if row["track"] == "RAG")
    summary = {
        "runs": run_scores,
        "questions": 20,
        "averageCorrect": round(sum(run_scores) / RUNS, 2),
        "averageAccuracy": round(sum(run_scores) / (RUNS * 20), 4),
        "nl2sqlCorrectOutOf100": sql_hits,
        "ragCorrectOutOf100": rag_hits,
        "perCase": per_case,
        "rows": all_rows,
    }
    OUT_JSON.write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")
    book = Workbook()
    sheet = book.active
    sheet.title = "提问与偏差"
    sheet.append(["轮次", "题号", "赛道", "问题", "通过", "偏差", "回答", "耗时毫秒"])
    for row in sorted(all_rows, key=lambda item: (item["run"], item["id"])):
        sheet.append(
            [
                row["run"],
                row["id"],
                row["track"],
                row["question"],
                "通过" if row["pass"] else "未通过",
                row["deviation"],
                row["answer"],
                row["ms"],
            ]
        )
    review = book.create_sheet("综合查看")
    review.append(["题号", "赛道", "问题", "10次通过", "偏差"])
    for row in per_case:
        review.append([row["id"], row["track"], row["question"], row["passed"], row["deviation"]])
    review.append([])
    review.append(["十次答对题数", ", ".join(str(score) for score in run_scores)])
    review.append(["平均答对", summary["averageCorrect"]])
    review.append(["平均准确率", summary["averageAccuracy"]])
    review.append(["问数 10题×10次 答对", sql_hits])
    review.append(["问答 10题×10次 答对", rag_hits])
    book.save(OUT_XLSX)
    print(json.dumps({k: summary[k] for k in (
        "runs", "averageCorrect", "averageAccuracy", "nl2sqlCorrectOutOf100", "ragCorrectOutOf100", "perCase"
    )}, ensure_ascii=False), flush=True)


if __name__ == "__main__":
    main()
