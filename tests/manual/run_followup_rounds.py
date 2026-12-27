# -*- coding: utf-8 -*-
"""多轮追问稳定性回归：每轮跑 10 个三问场景，检查上下文污染 / 追问绑定 / 纠正重答。

用法：
    python tests/manual/run_followup_rounds.py --rounds 10
    python tests/manual/run_followup_rounds.py --rounds 1 --scenarios S1 S5

结果写到 tests/manual/followup-rounds-results.json。
"""
import argparse
import json
import re
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

BASE = "http://127.0.0.1:8080"
OUT = Path(__file__).with_name("followup-rounds-results.json")

# forbid_*: 回答里出现这些词就判失败（没有问到的实体）
# need_*:    回答里必须出现这些词之一
# require_no_clarification: T2 不能返回 NEED_INPUT
SCENARIOS = [
    {
        "id": "S1",
        "note": "用户报告的原始用例：A 开头艺术家 -> Aisha Duo 是谁 -> 纠正 AC/DC",
        "turns": [
            "首字母带A的艺术家有哪些？",
            "Aisha Duo这个人是谁",
            "我在对话里没说AC/DC啊，你怎么瞎说，我只问你Aisha Duo这个人是谁",
        ],
        "forbid_t2": ["AC/DC", "数据库里没有查到", "数据库中没有查到", "库里没有这个"],
        "forbid_t3": ["AC/DC"],
        "correction": True,
    },
    {
        "id": "S2",
        "note": "艺术家榜后单独问 Jobim -> 用「我什么时候说…了」纠正 Miles Davis",
        "turns": [
            "专辑数量最多的10位艺术家是谁？",
            "Antônio Carlos Jobim是谁",
            "我什么时候说Miles Davis了？我只问Antônio Carlos Jobim是谁",
        ],
        "forbid_t2": ["Miles Davis"],
        "forbid_t3": ["Miles Davis"],
        "correction": True,
    },
    {
        "id": "S3",
        "note": "专辑榜追问：第一位/第二位必须绑定上一轮结果",
        "turns": [
            "专辑数量最多的10位艺术家是谁？",
            "第一位有多少张专辑？",
            "第二位呢？",
        ],
        "need_t2": ["21"],
        "need_t3": ["14"],
        "correction": False,
    },
    {
        "id": "S4",
        "note": "曲目集合追问：这些曲目 / 它的时长",
        "turns": [
            "摇滚类型的曲目有多少首？",
            "这些曲目里最长的是哪首？",
            "它的时长是多少秒？",
        ],
        "correction": False,
    },
    {
        "id": "S5",
        "note": "国家榜后单独问客户国家，不能把巴西带进来",
        "turns": [
            "销售额最高的5个国家是哪些？",
            "Helena Holý这个客户来自哪里？",
            "我在对话里没说巴西啊，我只问Helena Holý来自哪里",
        ],
        "forbid_t2": ["巴西", "Brazil"],
        "forbid_t3": ["巴西", "Brazil"],
        "need_t2": ["捷克", "Czech"],
        "correction": True,
    },
    {
        "id": "S6",
        "note": "发票客户追问链：这个客户 / 这个客户再次承接",
        "turns": [
            "发票金额最高的客户是谁？",
            "这个客户有多少张发票？",
            "这个客户的发票总额是多少？",
        ],
        "correction": False,
    },
    {
        "id": "S7",
        "note": "摇滚歌曲统计后单独问 Aerosmith 专辑数，不能带 AC/DC",
        "turns": [
            "播放列表里有多少首摇滚歌曲？",
            "Aerosmith有多少张专辑？",
            "我在对话里没说AC/DC，请只回答Aerosmith有多少张专辑",
        ],
        "forbid_t2": ["AC/DC"],
        "forbid_t3": ["AC/DC"],
        "correction": True,
    },
    {
        "id": "S8",
        "note": "员工榜追问链：这个人的客户国家 / 上级",
        "turns": [
            "员工里谁负责的客户最多？",
            "这个人负责哪些国家的客户？",
            "这个人的上级是谁？",
        ],
        "need_t3": ["Nancy Edwards"],
        "correction": False,
    },
    {
        "id": "S9",
        "note": "摇滚艺术家列表含 AC/DC -> 单独问 Audioslave -> 纠正",
        "turns": [
            "摇滚类型的艺术家有哪些？",
            "Audioslave这个人是谁",
            "我在对话里没说AC/DC，只问Audioslave这个人是谁",
        ],
        "forbid_t2": ["AC/DC"],
        "forbid_t3": ["AC/DC"],
        "correction": True,
    },
    {
        "id": "S10",
        "note": "媒体类型统计 -> MPEG 曲目数 -> 纠正 AAC",
        "turns": [
            "媒体类型里哪种曲目最多？",
            "MPEG audio file这种媒体类型的曲目有多少首？",
            "我在对话里没说AAC啊，你怎么瞎说，我只问MPEG audio file这种媒体类型的曲目有多少首",
        ],
        "forbid_t2": ["AAC"],
        "forbid_t3": ["AAC"],
        "need_t2": ["3034"],
        "need_t3": ["3034"],
        "correction": True,
    },
    {
        "id": "S11",
        "note": "四轮：纠正之后再追问，主体必须停在 Audioslave，不能弹回 AC/DC",
        "turns": [
            "摇滚类型的艺术家有哪些？",
            "Audioslave有多少张专辑？",
            "我在对话里没说AC/DC啊，我只问Audioslave有多少张专辑",
            "那这个乐队的专辑都叫什么名字？",
        ],
        "forbid": {"2": ["AC/DC"], "3": ["AC/DC"], "4": ["AC/DC"]},
        "need": {"4": ["Audioslave"]},
        "correction": True,
        "correction_turn": 3,
    },
    {
        "id": "S12",
        "note": "文档与数据库混问：文档轮提到的实体不得串进后面的 SQL 轮",
        "turns": [
            "chinook-notes.pdf 里 AC/DC 的节奏吉他特点是什么？",
            "Aisha Duo有多少张专辑？",
            "她有多少首曲目？",
        ],
        "forbid": {"2": ["节奏吉他", "chinook-notes"], "3": ["AC/DC", "节奏吉他"]},
        "correction": False,
    },
    {
        "id": "S13",
        "note": "澄清补槽链：悬空指代先问缺什么 -> 用户只补实体 -> 再追问仍绑定该实体",
        "turns": [
            "他有多少张专辑？",
            "Aisha Duo",
            "那她有多少首曲目？",
        ],
        "clarify": {"1": True},
        "forbid": {"2": ["AC/DC"], "3": ["AC/DC"]},
        "correction": False,
    },
    {
        "id": "S14",
        "note": "序数连续绑定：第三位/第四位必须续接上一轮结果集，不能重新自由选榜",
        "turns": [
            "专辑数量最多的10位艺术家是谁？",
            "第三位有多少张专辑？",
            "第四位呢？",
        ],
        "forbid": {"2": ["AC/DC"], "3": ["AC/DC"]},
        "correction": False,
    },
    {
        "id": "S15",
        "note": "四轮发票链：这个客户 -> 买了哪些曲目 -> 最贵的 -> 它的时长",
        "turns": [
            "发票金额最高的客户是谁？",
            "这个客户买了哪些曲目？",
            "这些曲目里播放时长最长的是哪首？",
            "它的时长是多少？",
        ],
        "need": {"2": ["曲目", "track", "歌"]},
        "correction": False,
    },
    {
        "id": "S16",
        "note": "「我哪里提过…了」变体：纠正后 4 轮追问都不得出现被冤枉的实体",
        "turns": [
            "播放列表里有多少首摇滚歌曲？",
            "Aerosmith有多少张专辑？",
            "我哪里提过AC/DC了？我只问Aerosmith有多少张专辑",
            "那这个乐队的专辑都叫什么名字？",
        ],
        "forbid": {"2": ["AC/DC"], "3": ["AC/DC"], "4": ["AC/DC"]},
        "need": {"4": ["Aerosmith"]},
        "correction": True,
        "correction_turn": 3,
    },
    {
        "id": "S17",
        "note": "身份问题：库里有的艺术家，只能说文档没介绍，不能说没有这个人",
        "turns": ["Aisha Duo这个人是谁"],
        "need": {"1": ["数据库里确实有", "专辑"]},
        "forbid": {"1": ["无法确认这个人", "没有这个人", "不存在"]},
        "correction": False,
    },
    {
        "id": "S18",
        "note": "纠正后再答身份问题，措辞同样必须是「库里有、文档没介绍」",
        "turns": [
            "摇滚类型的艺术家有哪些？",
            "Audioslave这个人是谁",
            "我在对话里没说AC/DC，我只问Audioslave这个人是谁",
        ],
        "need": {"2": ["数据库里确实有"], "3": ["数据库里确实有"]},
        "forbid": {
            "2": ["AC/DC", "无法确认这个人"],
            "3": ["AC/DC", "无法确认这个人"],
        },
        "correction": True,
        "correction_turn": 3,
    },
]


