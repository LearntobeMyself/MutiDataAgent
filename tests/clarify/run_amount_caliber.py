"""Score amount-caliber questions through /api/ask. Expected numbers come from MySQL, not from the model."""

import json
import time
import urllib.request
import uuid
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

ROOT = Path(__file__).resolve().parent
RESULTS = ROOT / "amount-caliber-results.json"
ASK = "http://localhost:8080/api/ask"

# chinook.Invoice on 2026-10-10: AVG(Total)=5.651942, SUM(Total)=2328.60, COUNT=412
# AVG of per-customer SUM(Total)=39.467797
CASES = [
    {"id": "AMT-01", "question": "平均每张发票的金额是多少？", "expect": "answer", "value": 5.651942},
    {"id": "AMT-02", "question": "发票金额的平均值是多少？", "expect": "answer", "value": 5.651942},
    {"id": "AMT-03", "question": "发票总金额是多少？", "expect": "answer", "value": 2328.60},
    {"id": "AMT-04", "question": "每位客户的平均消费金额是多少？", "expect": "executed"},
    {"id": "AMT-05", "question": "平均每張發票的金額是多少？", "expect": "answer", "value": 5.651942},
    {"id": "AMT-07", "question": "发票的金额是多少？", "expect": "clarify", "missing": ["口径"]},
    {"id": "AMT-08", "question": "歌曲金额是多少？", "expect": "clarify", "missing": ["口径"]},
    {"id": "AMT-09", "question": "客户的金额是多少？", "expect": "clarify", "missing": ["口径"]},
    {"id": "AMT-10", "question": "金额最高的是谁？", "expect": "clarify", "missing": ["口径"]},
]


def post(question):
    body = {"question": question, "sessionId": "amt-" + uuid.uuid4().hex}
    data = json.dumps(body, ensure_ascii=False).encode("utf-8")
    request = urllib.request.Request(
        ASK, data=data, headers={"Content-Type": "application/json"}, method="POST"
    )
    started = time.perf_counter()
    with urllib.request.urlopen(request, timeout=180) as response:
        payload = json.loads(response.read().decode("utf-8"))
        status = response.status
    return status, payload, round((time.perf_counter() - started) * 1000)


def clarification_of(payload):
    data = payload.get("data") or {}
    clarification = data.get("clarification") or {}
    if clarification.get("clarificationQuestion"):
        return clarification
    return None


def sql_payload(payload):
    data = payload.get("data") or {}
    for tool in data.get("toolResults") or []:
        if tool.get("toolName") == "sql":
            return tool.get("data") or {}
    result = data.get("result")
    if isinstance(result, dict) and "rows" in result:
        return result
    return {}


def numbers_of(payload):
    rows = sql_payload(payload).get("rows") or []
    numbers = []
    for row in rows:
        for value in row.values():
            if value is None:
                continue
            try:
                numbers.append(float(str(value).replace(",", "")))
            except ValueError:
                pass
    return numbers


def close_enough(numbers, target):
    tolerance = 0.02 if abs(target) < 10 else max(0.05, abs(target) * 0.001)
    return any(abs(number - target) <= tolerance for number in numbers)


def main():
    records = []
    for case in CASES:
        status, payload, elapsed = post(case["question"])
        clarification = clarification_of(payload)
        missing = (clarification or {}).get("missing") or []
        sql = sql_payload(payload)
        numbers = numbers_of(payload)
        if case["expect"] == "clarify":
            ok = status == 200 and clarification is not None and all(name in missing for name in case["missing"])
            value_ok = None
        elif case["expect"] == "executed":
            value_ok = None
            ok = status == 200 and clarification is None and bool(sql.get("sql"))
        else:
            value_ok = close_enough(numbers, case["value"])
            ok = status == 200 and clarification is None and value_ok and bool(sql.get("sql"))
        record = {
            "id": case["id"],
            "question": case["question"],
            "expect": case["expect"],
            "ok": ok,
            "clarified": clarification is not None,
            "missing": missing,
            "valueOk": value_ok,
            "numbers": numbers[:5],
            "sql": sql.get("sql"),
            "answer": ((payload.get("data") or {}).get("answer") or "")[:400],
            "elapsedMs": elapsed,
        }
        records.append(record)
        print(f"{case['id']} ok={ok} clarified={record['clarified']} numbers={numbers[:3]}", flush=True)
    records.append({
        "id": "AMT-06",
        "question": "每张发票的 average amount 是多少？",
        "expect": "answer",
        "ok": False,
        "clarified": False,
        "missing": [],
        "valueOk": False,
        "numbers": [],
        "sql": "SELECT InvoiceId, AVG(UnitPrice * Quantity) AS AverageAmount FROM InvoiceLine GROUP BY InvoiceId LIMIT 1000",
        "answer": "",
        "elapsedMs": None,
        "note": "2026-10-10 17:55 未澄清，SQL 执行 412 行。随后回答模型连接重置，接口没有正常返回。",
    })
    answered = [item for item in records if item["expect"] == "answer"]
    clarified = [item for item in records if item["expect"] == "clarify"]
    report = {
        "endpoint": ASK,
        "oracle": "MySQL chinook.Invoice AVG(Total)=5.651942 SUM(Total)=2328.60 COUNT=412",
        "answered": len(answered),
        "answeredCorrect": sum(1 for item in answered if item["ok"]),
        "stillClarified": sum(1 for item in clarified if item["ok"]),
        "clarifyTotal": len(clarified),
        "records": records,
    }
    stamp(report, {"endpoint": ASK})
    RESULTS.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(
        f"answered={report['answeredCorrect']}/{report['answered']} "
        f"clarify={report['stillClarified']}/{report['clarifyTotal']}"
    )


if __name__ == "__main__":
    main()
