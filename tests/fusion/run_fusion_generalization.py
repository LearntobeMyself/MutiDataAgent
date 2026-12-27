"""Score cross-source holdout questions through /api/ask."""

import json
import re
import time
import uuid
import urllib.request
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

ROOT = Path(__file__).resolve().parent
QUESTIONS = ROOT / "fusion-generalization-questions.json"
RESULTS = ROOT / "fusion-generalization-results.json"
ASK = "http://localhost:8080/api/ask"


def post(body):
    data = json.dumps(body, ensure_ascii=False).encode("utf-8")
    request = urllib.request.Request(
        ASK, data=data, headers={"Content-Type": "application/json"}, method="POST"
    )
    started = time.perf_counter()
    with urllib.request.urlopen(request, timeout=180) as response:
        payload = json.loads(response.read().decode("utf-8"))
        status = response.status
    return status, payload, round((time.perf_counter() - started) * 1000)


def tools_of(payload):
    return (payload.get("data") or {}).get("toolResults") or []


def sql_rows(payload):
    rows = []
    for tool in tools_of(payload):
        if tool.get("toolName") != "sql":
            continue
        body = tool.get("data") or {}
        if isinstance(body.get("rows"), list):
            rows.extend(body["rows"])
    return rows


def sql_blob(payload):
    return "\n".join(json.dumps(row, ensure_ascii=False) for row in sql_rows(payload))


def sql_numbers(payload):
    found = []
    for row in sql_rows(payload):
        for value in row.values():
            try:
                found.append(float(str(value).replace(",", "")))
            except (TypeError, ValueError):
                pass
    return found


def rag_sources(payload):
    sources = []
    for tool in tools_of(payload):
        if tool.get("toolName") != "rag":
            continue
        body = tool.get("data") or {}
        for source in body.get("sources") or []:
            if source.get("aboveThreshold"):
                sources.append(source)
    return sources


def tool_calls(payload):
    calls = []
    for step in (payload.get("data") or {}).get("route") or []:
        if step.get("status") != "SUCCESS":
            continue
        if step.get("name") in ("SQL", "RAG"):
            calls.append((step["name"], str((step.get("details") or {}).get("question") or "")))
    return calls


def answer_has(answer, fact):
    if str(fact).isdigit():
        return re.search(rf"(?<!\d){fact}(?!\d)", answer or "") is not None
    return fact in (answer or "")


def has_value(payload, target):
    return any(abs(number - float(target)) < 0.01 for number in sql_numbers(payload))


def score(item, payload):
    data = payload.get("data") or {}
    answer = str(data.get("answer") or "")
    names = [tool.get("toolName") for tool in tools_of(payload)]
    sources = rag_sources(payload)
    source_text = "\n".join(str(source.get("content") or "") for source in sources)
    source_names = " ".join(str(source.get("documentName") or "") for source in sources)
    calls = tool_calls(payload)
    kind = item["kind"]
    both_tools = "sql" in names and "rag" in names
    hop_ok = None
    evidence_complete = None
    if kind == "hop":
        sql_at = next((index for index, call in enumerate(calls) if call[0] == "SQL"), None)
        rag_at = next((index for index, call in enumerate(calls) if call[0] == "RAG"), None)
        rag_question = calls[rag_at][1] if rag_at is not None else ""
        blob = sql_blob(payload)
        hop_ok = (
            sql_at is not None
            and rag_at is not None
            and sql_at < rag_at
            and item["hopName"] in rag_question
            and item["hopName"] not in item["question"]
            and all(part in blob for part in item["sqlContains"])
        )
        evidence_complete = hop_ok and item["evidence"] in source_text and item["evidence"] in answer
        ok = both_tools and evidence_complete and item["documentName"] in source_names
        ok = ok and all(answer_has(answer, fact) for fact in item["answerFacts"])
    elif kind == "both":
        ok = both_tools and has_value(payload, item["sqlValue"])
        ok = ok and item["evidence"] in source_text and item["documentName"] in source_names
        ok = ok and all(answer_has(answer, fact) for fact in item["answerFacts"])
    elif kind == "sql-only":
        ok = both_tools and has_value(payload, item["sqlValue"])
        ok = ok and item["missingEvidence"] not in source_text
        ok = ok and all(answer_has(answer, fact) for fact in item["answerFacts"])
        ok = ok and any(word in answer for word in item["missingWords"])
        ok = ok and f"{item['missingEvidence']}是" not in answer
    elif kind == "doc-only":
        ok = both_tools and item["evidence"] in source_text and item["documentName"] in source_names
        ok = ok and not sql_rows(payload)
        ok = ok and all(answer_has(answer, fact) for fact in item["answerFacts"])
        ok = ok and any(word in answer for word in item["missingWords"])
    elif kind == "conflict":
        ok = both_tools and has_value(payload, item["sqlValue"])
        ok = ok and item["evidence"] in source_text and item["documentName"] in source_names
        ok = ok and all(answer_has(answer, fact) for fact in item["answerFacts"])
    else:
        ok = False
    return ok, hop_ok, evidence_complete, answer, names, calls, sources


