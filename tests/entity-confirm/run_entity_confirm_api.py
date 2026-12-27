# -*- coding: utf-8 -*-
"""Entity-confirm gate + no silent 艺术生→艺术家. API batch."""
import json
import time
import uuid
import urllib.request
from pathlib import Path

BASE = "http://127.0.0.1:8080/api"

def post_ask(question, session_id=None, original=None):
    body = {"question": question, "catalog": "chinook"}
    if session_id:
        body["sessionId"] = session_id
    if original:
        body["originalQuestion"] = original
    data = json.dumps(body, ensure_ascii=False).encode("utf-8")
    req = urllib.request.Request(
        BASE + "/ask",
        data=data,
        headers={"Content-Type": "application/json; charset=utf-8"},
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=120) as resp:
        return json.loads(resp.read().decode("utf-8"))


def extract(resp):
    data = resp.get("data") or {}
    clar = data.get("clarification") or {}
    answer = data.get("answer") or ""
    intent = data.get("intent")
    missing = clar.get("missing") or []
    slots = clar.get("slots") or {}
    qtext = clar.get("clarificationQuestion") or answer or ""
    return {
        "success": resp.get("success"),
        "intent": intent,
        "answer": answer,
        "missing": missing,
        "slots": slots,
        "clarify": qtext,
        "sessionId": data.get("sessionId"),
        "route": data.get("route"),
    }


results = []

def check(case_id, ok, detail, **extra):
    row = {"id": case_id, "pass": bool(ok), "detail": detail}
    row.update(extra)
    results.append(row)
    print(("PASS" if ok else "FAIL"), case_id, detail)


# T1: 艺术生 must confirm, not silent 275
sid1 = str(uuid.uuid4())
r1 = extract(post_ask("有多少个艺术生", sid1))
ok1 = (
    r1["intent"] == "CLARIFICATION"
    and "实体确认" in (r1["missing"] or [])
    and "艺术生" in (r1["clarify"] or "")
    and "艺术家" in (r1["clarify"] or "")
    and "275" not in (r1["answer"] or "")
)
check("T1_fuzzy_confirm", ok1, r1["clarify"][:120] if r1["clarify"] else str(r1), intent=r1["intent"], missing=r1["missing"], slots=r1["slots"])

# T2: after confirm → 275
r2 = extract(post_ask("是的，指艺术家", sid1, original="有多少个艺术生"))
ans2 = r2["answer"] or ""
ok2 = r2["intent"] == "SQL" and ("275" in ans2 or "275" in json.dumps(r2, ensure_ascii=False))
# also accept rows in result
if not ok2:
    # dump for debug
    dump = json.dumps(r2, ensure_ascii=False)[:500]
    check("T2_after_confirm", False, dump, intent=r2["intent"])
else:
    check("T2_after_confirm", True, ans2[:160], intent=r2["intent"])

# T3: exact 艺术家 direct
sid3 = str(uuid.uuid4())
r3 = extract(post_ask("有多少个艺术家", sid3))
ok3 = r3["intent"] == "SQL" and "实体确认" not in (r3["missing"] or []) and ("275" in (r3["answer"] or "") or "275" in json.dumps(r3, ensure_ascii=False))
check("T3_exact_artist", ok3, (r3["answer"] or r3["clarify"] or "")[:160], intent=r3["intent"])

# T4: 顾客 alias auto OK
sid4 = str(uuid.uuid4())
r4 = extract(post_ask("顾客有多少", sid4))
ok4 = r4["intent"] == "SQL" and "实体确认" not in (r4["missing"] or []) and ("59" in (r4["answer"] or "") or "59" in json.dumps(r4, ensure_ascii=False))
check("T4_customer_alias", ok4, (r4["answer"] or r4["clarify"] or "")[:160], intent=r4["intent"])

