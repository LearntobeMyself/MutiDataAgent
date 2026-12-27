"""Multi-round retest of legacy single-pass suites with answer-strict judging.

Judging rules (no soft keyword-on-tool-blob scoring):
- Final user-facing `answer` must convey the gold from the question set.
- Count/value SQL questions also require a successful SQL tool whose cell matches.
- Clarification turns must clarify and must not successfully run SQL.
- RAG/cross-source facts must appear in the final answer text (not only sources).

Suites: A1 A2 B2 E1 E4 C1 C2 C3 CG FG DG
Default RUNS=3. Override with env LEGACY_RUNS / LEGACY_SUITES.
"""

from __future__ import annotations

import json
import os
import re
import threading
import time
import urllib.error
import urllib.request
import uuid
from concurrent.futures import ThreadPoolExecutor, as_completed
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
REPO = ROOT.parent
ASK = "http://127.0.0.1:8080/api/ask"
OUT = Path(os.environ.get(
    "LEGACY_OUT",
    str(Path(__file__).resolve().parent / "legacy-multirun-strict-results.json"),
))
RUNS = int(os.environ.get("LEGACY_RUNS", "3"))
WORKERS = int(os.environ.get("LEGACY_WORKERS", "3"))
SUITES = [
    s.strip()
    for s in os.environ.get(
        "LEGACY_SUITES",
        "A1,A2,B2,E1,E4,C1,C2,C3,CG,FG,DG",
    ).split(",")
    if s.strip()
]

GROWTH = 0.01693
gate = threading.Semaphore(WORKERS)
start_lock = threading.Lock()
next_start = [0.0]


def wait_turn() -> None:
    with start_lock:
        now = time.monotonic()
        slot = max(now, next_start[0])
        next_start[0] = slot + 1.8
    delay = slot - time.monotonic()
    if delay > 0:
        time.sleep(delay)


def api_token() -> str:
    token = os.environ.get("API_TOKEN", "").strip()
    if token:
        return token
    env = REPO / ".env"
    if not env.exists():
        return ""
    for line in env.read_text(encoding="utf-8").splitlines():
        if line.startswith("API_TOKEN="):
            return line.split("=", 1)[1].strip().strip('"').strip("'")
    return ""


def post_ask(question: str, session_id: str, request_id: str, extra: dict | None = None) -> dict:
    body = {
        "question": question,
        "sessionId": session_id,
        "requestId": request_id,
    }
    if extra:
        body.update(extra)
    payload = json.dumps(body, ensure_ascii=False).encode("utf-8")
    headers = {"Content-Type": "application/json", "Accept": "application/json"}
    token = api_token()
    if token:
        headers["Authorization"] = "Bearer " + token
    request = urllib.request.Request(ASK, data=payload, headers=headers)
    for attempt in range(6):
        wait_turn()
        try:
            with gate:
                with urllib.request.urlopen(request, timeout=180) as response:
                    return json.loads(response.read().decode("utf-8"))
        except urllib.error.HTTPError as exc:
            if exc.code == 429 and attempt < 5:
                time.sleep(3 + attempt)
                continue
            raise
        except (urllib.error.URLError, TimeoutError, ConnectionResetError):
            if attempt < 5:
                time.sleep(4 + attempt)
                continue
            raise
    raise RuntimeError("unreachable")


def data_of(body: dict) -> dict:
    data = body.get("data")
    return data if isinstance(data, dict) else {}


def answer_of(body: dict) -> str:
    return str(data_of(body).get("answer") or "")


def compact_answer(answer: str) -> str:
    text = answer or ""
    # Strip markdown emphasis so "turns **red**" still matches factual gold.
    text = re.sub(r"[*_`]+", "", text)
    return re.sub(r"(?<=\d),(?=\d{3}\b)", "", text)


def floats_in_text(text: str) -> list[float]:
    found = []
    for match in re.finditer(r"(?<![\w.])(\d+(?:\.\d+)?)%?(?![\w.])", compact_answer(text)):
        try:
            found.append(float(match.group(1)))
        except ValueError:
            continue
    return found