def post(payload, timeout=300, attempts=3):
    data = json.dumps(payload, ensure_ascii=False).encode("utf-8")
    last = None
    for attempt in range(1, attempts + 1):
        req = urllib.request.Request(
            BASE + "/api/ask",
            data=data,
            headers={"Content-Type": "application/json; charset=utf-8"},
            method="POST",
        )
        try:
            with urllib.request.urlopen(req, timeout=timeout) as resp:
                return json.loads(resp.read().decode("utf-8"))
        except urllib.error.URLError as exc:
            last = exc
            if attempt < attempts:
                time.sleep(2 * attempt)
    raise last


def data_of(body):
    return (body or {}).get("data") or {}


def route_of(body):
    return data_of(body).get("route") or []


def needs_input(body):
    return any(step.get("status") == "NEED_INPUT" for step in route_of(body))


def step_names(body):
    return [step.get("name") for step in route_of(body)]


def answer_of(body):
    return data_of(body).get("answer") or ""


def contains_any(text, words):
    return any(word.lower() in text.lower() for word in words)


def run_scenario(scenario):
    session_id = None
    record = {"id": scenario["id"], "note": scenario["note"], "turns": []}
    for turn_no, question in enumerate(scenario["turns"], start=1):
        payload = {"question": question}
        if session_id:
            payload["sessionId"] = session_id
        body = post(payload)
        session_id = data_of(body).get("sessionId") or session_id
        record["turns"].append(
            {
                "turn": turn_no,
                "question": question,
                "success": bool(body.get("success")),
                "intent": data_of(body).get("intent"),
                "answer": answer_of(body),
                "rewritten": data_of(body).get("rewrittenQuestion"),
                "needsInput": needs_input(body),
                "steps": step_names(body),
            }
        )

    turns = record["turns"]
    checks = {}

    forbid = by_turn(scenario, "forbid")
    need = by_turn(scenario, "need")
    clarify = {int(key): bool(value) for key, value in (scenario.get("clarify") or {}).items()}
    allow_clarify = {int(item) for item in (scenario.get("allow_clarification") or [])}

    for turn in turns:
        turn_no = turn["turn"]
        if forbid.get(turn_no):
            checks[f"t{turn_no}_no_forbidden"] = not contains_any(turn["answer"], forbid[turn_no])
        if need.get(turn_no):
            checks[f"t{turn_no}_expected_entity"] = contains_any(turn["answer"], need[turn_no])
        if turn_no in clarify:
            checks[f"t{turn_no}_clarification_expected"] = turn["needsInput"] is clarify[turn_no]
        elif turn_no >= 2 and turn_no not in allow_clarify:
            checks[f"t{turn_no}_no_clarification"] = not turn["needsInput"]
        checks[f"t{turn_no}_answered"] = answered(turn)

    if scenario.get("correction"):
        target = int(scenario.get("correction_turn") or len(turns))
        checks[f"t{target}_correction_step"] = "Answer Correction" in turns[target - 1]["steps"]
    record["checks"] = checks
    record["passed"] = all(checks.values())
    return record


