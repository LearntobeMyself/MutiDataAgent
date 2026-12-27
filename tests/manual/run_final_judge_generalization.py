"""Self-built generalization set. Questions vary the 100-question skills.

Expected numbers stay in this scorer. They are not sent to /api/ask.
This is not an official contest score.
"""

from __future__ import annotations

import json
import re
import time
from datetime import datetime, timezone
from pathlib import Path

import requests

ASK_URL = "http://127.0.0.1:8080/api/ask"
OUT = Path(__file__).resolve().parent / "final-judge-generalization-score.json"
TIMEOUT = 180

# Facts were read from the local Chinook database before this run.
# India customers: Manoj Pareek (Delhi, Jane), Puja Srivastava (Bangalore, Jane).
# Brazil sales: 190.10; 2024 53.46; 2025 37.62.
# Brazil top customers: Gonçalves 39.62, Martins 37.62, Rocha 37.62.
# Portugal sales 77.24. India invoices 13, of which 2 have Total > 10. India sales 75.26.
# United Kingdom sales 112.86. Speaker manual: V5.0, 10 m, 2-4 hours, Line in / TF card / U disk.


def case(cid, session, turn, question, check):
    return {"id": cid, "sessionId": session, "turn": turn, "question": question, "check": check}


CASES = [
    case("G-001", "GS-61", 1, "印度客户有多少位？", "count:2"),
    case("G-002", "GS-61", 2, "他们里面有多少位由 Jane Peacock 支持？", "count:2"),
    case("G-003", "GS-61", 3, "只看住在德里的。", "count:1;text:Delhi|德里"),
    case("G-004", "GS-61", 4, "更正：我不是要城市条件，是要账单国家为印度且 Jane 支持的客户名单。", "names:Pareek,Srivastava"),
    case("G-005", "GS-61", 5, "再去掉 Jane 条件，按姓氏排序。", "names:Pareek,Srivastava"),
    case("G-006", "GS-62", 1, "便携音箱手册里写的蓝牙版本是多少？", "text:V5.0|5.0"),
    case("G-007", "GS-62", 2, "它最远的无线距离是多少？", "text:10"),
    case("G-008", "GS-62", 3, "充满电大概需要多久？", "text:hour|小时"),
    case("G-009", "GS-62", 4, "顺便算一下数据库里葡萄牙客户有多少位。", "count:2;text:Portugal|葡萄牙"),
    case("G-010", "GS-62", 5, "回到刚才那个手册，不用无线的播放方式有哪些？", "text:Line in|TF|U disk"),
    case("G-011", "GS-63", 1, "巴西账单的销售总额是多少？", "money:190.10"),
    case("G-012", "GS-63", 2, "该国 2024 年的销售额呢？", "money:53.46"),
    case("G-013", "GS-63", 3, "年份改成 2025。", "money:37.62"),
    case("G-014", "GS-63", 4, "不要年份限制，按客户列出该国消费前三名。", "names:Martins,Rocha;money:39.62"),
    case("G-015", "GS-63", 5, "刚才的国家不要沿用，改查葡萄牙的总销售额。", "money:77.24"),
    case("G-016", "GS-64", 1, "上一场对话里的那个国家有多少客户？", "clarify"),
    case("G-017", "GS-64", 2, "我指印度。", "count:2;text:India|印度"),
    case("G-018", "GS-64", 3, "他们总共下了多少张发票？", "count:13"),
    case("G-019", "GS-64", 4, "其中总额超过 10 的有几张？", "count:2;text:Invoice|发票"),
    case("G-020", "GS-64", 5, "再加上英国，一起比较两国总销售额。", "money:75.26,112.86"),
]


def post(question: str, session_id: str, request_id: str) -> tuple[int | None, dict | None, str]:
    payload = {"question": question, "sessionId": session_id, "requestId": request_id}
    last = ""
    for attempt in range(3):
        try:
            resp = requests.post(ASK_URL, json=payload, timeout=TIMEOUT)
            try:
                body = resp.json()
            except ValueError:
                body = {"raw": resp.text}
            return resp.status_code, body, ""
        except requests.RequestException as exc:
            last = type(exc).__name__
            if attempt < 2:
                time.sleep(2)
    return None, None, last


def data_of(body: dict | None) -> dict:
    if not isinstance(body, dict):
        return {}
    data = body.get("data")
    return data if isinstance(data, dict) else body


def rows_of(data: dict) -> list:
    result = data.get("result")
    if isinstance(result, dict) and isinstance(result.get("rows"), list):
        return result["rows"]
    return []


def blob(data: dict) -> str:
    parts = [str(data.get("answer") or ""), str(data.get("intent") or "")]
    result = data.get("result")
    if isinstance(result, dict):
        parts.append(str(result.get("sql") or ""))
        parts.append(str(result.get("question") or ""))
        for row in rows_of(data):
            if isinstance(row, dict):
                parts.extend(str(v) for v in row.values())
            else:
                parts.append(str(row))
    return "\n".join(parts)


def number_present(text: str, number: str) -> bool:
    if "." in number:
        return number in text or number.rstrip("0").rstrip(".") in text
    return re.search(rf"(?<!\d){re.escape(number)}(?!\d)", text) is not None


def evaluate(check: str, data: dict) -> tuple[bool, str]:
    text = blob(data)
    intent = str(data.get("intent") or "")
    answer = str(data.get("answer") or "")
    if "证据不足" in answer or "没法把问题对应" in answer:
        return False, "refused"
    reasons = []
    ok = True
    for part in check.split(";"):
        kind, _, arg = part.partition(":")
        if kind == "clarify":
            if intent != "CLARIFICATION":
                ok = False
                reasons.append(f"intent={intent}")
            continue
        if kind == "count" or kind == "money":
            for number in arg.split(","):
                if not number_present(text, number):
                    ok = False
                    reasons.append(f"missing {number}")
            continue
        if kind == "names":
            for name in arg.split(","):
                if name not in text:
                    ok = False
                    reasons.append(f"missing {name}")
            continue
        if kind == "text":
            options = arg.split("|")
            if not any(opt.lower() in text.lower() for opt in options):
                ok = False
                reasons.append(f"missing one of {options}")
            continue
        ok = False
        reasons.append(f"unknown check {part}")
    return ok, "; ".join(reasons)


def main() -> int:
    results = []
    for item in CASES:
        status, body, err = post(item["question"], item["sessionId"], item["id"])
        data = data_of(body)
        message = ""
        if isinstance(body, dict):
            message = str(body.get("message") or "")[:160]
        if status != 200 or err:
            passed, reason = False, err or f"http {status}"
        else:
            passed, reason = evaluate(item["check"], data)
        results.append(
            {
                "id": item["id"],
                "sessionId": item["sessionId"],
                "turn": item["turn"],
                "question": item["question"],
                "http": status,
                "message": message,
                "intent": data.get("intent"),
                "answer": str(data.get("answer") or "")[:300],
                "pass": passed,
                "reason": reason,
            }
        )
        print(f"{item['id']} {'PASS' if passed else 'FAIL'} {reason}", flush=True)
    passed_n = sum(1 for row in results if row["pass"])
    summary = {
        "label": "self-built generalization, not an official score",
        "builtFrom": "final-judge-simulation-testset skills, different countries, years, and wording",
        "finishedAt": datetime.now(timezone.utc).astimezone().isoformat(timespec="seconds"),
        "total": len(results),
        "passed": passed_n,
        "failed": len(results) - passed_n,
        "cases": results,
    }
    OUT.write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"SUMMARY {passed_n}/{len(results)} -> {OUT}", flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