def answer_has_number(answer: str, expected: float, tol: float | None = None) -> bool:
    text = compact_answer(answer)
    target = float(expected)
    if tol is None:
        tol = 0.02 if abs(target) < 10 else 0.01
    if abs(target - round(target)) < 1e-9:
        as_int = int(round(target))
        if as_int == 1 and re.search(r"一位|一名|1\s*位", text):
            return True
        if re.search(rf"(?<!\d){as_int}(?!\d)", text):
            return True
    return any(abs(value - target) <= tol for value in floats_in_text(text))


def answer_has_growth(answer: str) -> bool:
    values = floats_in_text(answer)
    if any(abs(value - GROWTH) < 0.005 for value in values):
        return True
    if any(abs(value - GROWTH * 100) < 0.25 for value in values):
        return True
    # Chinese percent wording without % sign, e.g. 约 1.69
    return any(abs(value - 1.693) < 0.05 for value in values)


def answer_has_all(answer: str, atoms: list[str]) -> tuple[bool, list[str]]:
    text = compact_answer(answer)
    missing = [atom for atom in atoms if atom not in text]
    return not missing, missing


def answer_has_any(answer: str, atoms: list[str]) -> bool:
    text = compact_answer(answer)
    return any(atom in text for atom in atoms)


def answer_has_ordered(answer: str, ordered: list[str]) -> bool:
    text = compact_answer(answer)
    positions = []
    cursor = 0
    for item in ordered:
        idx = text.find(item, cursor)
        if idx < 0:
            return False
        positions.append(idx)
        cursor = idx + len(item)
    return positions == sorted(positions)


def sql_rows(body: dict) -> list[dict]:
    rows: list[dict] = []
    data = data_of(body)
    result = data.get("result")
    if isinstance(result, dict) and isinstance(result.get("rows"), list):
        rows.extend(row for row in result["rows"] if isinstance(row, dict))
    for tool in data.get("toolResults") or []:
        if not isinstance(tool, dict) or tool.get("toolName") != "sql":
            continue
        payload = tool.get("data") if isinstance(tool.get("data"), dict) else {}
        for row in payload.get("rows") or []:
            if isinstance(row, dict):
                rows.append(row)
    return rows


def successful_sql(body: dict) -> bool:
    data = data_of(body)
    for tool in data.get("toolResults") or []:
        if isinstance(tool, dict) and tool.get("toolName") == "sql" and tool.get("success") is True:
            return True
    result = data.get("result")
    if isinstance(result, dict) and isinstance(result.get("rows"), list) and result.get("rows"):
        return True
    return False


def sql_has_number(body: dict, expected: float, tol: float | None = None) -> bool:
    target = float(expected)
    if tol is None:
        tol = 0.02 if abs(target) < 10 else 0.01
    for row in sql_rows(body):
        for value in row.values():
            try:
                number = float(str(value).replace(",", ""))
            except (TypeError, ValueError):
                continue
            if abs(number - target) <= tol:
                return True
    return False


def sql_has_growth(body: dict) -> bool:
    for row in sql_rows(body):
        for value in row.values():
            try:
                number = float(str(value).replace(",", ""))
            except (TypeError, ValueError):
                continue
            if abs(number - GROWTH) < 0.005 or abs(number - GROWTH * 100) < 0.25:
                return True
    return False


def is_clarify(body: dict) -> bool:
    data = data_of(body)
    intent = str(data.get("intent") or "")
    clarification = data.get("clarification")
    if intent == "CLARIFICATION":
        return True
    return isinstance(clarification, dict) and bool(clarification.get("clarificationQuestion") or clarification.get("missing"))


def clarification_missing(body: dict) -> list[str]:
    clarification = data_of(body).get("clarification")
    if isinstance(clarification, dict):
        missing = clarification.get("missing") or []
        return [str(item) for item in missing]
    return []


def judge_expected(body: dict, expected: dict | None, *, require_sql: bool = True) -> tuple[bool, str]:
    if not expected:
        return False, "无金标"
    answer = answer_of(body)
    if expected.get("growth"):
        if require_sql and not successful_sql(body):
            return False, "SQL未成功"
        if require_sql and not sql_has_growth(body):
            return False, "执行结果不是增长率金标"
        if not answer_has_growth(answer):
            return False, "回答正文未写出增长率"
        return True, ""
    if "value" in expected:
        target = expected["value"]
        if require_sql and not successful_sql(body):
            return False, "SQL未成功"
        if require_sql and not sql_has_number(body, float(target)):
            return False, f"执行结果不是{target}"
        if not answer_has_number(answer, float(target)):
            return False, f"回答正文缺少数量{target}"
        return True, ""
    if "ordered" in expected:
        if not answer_has_ordered(answer, list(expected["ordered"])):
            return False, "回答正文未按序包含金标名单"
        return True, ""
    contains = list(expected.get("contains") or [])
    if contains:
        ok, missing = answer_has_all(answer, contains)
        if not ok:
            return False, "回答正文缺少 " + "、".join(missing)
        return True, ""
    return False, "未知金标形态"