# T5: 我说的艺术生 → entity confirm, NOT 指标
sid5 = str(uuid.uuid4())
r5 = extract(post_ask("我说的艺术生", sid5))
ok5 = (
    "实体确认" in (r5["missing"] or [])
    and "指标" not in (r5["missing"] or [])
    and "艺术生" in (r5["clarify"] or "")
)
check("T5_fragment_confirm_not_metric", ok5, r5["clarify"][:160] if r5["clarify"] else str(r5), missing=r5["missing"], slots=r5["slots"])

# T6: 歌手 exact alias (schema) — direct, no confirm
sid6 = str(uuid.uuid4())
r6 = extract(post_ask("有多少个歌手", sid6))
ok6 = r6["intent"] == "SQL" and "实体确认" not in (r6["missing"] or []) and ("275" in (r6["answer"] or "") or "275" in json.dumps(r6, ensure_ascii=False))
check("T6_singer_exact_alias", ok6, (r6["answer"] or r6["clarify"] or "")[:160], intent=r6["intent"])

# T7: chip-style confirm with full example question
sid7 = str(uuid.uuid4())
r7a = extract(post_ask("有多少个艺术生", sid7))
r7b = extract(post_ask("艺术家有多少位", sid7, original="有多少个艺术生"))
ok7 = r7a["intent"] == "CLARIFICATION" and r7b["intent"] == "SQL" and ("275" in (r7b["answer"] or "") or "275" in json.dumps(r7b, ensure_ascii=False))
check("T7_chip_full_question", ok7, (r7b["answer"] or "")[:160], intent=r7b["intent"])

# T8: single response shape (one clarification object, not duplicated route NEED_INPUT twice meaningfully)
sid8 = str(uuid.uuid4())
raw8 = post_ask("有多少个艺术生", sid8)
r8 = extract(raw8)
routes = [s for s in (r8.get("route") or []) if isinstance(s, dict)]
entity_steps = [s for s in routes if s.get("name") == "EntityConfirm" or (isinstance(s.get("detail"), dict) and False)]
# RouteStep might serialize as {name,status,detail}
names = []
for s in routes:
    names.append(s.get("name") or s.get("step") or str(s))
ok8 = r8["intent"] == "CLARIFICATION" and names.count("EntityConfirm") <= 1
check("T8_single_confirm_route", ok8, f"route_names={names}", intent=r8["intent"])

passed = sum(1 for x in results if x["pass"])
total = len(results)
report = {
    "passed": passed,
    "total": total,
    "policy": {
        "fuzzy_edit_distance": "confirm",
        "near_homophone_business_words": "confirm (kind=近音错别字/英文错拼)",
        "curated_alias_typo_trad": "auto (别名/错别字/简繁)",
        "schema_exact_alias": "auto (e.g. 歌手/顾客)",
    },
    "results": results,
}
out_dir = Path(__file__).resolve().parent
out_json = str(out_dir / "api-results.json")
out_md = str(out_dir / "api-results.md")
with open(out_json, "w", encoding="utf-8") as f:
    json.dump(report, f, ensure_ascii=False, indent=2)

lines = [
    "# Entity confirm API tests",
    "",
    f"Passed **{passed}/{total}**",
    "",
    "## Policy",
    "",
    "- Fuzzy edit-distance (SchemaLinker): **ask confirm**, never silent link",
    "- business-words `近音错别字` / `英文错拼`: **ask confirm**, not auto-rewrite",
    "- Curated `别名` / `错别字` / `简繁` + schema exact aliases (歌手/顾客): **auto**",
    "",
    "## Results",
    "",
    "| id | pass | intent | detail |",
    "|---|---|---|---|",
]
for row in results:
    detail = (row.get("detail") or "").replace("|", "\\|").replace("\n", " ")
    lines.append(f"| {row['id']} | {'PASS' if row['pass'] else 'FAIL'} | {row.get('intent','')} | {detail[:180]} |")
with open(out_md, "w", encoding="utf-8") as f:
    f.write("\n".join(lines) + "\n")

print(f"\nSUMMARY {passed}/{total}")
if passed != total:
    raise SystemExit(1)