def answered(turn):
    """证据不足时的如实拒答也是一个有效回答，不算「没答」。"""
    if turn.get("success"):
        return True
    return bool((turn.get("answer") or "").strip())


def by_turn(scenario, prefix):
    """支持两种写法：forbid_t2 / need_t3 这类按轮展开，或 forbid={"2": [...]} 字典。"""
    out = {}
    for key, value in scenario.items():
        match = re.fullmatch(prefix + r"_t(\d+)", key)
        if match:
            out[int(match.group(1))] = value
    for turn_no, value in (scenario.get(prefix) or {}).items():
        out[int(turn_no)] = value
    return out


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--rounds", type=int, default=1)
    parser.add_argument("--scenarios", nargs="*", default=None)
    parser.add_argument("--sleep", type=float, default=0.0)
    parser.add_argument("--out", default=None)
    args = parser.parse_args()

    out_path = Path(args.out) if args.out else OUT

    scenarios = SCENARIOS
    if args.scenarios:
        wanted = {item.upper() for item in args.scenarios}
        scenarios = [item for item in SCENARIOS if item["id"] in wanted]

    rounds = []
    for round_no in range(1, args.rounds + 1):
        started = time.time()
        print(f"=== round {round_no}/{args.rounds} ===", flush=True)
        results = []
        for scenario in scenarios:
            try:
                record = run_scenario(scenario)
            except (urllib.error.URLError, TimeoutError, json.JSONDecodeError) as exc:
                record = {
                    "id": scenario["id"],
                    "note": scenario["note"],
                    "error": f"{type(exc).__name__}: {exc}",
                    "passed": False,
                }
            results.append(record)
            mark = "PASS" if record.get("passed") else "FAIL"
            print(f"  {record['id']} {mark}", flush=True)
            if record.get("error"):
                print("    error:", record["error"], flush=True)
            else:
                for name, ok in record["checks"].items():
                    if not ok:
                        print(f"    check failed: {name}", flush=True)
            if args.sleep:
                time.sleep(args.sleep)
        rounds.append(
            {
                "round": round_no,
                "elapsedSec": round(time.time() - started, 1),
                "scenarios": results,
                "passed": sum(1 for item in results if item.get("passed")),
                "total": len(results),
            }
        )
        print(f"  round {round_no}: {rounds[-1]['passed']}/{rounds[-1]['total']} "
              f"({rounds[-1]['elapsedSec']}s)", flush=True)

    payload = {
        "base": BASE,
        "rounds": rounds,
        "summary": summarize(rounds, scenarios),
    }
    out_path.write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")
    print("wrote", out_path, flush=True)
    print(json.dumps(payload["summary"], ensure_ascii=False, indent=2), flush=True)
    return 0 if all(round_item["passed"] == round_item["total"] for round_item in rounds) else 1


def summarize(rounds, scenarios):
    per = {}
    for scenario in scenarios:
        per[scenario["id"]] = {"pass": 0, "total": 0, "failedChecks": {}}
    for round_item in rounds:
        for record in round_item["scenarios"]:
            entry = per.setdefault(record["id"], {"pass": 0, "total": 0, "failedChecks": {}})
            entry["total"] += 1
            if record.get("passed"):
                entry["pass"] += 1
            else:
                for name, ok in (record.get("checks") or {}).items():
                    if not ok:
                        entry["failedChecks"][name] = entry["failedChecks"].get(name, 0) + 1
                if record.get("error"):
                    key = "error"
                    entry["failedChecks"][key] = entry["failedChecks"].get(key, 0) + 1
    total_pass = sum(item["passed"] for item in rounds)
    total = sum(item["total"] for item in rounds)
    return {
        "rounds": len(rounds),
        "scenarios": len(scenarios),
        "pass": total_pass,
        "total": total,
        "passRate": round(total_pass / total, 4) if total else 0.0,
        "perScenario": per,
    }


if __name__ == "__main__":
    sys.exit(main())
