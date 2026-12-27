"""Ask the heading manual and record whether the hit section is right."""

import json
import time
import urllib.request
from pathlib import Path
import sys
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

ROOT = Path(__file__).resolve().parent
QUESTIONS = ROOT / "e2-questions.json"
RESULTS = ROOT / "e2-results.json"
URL = "http://localhost:8080/api/rag/ask"


def post(body):
    data = json.dumps(body, ensure_ascii=False).encode("utf-8")
    request = urllib.request.Request(
        URL, data=data, headers={"Content-Type": "application/json"}, method="POST"
    )
    started = time.perf_counter()
    with urllib.request.urlopen(request, timeout=120) as response:
        payload = json.loads(response.read().decode("utf-8"))
        status = response.status
    return status, payload, round((time.perf_counter() - started) * 1000)


def main():
    spec = json.loads(QUESTIONS.read_text(encoding="utf-8"))
    records = []
    hits = 0
    for item in spec["questions"]:
        status, payload, elapsed = post({"question": item["question"]})
        data = payload.get("data") or {}
        sources = [source for source in (data.get("sources") or []) if source.get("aboveThreshold")]
        matched = next((
            source for source in sources
            if source.get("section") == item["expectSection"]
            and item["evidence"] in (source.get("content") or "")
            and spec["document"] in (source.get("documentName") or "")
        ), None)
        ok = status == 200 and payload.get("success") is True and matched is not None
        if ok:
            hits += 1
        records.append({
            "id": item["id"],
            "question": item["question"],
            "expectSection": item["expectSection"],
            "success": ok,
            "answer": data.get("answer"),
            "http": status,
            "elapsedMs": elapsed,
            "hit": None if matched is None else {
                "documentName": matched.get("documentName"),
                "page": matched.get("page"),
                "section": matched.get("section"),
                "similarity": matched.get("similarity"),
                "content": matched.get("content"),
            },
            "sources": [
                {
                    "documentName": source.get("documentName"),
                    "page": source.get("page"),
                    "section": source.get("section"),
                    "similarity": source.get("similarity"),
                    "content": source.get("content"),
                }
                for source in sources
            ],
        })
        print(f"{item['id']} success={ok} section={(matched or {}).get('section')} elapsedMs={elapsed}")
    report = {
        "hits": hits,
        "total": len(spec["questions"]),
        "records": records,
    }
    stamp(report, spec)
    RESULTS.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"section hits {hits}/{len(spec['questions'])}")
    if hits != len(spec["questions"]):
        raise SystemExit(1)


if __name__ == "__main__":
    main()
