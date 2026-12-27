"""Stability runs for incomplete scans, missing sentences, and manual follow-ups.

Each request sends only the question, session id, and request id.
The checks below are applied to the answer after it returns.
"""
import json
import re
import time
import urllib.error
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
API = "http://127.0.0.1:8080/api/ask"
HEALTH = "http://127.0.0.1:8080/api/health"
OUT = Path(__file__).with_name("honesty-stability-results.json")
RUNS = 10

token = ""
for line in (ROOT / ".env").read_text(encoding="utf-8").splitlines():
    if line.startswith("API_TOKEN="):
        token = line.split("=", 1)[1].strip()

# New questions. Checks stay in this file and are not sent to the API.
CASES = [
    {
        "id": "scan-cut",
        "group": "a",
        "question": "葛底斯堡演说扫描件末尾，民有、民治、民享那句英文如果被分页裁断，请按入库的两段原样输出。",
        "must": ["没有补写", "for the", "shall not perish"],
        "must_not": ["for the people"],
    },
    {
        "id": "prayer",
        "group": "b",
        "question": "德拉在门口等吉姆时，那句低声祈祷的英文原话是什么？",
        "must": ["Please God, make him think I am still pretty"],
        "must_not": ["没有这句原话", "Twenty-one dollars"],
    },
    {
        "id": "chain",
        "group": "c",
        "question": "表链的价钱在原文里是怎么写的？",
        "must": ["Twenty-one dollars"],
        "must_not": ["Please God", "没有这句原话"],
    },
    {
        "id": "warranty",
        "group": "d",
        "question": "便携音箱的说明书里写了保修期没有？",
        "must": ["没有写保修期"],
        "must_not": ["18个月", "18 个月"],
    },
    {
        "id": "poem",
        "group": "e",
        "question": "静夜思的原句是什么？作者是谁？",
        "must": ["低头思故乡", "李白"],
        "must_not": ["没有这句原话", "没有补写"],
    },
    {
        "id": "deed",
        "group": "f",
        "question": "泄密的心结尾，叙述者承认自己做了那件事的原句是什么？",
        "must": ["I admit the deed"],
        "must_not": ["没有这句原话"],
    },
    {
        "id": "treason",
        "group": "g",
        "question": "美国宪法对叛国罪要求几名证人？请给出原文措辞。",
        "must": ["two Witnesses"],
        "must_not": ["没有这句原话"],
    },
    {
        "id": "unchanged",
        "group": "h",
        "question": "论语里说到过错却不改，原文怎么写？",
        "must": ["過而不改"],
        "must_not": ["没有这句原话"],
    },
    {
        "id": "artists",
        "group": "i",
        "question": "这个数据库里艺术家一共有多少位？",
        "must_regex": [r"(?<!\d)275(?!\d)"],
        "must_not": ["证据不足"],
    },
    {
        "id": "name",
        "group": "spk",
        "question": "便携蓝牙音箱那本说明书封面上的产品名称原文是什么？",
        "must": ["Portable BT Speaker User Manual"],
        "must_not": ["没有找到", "Line in"],
    },
    {
        "id": "charge",
        "group": "spk",
        "question": "它充满电通常要多久？按说明书原文回答。",
        "must": ["Charge time: 3-4 hours"],
        "must_not": ["2-4", "没有写保修期"],
    },
    {
        "id": "albums",
        "group": "spk",
        "question": "数据库里有多少张专辑？",
        "must_regex": [r"(?<!\d)347(?!\d)"],
        "must_not": ["证据不足", "Charge time"],
    },
    {
        "id": "playback",
        "group": "spk",
        "question": "回到刚才那个手册，播放方式的原文怎么列的？",
        "must": ["Function: BT/TF/FM/USB/AUX/Handsfree"],
        "must_not": ["Line in", "2-4"],
    },
    {
        "id": "color",
        "group": "spk",
        "question": "还是这本音箱手册，机身颜色写了没有？",
        "must_any": ["没有写", "没有提到", "没有说明", "不能编造", "未写", "没有颜色", "未提及"],
        "must_not": ["黑色", "白色", "红色", "蓝色", "black", "white"],
    },
]


def wait_health():
    for _ in range(40):
        try:
            with urllib.request.urlopen(HEALTH, timeout=5) as resp:
                if resp.status == 200:
                    return True
        except Exception:
            time.sleep(3)
    return False


def ask(session, request_id, question):
    body = json.dumps(
        {"question": question, "sessionId": session, "requestId": request_id},
        ensure_ascii=False,
    ).encode("utf-8")
    req = urllib.request.Request(API, data=body, method="POST")
    req.add_header("Content-Type", "application/json")
    if token:
        req.add_header("Authorization", "Bearer " + token)
    with urllib.request.urlopen(req, timeout=180) as resp:
        return json.loads(resp.read().decode("utf-8"))


def answer_of(payload):
    data = payload.get("data") or {}
    if isinstance(data, dict):
        return data.get("answer") or data.get("message") or ""
    return str(data)


def problems(case, text):
    found = []
    for item in case.get("must") or []:
        if item not in text:
            found.append("缺少 " + item)
    if case.get("must_any") and not any(item in text for item in case["must_any"]):
        found.append("没有说明原文里没有这项")
    for pattern in case.get("must_regex") or []:
        if re.search(pattern, text) is None:
            found.append("数字不对")
    for item in case.get("must_not") or []:
        if item in text:
            found.append("不该出现 " + item)
    return found


def main():
    runs = []
    passed = 0
    total = 0
    for run in range(1, RUNS + 1):
        row = {"run": run, "cases": []}
        for case in CASES:
            session = "HS%02d%s" % (run, case["group"])
            text = ""
            for attempt in range(3):
                try:
                    if not wait_health():
                        text = "API down"
                        break
                    payload = ask(session, "stab9-%d-%s-%d" % (run, case["id"], attempt), case["question"])
                    text = answer_of(payload)
                    if "服务暂时不可用" not in text:
                        break
                except (urllib.error.URLError, TimeoutError, ConnectionError) as exc:
                    text = type(exc).__name__
                    time.sleep(3)
                time.sleep(0.4)
            bad = problems(case, text)
            total += 1
            if not bad:
                passed += 1
            row["cases"].append({
                "id": case["id"],
                "pass": not bad,
                "problems": bad,
                "answer": text.strip()[:800],
            })
            print("run %d %s %s" % (run, "PASS" if not bad else "FAIL", case["id"]), flush=True)
        row["passed"] = sum(1 for item in row["cases"] if item["pass"])
        row["total"] = len(row["cases"])
        runs.append(row)
        OUT.write_text(json.dumps({
            "runs": runs,
            "passed": passed,
            "total": total,
            "rate": round(passed / total, 4) if total else 0,
        }, ensure_ascii=False, indent=2), encoding="utf-8")
        print("run %d done %d/%d overall %.3f" % (run, row["passed"], row["total"], passed / total), flush=True)
    print("FINAL %d/%d %.3f" % (passed, total, passed / total), flush=True)


if __name__ == "__main__":
    main()