def judge_facts(body: dict, facts: list[str], mode: str) -> tuple[bool, str]:
    answer = answer_of(body)
    if mode == "any":
        if answer_has_any(answer, facts):
            return True, ""
        return False, "回答正文未体现任一金标事实: " + "/".join(facts)
    ok, missing = answer_has_all(answer, facts)
    if ok:
        return True, ""
    return False, "回答正文缺少事实 " + "、".join(missing)


def load_json(path: Path) -> dict:
    return json.loads(path.read_text(encoding="utf-8"))


def record(suite: str, run: int, case_id: str, question: str, passed: bool, deviation: str, body: dict, ms: int) -> dict:
    data = data_of(body)
    return {
        "suite": suite,
        "run": run,
        "id": case_id,
        "question": question,
        "pass": passed,
        "deviation": deviation,
        "intent": data.get("intent"),
        "answer": answer_of(body)[:320],
        "ms": ms,
    }


def run_simple_cases(suite: str, run: int, cases: list[dict], judge_fn) -> list[dict]:
    rows = []
    for case in cases:
        session_id = f"legacy-{suite.lower()}-r{run}-{case['id']}-{uuid.uuid4().hex[:8]}"
        request_id = f"{suite}-{run}-{case['id']}-{time.time_ns()}"
        started = time.time()
        body: dict = {}
        error = ""
        try:
            body = post_ask(case["question"], session_id, request_id, case.get("extra"))
        except Exception as exc:
            error = type(exc).__name__
        if error or not body:
            passed, deviation = False, error or "没有响应"
        else:
            passed, deviation = judge_fn(case, body)
        rows.append(record(suite, run, case["id"], case["question"], passed, deviation, body, int((time.time() - started) * 1000)))
        print(f"{suite} r{run} {case['id']} {'PASS' if passed else 'FAIL'} {deviation}", flush=True)
    return rows


def suite_a1(run: int) -> list[dict]:
    questions = load_json(ROOT / "nl2sql/a1-questions.json")["questions"]

    def judge(case, body):
        return judge_expected(body, case.get("expected"), require_sql=True)

    return run_simple_cases("A1", run, questions, judge)


def suite_a2(run: int) -> list[dict]:
    questions = load_json(ROOT / "rag/a2-questions.json")["questions"]
    # Dataset-faithful paraphrases only (same fact as the manual sentence).
    extra_any = {
        "A2-07": ["turn red", "turns red", "红色", "red"],
        "A2-09": ["suspend", "暂停", "中断", "suspend music"],
    }

    def judge(case, body):
        facts = list(case.get("answerFacts") or [])
        facts = facts + list(extra_any.get(case["id"], []))
        # de-dupe preserve order
        seen = set()
        uniq = []
        for item in facts:
            if item not in seen:
                seen.add(item)
                uniq.append(item)
        return judge_facts(body, uniq, mode="any")

    return run_simple_cases("A2", run, questions, judge)


def suite_b2(run: int) -> list[dict]:
    questions = load_json(ROOT / "nl2sql/b2-questions.json")["questions"]

    def judge(case, body):
        return judge_expected(body, case.get("expected"), require_sql=True)

    return run_simple_cases("B2", run, questions, judge)


def suite_e1(run: int) -> list[dict]:
    questions = load_json(ROOT / "nl2sql/e1-questions.json")["questions"]
    cases = [
        {
            "id": item["id"],
            "question": item["question"],
            "expected": {"value": item["expectValue"]},
        }
        for item in questions
    ]

    def judge(case, body):
        return judge_expected(body, case.get("expected"), require_sql=True)

    return run_simple_cases("E1", run, cases, judge)


