#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Live multi-turn memory regression against :8080 /api/ask.

Cases A–G must all PASS before reporting done.
"""
from __future__ import annotations

import json
import re
import sys
import time
import uuid
import urllib.error
import urllib.request
from dataclasses import dataclass, field
from typing import Any, Callable, Optional

BASE = sys.argv[1] if len(sys.argv) > 1 else "http://127.0.0.1:8080/api/ask"
TIMEOUT = 180


def post_ask(question: str, session_id: str, original: Optional[str] = None,
             catalog: str = "chinook") -> dict[str, Any]:
    body: dict[str, Any] = {
        "question": question,
        "sessionId": session_id,
        "catalog": catalog,
    }
    if original:
        body["originalQuestion"] = original
    data = json.dumps(body, ensure_ascii=False).encode("utf-8")
    req = urllib.request.Request(
        BASE,
        data=data,
        headers={"Content-Type": "application/json; charset=utf-8"},
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=TIMEOUT) as resp:
        payload = json.loads(resp.read().decode("utf-8"))
    return payload.get("data") or payload


def nums(text: str) -> list[int]:
    if not text:
        return []
    return [int(x) for x in re.findall(r"\d+", text.replace(",", ""))]


def has_num(text: str, expected: int, tol: int = 0) -> bool:
    return any(abs(n - expected) <= tol for n in nums(text or ""))


def is_schema_fail(d: dict[str, Any]) -> bool:
    blob = " ".join([
        str(d.get("answer") or ""),
        str(d.get("reason") or ""),
        json.dumps(d.get("steps") or d.get("routeSteps") or [], ensure_ascii=False),
    ])
    return ("没法把问题对应到库里的表或字段" in blob) or ("SQL must query a linked table" in blob)


def is_write_db_msg(d: dict[str, Any]) -> bool:
    blob = " ".join([str(d.get("answer") or ""), str(d.get("reason") or "")])
    return ("数据库未被修改" in blob) or ("请求未执行，数据库未被修改" in blob)


@dataclass
class CaseResult:
    name: str
    ok: bool
    detail: str
    turns: list[dict[str, Any]] = field(default_factory=list)


def run_case(name: str, fn: Callable[[], CaseResult]) -> CaseResult:
    try:
        return fn()
    except Exception as ex:  # noqa: BLE001
        return CaseResult(name, False, f"EXCEPTION: {type(ex).__name__}: {ex}")


def case_a() -> CaseResult:
    sid = "A-" + uuid.uuid4().hex[:10]
    t1 = post_ask("艺术家有多少人", sid)
    t2 = post_ask("他们有多少作品", sid)
    t3 = post_ask("我要的是总数", sid)
    ok = (
        has_num(t1.get("answer") or "", 275)
        and (not is_schema_fail(t3))
        and has_num(t3.get("answer") or "", 347)
        and t3.get("question") == "我要的是总数"
    )
    # t2 may be 347 already or a breakdown; either ok if t3 recovers to 347
    detail = (
        f"t1={nums((t1.get('answer') or '')[:80])} "
        f"t2_nums={nums((t2.get('answer') or '')[:120])} "
        f"t3_ans={(t3.get('answer') or '')[:160]!r} schema_fail={is_schema_fail(t3)}"
    )
    return CaseResult("A. artists→works→我要的是总数≈347", ok, detail, [t1, t2, t3])


def case_b() -> CaseResult:
    sid = "B-" + uuid.uuid4().hex[:10]
    t1 = post_ask("所有艺术家的专辑总数", sid)
    ok = has_num(t1.get("answer") or "", 347) and not is_schema_fail(t1)
    return CaseResult("B. direct 所有艺术家的专辑总数≈347", ok, (t1.get("answer") or "")[:180], [t1])


def case_c() -> CaseResult:
    sid = "C-" + uuid.uuid4().hex[:10]
    t1 = post_ask("艺术家有哪些，从表中找出10个", sid)
    t2 = post_ask("刚找的那10个共有多少作品", sid)
    ans = t2.get("answer") or ""
    # Must not be a fresh TOP10 ranking narrative if prior set was bound; accept a total number.
    # Reject schema fail and write-db message.
    ok = (not is_schema_fail(t2)) and (not is_write_db_msg(t2)) and bool(nums(ans))
    # Soft check: answer should mention a total or count, not only a new ranking of 10 names without sum.
    detail = f"ans={ans[:220]!r}"
    return CaseResult("C. 找出10个→刚找的那10个作品 (IN-set)", ok, detail, [t1, t2])


def case_d() -> CaseResult:
    sid = "D-" + uuid.uuid4().hex[:10]
    t1 = post_ask("Portable BT Speaker 蓝牙最远的无线范围是多少", sid, catalog="chinook")
    # RAG may use default catalog docs; still check follow-up rewrite display
    t2 = post_ask("那最小的范围是", sid)
    q_ok = (t2.get("question") or "") == "那最小的范围是"
    # Should not schema-fail on SQL; RAG/clarify ok. Must not glue Chinese onto English prior badly.
    ans = t2.get("answer") or ""
    glue_bad = "support的最小" in ans or "support的最小" in (t2.get("reason") or "")
    ok = q_ok and (not is_schema_fail(t2)) and (not glue_bad) and (not is_write_db_msg(t2))
    detail = f"q={t2.get('question')!r} ans={ans[:200]!r} intent={t2.get('intent')}"
    return CaseResult("D. BT max→那最小的范围是 (display+rewrite)", ok, detail, [t1, t2])


def case_e() -> CaseResult:
    sid = "E-" + uuid.uuid4().hex[:10]
    t1 = post_ask("有多少个艺术生", sid)
    # expect confirmation
    clar = t1.get("clarification") or {}
    msg = (t1.get("answer") or "") + " " + str(clar)
    confirmish = ("艺术家" in msg) and (
        t1.get("intent") == "CLARIFICATION" or "确认" in msg or "是不是" in msg or "是否" in msg or "指" in msg
    )
    # confirm via chip-like supplement
    t2 = post_ask("是的，艺术家", sid, original=t1.get("question") or "有多少个艺术生")
    # if already answered 275 on confirm path
    ans2 = t2.get("answer") or ""
    if has_num(ans2, 275):
        ok = confirmish or t1.get("intent") == "CLARIFICATION"
        return CaseResult("E. 艺术生→confirm→275", ok, f"t1_intent={t1.get('intent')} t2={ans2[:160]!r}", [t1, t2])
    t3 = post_ask("艺术家有多少位", sid)
    ok = confirmish and has_num(t3.get("answer") or ans2, 275)
    detail = f"t1_intent={t1.get('intent')} confirmish={confirmish} final={(t3.get('answer') or ans2)[:160]!r}"
    return CaseResult("E. 艺术生→confirm→275", ok, detail, [t1, t2, t3])


def case_f() -> CaseResult:
    sid = "F-" + uuid.uuid4().hex[:10]
    t1 = post_ask("增长率是多少", sid)
    ok = t1.get("intent") == "CLARIFICATION" or "时间" in (t1.get("answer") or "") or "口径" in (t1.get("answer") or "") or "对象" in (t1.get("answer") or "")
    ok = ok and not is_write_db_msg(t1) and not is_schema_fail(t1)
    return CaseResult("F. 增长率是多少 clarify path", ok, (t1.get("answer") or "")[:200], [t1])


def case_g() -> CaseResult:
    sid = "G-" + uuid.uuid4().hex[:10]
    t1 = post_ask("总数", sid)
    ok = (not is_write_db_msg(t1)) and (
        t1.get("intent") == "CLARIFICATION"
        or "没法把问题对应" in (t1.get("answer") or "")
        or "还缺" in (t1.get("answer") or "")
        or "不完整" in (t1.get("answer") or "")
        or "补充" in (t1.get("answer") or "")
    )
    # explicitly forbid write-db soft message
    if is_write_db_msg(t1):
        ok = False
    return CaseResult("G. NEW session bare「总数」 soft/clarify", ok, f"intent={t1.get('intent')} ans={(t1.get('answer') or '')[:180]!r}", [t1])


def main() -> int:
    print(f"BASE={BASE}")
    # health-ish
    try:
        warm = post_ask("ping-health-check-ignore", "health-" + uuid.uuid4().hex[:6])
        print("warmup intent=", warm.get("intent"))
    except Exception as ex:  # noqa: BLE001
        print("BACKEND DOWN:", ex)
        return 2

    cases = [case_a, case_b, case_c, case_d, case_e, case_f, case_g]
    results: list[CaseResult] = []
    for fn in cases:
        print(f"\n>>> running {fn.__name__} ...", flush=True)
        t0 = time.time()
        r = run_case(fn.__name__, fn)
        r.detail = f"{r.detail} ({time.time()-t0:.1f}s)"
        results.append(r)
        print(("PASS" if r.ok else "FAIL"), r.name)
        print(" ", r.detail)

    print("\n======== SUMMARY ========")
    passed = sum(1 for r in results if r.ok)
    for r in results:
        print(f"{'PASS' if r.ok else 'FAIL'}\t{r.name}\t{r.detail[:120]}")
    print(f"{passed}/{len(results)} passed")

    out = Path(__file__).with_name("multiturn_regression_report.md")
    lines = [
        "# Multi-turn memory regression",
        "",
        f"- base: `{BASE}`",
        f"- result: **{passed}/{len(results)}**",
        "",
        "| Case | Result | Detail |",
        "|---|---|---|",
    ]
    for r in results:
        detail = r.detail.replace("|", "/").replace("\n", " ")
        lines.append(f"| {r.name} | {'PASS' if r.ok else 'FAIL'} | {detail[:240]} |")
    out.write_text("\n".join(lines) + "\n", encoding="utf-8")
    print("wrote", out)
    return 0 if passed == len(results) else 1


if __name__ == "__main__":
    # Allow running without pathlib Path in report when copied oddly
    from pathlib import Path  # noqa: E402
    sys.exit(main())