def ingest_conflict():
    path = ROOT / "chinook-conflict.pdf"
    boundary = "----fg" + uuid.uuid4().hex
    head = (
        f"--{boundary}\r\n"
        f'Content-Disposition: form-data; name="file"; filename="{path.name}"\r\n'
        "Content-Type: application/pdf\r\n\r\n"
    ).encode("utf-8")
    tail = f"\r\n--{boundary}--\r\n".encode("utf-8")
    request = urllib.request.Request(
        "http://localhost:8080/api/documents",
        data=head + path.read_bytes() + tail,
        headers={"Content-Type": f"multipart/form-data; boundary={boundary}"},
        method="POST",
    )
    with urllib.request.urlopen(request, timeout=180) as response:
        payload = json.loads(response.read().decode("utf-8"))
    data = payload.get("data") or {}
    print(f"ingest {path.name} status={data.get('status')} id={data.get('documentId')}", flush=True)
    return data.get("status") in {"STORED", "ALREADY_STORED"}


def main():
    if not ingest_conflict():
        raise SystemExit("conflict document was not stored")
    spec = json.loads(QUESTIONS.read_text(encoding="utf-8"))
    records = []
    passed = 0
    hop_total = 0
    hop_complete = 0
    for item in spec["questions"]:
        status, payload, elapsed = post({"question": item["question"], "sessionId": "fg-" + item["id"]})
        ok, hop_ok, evidence_complete, answer, names, calls, sources = score(item, payload)
        if item["kind"] == "hop":
            hop_total += 1
            if evidence_complete:
                hop_complete += 1
        if status == 200 and ok:
            passed += 1
        records.append({
            "id": item["id"],
            "form": item["form"],
            "kind": item["kind"],
            "success": status == 200 and ok,
            "hopOk": hop_ok,
            "evidenceComplete": evidence_complete,
            "elapsedMs": elapsed,
            "question": item["question"],
            "answer": answer,
            "toolCalls": [{"tool": name, "question": text} for name, text in calls],
            "sqlRows": sql_rows(payload)[:3],
            "sources": [
                {
                    "documentName": source.get("documentName"),
                    "page": source.get("page"),
                    "content": source.get("content"),
                }
                for source in sources
            ],
        })
        print(f"{item['id']} success={status == 200 and ok} hop={hop_ok} tools={names} elapsedMs={elapsed}", flush=True)
    report = {
        "endpoint": ASK,
        "sourceQuestions": "tests/fusion/fusion-generalization-questions.json",
        "passed": passed,
        "total": len(spec["questions"]),
        "accuracy": round(passed / len(spec["questions"]), 3) if spec["questions"] else 0,
        "forms": sorted({item["form"] for item in spec["questions"]}),
        "multiHop": hop_total,
        "multiHopEvidenceComplete": hop_complete,
        "multiHopEvidenceRate": round(hop_complete / hop_total, 3) if hop_total else 0,
        "records": records,
    }
    stamp(report, spec)
    RESULTS.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(
        f"passed {passed}/{report['total']} accuracy={report['accuracy']} "
        f"hopEvidence={hop_complete}/{hop_total}"
    )


if __name__ == "__main__":
    main()