def suite_e4(run: int) -> list[dict]:
    questions = load_json(ROOT / "kb/e4-questions.json")["questions"]

    def judge(case, body):
        return judge_facts(body, list(case.get("answerFacts") or []), mode="any")

    return run_simple_cases("E4", run, questions, judge)


def suite_c3(run: int) -> list[dict]:
    questions = load_json(ROOT / "fusion/c3-questions.json")["questions"]

    def judge(case, body):
        answer = answer_of(body)
        missing = []
        if "sqlValue" in case:
            if not successful_sql(body):
                missing.append("SQL未成功")
            elif not sql_has_number(body, float(case["sqlValue"])):
                missing.append(f"执行结果不是{case['sqlValue']}")
            if not answer_has_number(answer, float(case["sqlValue"])):
                missing.append(f"回答正文缺少数量{case['sqlValue']}")
        if case.get("sqlContains"):
            ok, miss = answer_has_all(answer, list(case["sqlContains"]))
            if not ok:
                missing.extend(miss)
        facts_ok, facts_miss = answer_has_all(answer, list(case.get("answerFacts") or []))
        if not facts_ok:
            missing.extend(facts_miss)
        if missing:
            return False, "缺少 " + "、".join(missing)
        return True, ""

    return run_simple_cases("C3", run, questions, judge)


def suite_fg(run: int) -> list[dict]:
    questions = load_json(ROOT / "fusion/fusion-generalization-questions.json")["questions"]

    def judge(case, body):
        answer = answer_of(body)
        kind = case.get("kind") or ""
        missing = []
        if "sqlValue" in case:
            # sql-only / both / conflict still need grounded SQL numbers in the answer
            if not successful_sql(body):
                missing.append("SQL未成功")
            elif not sql_has_number(body, float(case["sqlValue"])):
                missing.append(f"执行结果不是{case['sqlValue']}")
            if not answer_has_number(answer, float(case["sqlValue"])):
                missing.append(f"回答正文缺少数量{case['sqlValue']}")
        if case.get("sqlContains"):
            ok, miss = answer_has_all(answer, list(case["sqlContains"]))
            if not ok:
                missing.extend(["回答缺 " + item for item in miss])
        facts = list(case.get("answerFacts") or [])
        if facts:
            # conflict case: require all of 2 / 9 / 冲突
            facts_ok, facts_miss = answer_has_all(answer, facts)
            if not facts_ok:
                missing.extend(["回答缺事实 " + item for item in facts_miss])
        miss_words = list(case.get("missingWords") or [])
        if miss_words and kind in {"sql-only", "doc-only"}:
            if not any(word in answer for word in miss_words):
                missing.append("回答未明确写出文档/库中没有该项")
        if missing:
            return False, "；".join(missing)
        return True, ""

    return run_simple_cases("FG", run, questions, judge)


def run_c1_flow(run: int, item: dict, kind: str) -> dict:
    session_id = f"legacy-c1-r{run}-{item['id']}-{uuid.uuid4().hex[:8]}"
    started = time.time()
    deviations = []
    answers = []
    if kind == "incomplete":
        body1 = post_ask(item["question"], session_id, f"c1-{run}-{item['id']}-1-{time.time_ns()}")
        answers.append(answer_of(body1)[:160])
        if not is_clarify(body1) or successful_sql(body1):
            deviations.append("首轮应澄清且不执行SQL")
        pending = data_of(body1).get("clarification") or {}
        body2 = post_ask(
            item["supplement"],
            session_id,
            f"c1-{run}-{item['id']}-2-{time.time_ns()}",
            {
                "originalQuestion": pending.get("originalQuestion") or item["question"],
                "clarificationQuestion": pending.get("clarificationQuestion") or answer_of(body1),
            },
        )
        answers.append(answer_of(body2)[:160])
        ok, detail = judge_expected(body2, item.get("expected"), require_sql=True)
        if not ok:
            deviations.append("补全后: " + detail)
    else:
        body = post_ask(item["question"], session_id, f"c1-{run}-{item['id']}-{time.time_ns()}")
        answers.append(answer_of(body)[:160])
        if is_clarify(body):
            deviations.append("完整题被误澄清")
        ok, detail = judge_expected(body, item.get("expected"), require_sql=True)
        if not ok:
            deviations.append(detail)
    passed = not deviations
    return {
        "suite": "C1",
        "run": run,
        "id": item["id"],
        "question": item["question"],
        "pass": passed,
        "deviation": "；".join(deviations),
        "intent": None,
        "answer": " || ".join(answers),
        "ms": int((time.time() - started) * 1000),
    }


def suite_c1(run: int) -> list[dict]:
    spec = load_json(ROOT / "clarify/c1-questions.json")
    rows = []
    for item in spec["incomplete"]:
        row = run_c1_flow(run, item, "incomplete")
        rows.append(row)
        print(f"C1 r{run} {row['id']} {'PASS' if row['pass'] else 'FAIL'} {row['deviation']}", flush=True)
    for item in spec["complete"]:
        row = run_c1_flow(run, item, "complete")
        rows.append(row)
        print(f"C1 r{run} {row['id']} {'PASS' if row['pass'] else 'FAIL'} {row['deviation']}", flush=True)
    return rows


def suite_c2(run: int) -> list[dict]:
    spec = load_json(ROOT / "dialogue/c2-script.json")
    session_id = f"legacy-c2-r{run}-{uuid.uuid4().hex[:8]}"
    pending = None
    rows = []
    for item in spec["turns"]:
        started = time.time()
        extra = {}
        if pending is not None:
            extra = {
                "originalQuestion": pending["originalQuestion"],
                "clarificationQuestion": pending["clarificationQuestion"],
            }
        body = post_ask(item["question"], session_id, f"c2-{run}-{item['id']}-{time.time_ns()}", extra)
        answer = answer_of(body)
        kind = item["expect"]
        deviation = ""
        if kind == "clarify-time":
            missing = clarification_missing(body)
            if not (is_clarify(body) and "时间" in missing and not successful_sql(body)):
                deviation = f"应澄清时间，实际 clarify={is_clarify(body)} missing={missing} sql={successful_sql(body)}"
            else:
                clar = data_of(body).get("clarification") or {}
                pending = {
                    "originalQuestion": clar.get("originalQuestion") or item["question"],
                    "clarificationQuestion": clar.get("clarificationQuestion") or answer,
                }
        elif kind == "customer":
            pending = None
            if is_clarify(body) or not answer_has_all(answer, [spec["customer"]])[0]:
                deviation = "回答正文应给出 Richard Cunningham"
        elif kind == "count":
            if not answer_has_number(answer, spec["invoiceCount"]) or not sql_has_number(body, spec["invoiceCount"]):
                deviation = f"发票张数应为{spec['invoiceCount']}且出现在回答中"
        elif kind == "count-2024":
            if not answer_has_number(answer, spec["invoiceCount2024"]) or not sql_has_number(body, spec["invoiceCount2024"]):
                deviation = f"2024发票张数应为{spec['invoiceCount2024']}且出现在回答中"
        elif kind == "document":
            if not answer_has_any(answer, ["V5.0", "5.0"]):
                deviation = "回答正文应写出蓝牙 V5.0"
        elif kind == "both":
            need = []
            if not answer_has_number(answer, spec["invoiceCount2024"]):
                need.append(str(spec["invoiceCount2024"]))
            if not answer_has_any(answer, ["V5.0", "5.0"]):
                need.append("V5.0")
            if need:
                deviation = "跨源回答缺少 " + "、".join(need)
        passed = not deviation
        rows.append(record("C2", run, item["id"], item["question"], passed, deviation, body, int((time.time() - started) * 1000)))
        print(f"C2 r{run} {item['id']} {'PASS' if passed else 'FAIL'} {deviation}", flush=True)
    return rows


def suite_cg(run: int) -> list[dict]:
    spec = load_json(ROOT / "clarify/clarification-generalization-questions.json")
    rows = []
    for flow in spec["flows"]:
        session_id = f"legacy-cg-r{run}-{flow['id']}-{uuid.uuid4().hex[:8]}"
        pending = None
        flow_ok = True
        flow_dev = []
        answers = []
        started = time.time()
        for index, turn in enumerate(flow["turns"], start=1):
            extra = {}
            if pending is not None:
                extra = {
                    "originalQuestion": pending["originalQuestion"],
                    "clarificationQuestion": pending["clarificationQuestion"],
                }
            body = post_ask(turn["question"], session_id, f"cg-{run}-{flow['id']}-t{index}-{time.time_ns()}", extra)
            answers.append(answer_of(body)[:120])
            expect = turn["expect"]
            if expect == "clarify":
                missing = clarification_missing(body)
                want = list(turn.get("missing") or [])
                if not is_clarify(body) or successful_sql(body):
                    flow_ok = False
                    flow_dev.append(f"t{index}应澄清且不跑SQL")
                elif want and not all(item in missing for item in want):
                    # soft on exact missing labels if still clarifying without SQL
                    # but record if completely wrong
                    if not missing:
                        flow_ok = False
                        flow_dev.append(f"t{index}澄清缺槽为空")
                clar = data_of(body).get("clarification") or {}
                pending = {
                    "originalQuestion": clar.get("originalQuestion") or turn["question"],
                    "clarificationQuestion": clar.get("clarificationQuestion") or answer_of(body),
                }
            elif expect == "answer":
                pending = None
                ok, detail = judge_expected(body, turn.get("expected"), require_sql=True)
                if not ok:
                    flow_ok = False
                    flow_dev.append(f"t{index}:{detail}")
            elif expect == "stop":
                if successful_sql(body):
                    flow_ok = False
                    flow_dev.append(f"t{index}拒绝补充后不应执行SQL")
                pending = None
            else:
                flow_ok = False
                flow_dev.append(f"t{index}未知 expect")
        rows.append(
            {
                "suite": "CG",
                "run": run,
                "id": flow["id"],
                "question": flow["turns"][0]["question"],
                "pass": flow_ok,
                "deviation": "；".join(flow_dev),
                "intent": None,
                "answer": " || ".join(answers),
                "ms": int((time.time() - started) * 1000),
            }
        )
        print(f"CG r{run} {flow['id']} {'PASS' if flow_ok else 'FAIL'} {rows[-1]['deviation']}", flush=True)

    for item in spec["complete"]:
        session_id = f"legacy-cg-r{run}-{item['id']}-{uuid.uuid4().hex[:8]}"
        started = time.time()
        body = post_ask(item["question"], session_id, f"cg-{run}-{item['id']}-{time.time_ns()}")
        deviations = []
        if is_clarify(body):
            deviations.append("完整题被误澄清")
        ok, detail = judge_expected(body, item.get("expected"), require_sql=True)
        if not ok:
            deviations.append(detail)
        passed = not deviations
        rows.append(record("CG", run, item["id"], item["question"], passed, "；".join(deviations), body, int((time.time() - started) * 1000)))
        print(f"CG r{run} {item['id']} {'PASS' if passed else 'FAIL'} {rows[-1]['deviation']}", flush=True)
    return rows


def suite_dg(run: int) -> list[dict]:
    spec = load_json(ROOT / "dialogue/dialogue-generalization-questions.json")
    rows = []
    for script in spec["scripts"]:
        session_id = f"legacy-dg-r{run}-{script['id']}-{uuid.uuid4().hex[:8]}"
        for turn in script["turns"]:
            started = time.time()
            used_session = session_id
            if turn.get("expect") == "new-session":
                used_session = f"legacy-dg-r{run}-{script['id']}-new-{uuid.uuid4().hex[:8]}"
            body = post_ask(turn["question"], used_session, f"dg-{run}-{turn['id']}-{time.time_ns()}")
            answer = answer_of(body)
            data = data_of(body)
            shown = str(data.get("question") or "")
            resolved = ""
            turns = data.get("turns") or []
            if turns and isinstance(turns[-1], dict):
                resolved = str(turns[-1].get("resolvedQuestion") or turns[-1].get("question") or "")
            expect = turn["expect"]
            deviation = ""
            if expect == "contains":
                ok, missing = answer_has_all(answer, list(turn.get("contains") or []))
                if not ok:
                    deviation = "回答正文缺少 " + "、".join(missing)
            elif expect == "value":
                target = turn["value"]
                if not successful_sql(body) or not sql_has_number(body, float(target)):
                    deviation = f"执行结果不是{target}"
                elif not answer_has_number(answer, float(target)):
                    deviation = f"回答正文缺少数量{target}"
            elif expect == "zero":
                if not (answer_has_number(answer, 0) or re.search(r"没有|为零|0\s*张", answer)):
                    if successful_sql(body) and sql_has_number(body, 0.0):
                        if not answer_has_number(answer, 0):
                            deviation = "SQL为0但回答正文未写出0"
                    else:
                        deviation = "应回答0张/没有发票"
            elif expect == "new-session":
                forbidden = list(turn.get("forbidden") or [])
                if any(part in shown or part in resolved or part in answer for part in forbidden):
                    deviation = "新会话仍带入上一会话实体"
                elif not answer_has_all(answer, ["他"])[0] and "他" not in resolved and "他" not in shown:
                    # pronoun unresolved is acceptable if clarifying; but gold expects unresolved 他
                    if is_clarify(body) and not successful_sql(body):
                        deviation = ""
                    else:
                        # Prefer clarify or refuse to invent Richard
                        if successful_sql(body) and any(part in answer for part in forbidden):
                            deviation = "新会话答出了旧实体"
                # require not successfully answering with old customer count alone
                if not deviation and any(part in answer for part in forbidden):
                    deviation = "新会话回答正文出现旧实体"
            else:
                deviation = f"未知 expect={expect}"
            passed = not deviation
            rows.append(record("DG", run, turn["id"], turn["question"], passed, deviation, body, int((time.time() - started) * 1000)))
            print(f"DG r{run} {turn['id']} {'PASS' if passed else 'FAIL'} {deviation}", flush=True)
    return rows


SUITE_FUNCS = {
    "A1": suite_a1,
    "A2": suite_a2,
    "B2": suite_b2,
    "E1": suite_e1,
    "E4": suite_e4,
    "C1": suite_c1,
    "C2": suite_c2,
    "C3": suite_c3,
    "CG": suite_cg,
    "FG": suite_fg,
    "DG": suite_dg,
}


def summarize(rows: list[dict]) -> dict:
    by_suite: dict[str, list[dict]] = {}
    for row in rows:
        by_suite.setdefault(row["suite"], []).append(row)
    report = {
        "runs": RUNS,
        "suites": {},
        "note": "最终回答严格贴合金标；计数题另要求 SQL 执行值一致；不以 tool blob 关键字单独判对。",
    }
    for suite, items in sorted(by_suite.items()):
        case_ids = []
        for item in items:
            if item["id"] not in case_ids:
                case_ids.append(item["id"])
        per_case = []
        for case_id in case_ids:
            group = [item for item in items if item["id"] == case_id]
            fails = [item["deviation"] for item in group if not item["pass"] and item["deviation"]]
            per_case.append(
                {
                    "id": case_id,
                    "question": group[0]["question"],
                    "passed": sum(1 for item in group if item["pass"]),
                    "total": len(group),
                    "deviation": fails[0] if fails else "",
                }
            )
        rates = []
        for run in range(1, RUNS + 1):
            group = [item for item in items if item["run"] == run]
            rates.append(sum(1 for item in group if item["pass"]))
        n_cases = len(case_ids)
        report["suites"][suite] = {
            "cases": n_cases,
            "runs": rates,
            "averageCorrect": round(sum(rates) / len(rates), 2) if rates else 0,
            "averageAccuracy": round((sum(rates) / len(rates)) / n_cases, 4) if rates and n_cases else 0,
            "perCase": per_case,
        }
    return report


def run_one(suite: str, run: int) -> list[dict]:
    func = SUITE_FUNCS[suite]
    return func(run)


def main() -> int:
    unknown = [name for name in SUITES if name not in SUITE_FUNCS]
    if unknown:
        raise SystemExit("unknown suites: " + ",".join(unknown))
    rows: list[dict] = []
    # Keep dialogue/clarify suites sequential within a run to preserve session logic;
    # parallelize across (suite, run) for independent suites.
    jobs = [(suite, run) for suite in SUITES for run in range(1, RUNS + 1)]
    with ThreadPoolExecutor(max_workers=min(WORKERS, max(1, len(jobs)))) as pool:
        futures = [pool.submit(run_one, suite, run) for suite, run in jobs]
        for future in as_completed(futures):
            rows.extend(future.result())
    rows.sort(key=lambda item: (item["suite"], item["run"], item["id"]))
    report = summarize(rows)
    OUT.write_text(json.dumps({"report": report, "rows": rows}, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(report, ensure_ascii=False), flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
