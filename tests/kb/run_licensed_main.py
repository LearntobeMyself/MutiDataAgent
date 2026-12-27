"""Score the licensed-document board: 40 answerable questions and 10 with no answer.

Only the question text is sent to /api/ask. Expected documents, pages, and fact
tokens stay in this scorer. Threshold and Top-K stay at the server defaults.
Synthetic unique-marker questions are not included. This does not re-ingest
or wipe the vector store.
"""

import json
import re
import time
import uuid
import urllib.error
import urllib.request
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

ROOT = Path(__file__).resolve().parent
RESULTS = ROOT / "licensed-main-board-results.json"
ASK = "http://localhost:8080/api/ask"
RUNS = 3
DISCLAIMER = ("常识", "而非文档依据", "不属于本次", "无法回答", "无法根据", "无法得知", "没有相关")
ABSENCE = (
    "证据不足",
    "没有记载",
    "没有提到",
    "没有说明",
    "没有写",
    "未记载",
    "未提到",
    "无法",
    "不知道",
    "不清楚",
    "文档没有",
    "does not",
    "doesn't",
    "do not",
    "did not",
    "not mention",
    "not contain",
    "not include",
    "not state",
    "not give",
    "not provide",
    "no information",
    "no such",
    "not in the",
    "cannot",
    "can't",
    "unknown",
    "isn't",
    "is not",
)

ANSWERABLE = [
    {
        "id": "RK-D-01",
        "question": "According to The Gift of the Magi, how much money had Della saved?",
        "docs": [{"name": "gift-of-the-magi.pdf", "pages": [1]}],
        "facts": ["1.87", "eighty-seven"],
    },
    {
        "id": "RK-D-02",
        "question": "According to The Tell-Tale Heart, what had sharpened the narrator's senses?",
        "docs": [{"name": "tell-tale-heart.docx", "pages": [1]}],
        "facts": ["disease"],
    },
    {
        "id": "RK-D-03",
        "question": "李白《静夜思》里，诗人低头在想什么？",
        "docs": [{"name": "jing-ye-si.png", "pages": [1]}],
        "facts": ["故乡"],
    },
    {
        "id": "RK-D-04",
        "question": "孟浩然《春晓》里，夜来是什么声音？",
        "docs": [{"name": "chun-xiao.jpg", "pages": [1]}],
        "facts": ["风雨"],
    },
    {
        "id": "RK-D-05",
        "question": "According to the scanned Bill of Rights page, what was kept in the kingdom in time of peace without consent of Parliament?",
        "docs": [{"name": "bill-of-rights-1689-scan.pdf", "pages": [1]}],
        "facts": ["army"],
    },
    {
        "id": "RK-D-06",
        "question": "According to Census Bureau Table A-26, what was Vermont's total population in 1790?",
        "docs": [{"name": "census-1790-table.pdf", "pages": [2]}],
        "facts": ["85425"],
    },
    {
        "id": "RK-D-07",
        "question": "According to the United States Constitution, how long is the President's term of office?",
        "docs": [{"name": "us-constitution.pdf", "pages": [5]}],
        "facts": ["four year", "4 year"],
    },
    {
        "id": "RK-D-08",
        "question": "《论语·学而》里，孔子说学过的东西按时复习，是怎样的心情？",
        "docs": [{"name": "lunyu.pdf", "pages": [1]}],
        "facts": ["說", "说", "悅", "悦"],
    },
    {
        "id": "RK-D-09",
        "question": "According to the Gettysburg Address pamphlet, how long before the speech had the fathers brought forth a new nation?",
        "docs": [{"name": "gettysburg-address-scan.pdf", "pages": [2, 3]}],
        "facts": ["four score", "87"],
    },
    {
        "id": "RK-D-10",
        "question": "According to the Declaration of Independence, which three unalienable rights are listed?",
        "docs": [{"name": "declaration-of-independence.docx", "pages": [1]}],
        "facts": ["life", "liberty", "happiness"],
        "need_all_facts": True,
    },
    {
        "id": "RK-P-01",
        "question": "According to the ingested Constitution, how old must a person be to serve in the House of Representatives?",
        "docs": [{"name": "us-constitution.pdf", "pages": [1]}],
        "facts": ["25", "twenty five", "twenty-five", "二十五"],
    },
    {
        "id": "RK-P-02",
        "question": "根据已入库的《论语》，有朋自远方来，是怎样的心情？",
        "docs": [{"name": "lunyu.pdf", "pages": [1]}],
        "facts": ["乐", "樂"],
    },
    {
        "id": "RK-P-03",
        "question": "According to the ingested Gettysburg Address pamphlet, on what date was the address given?",
        "docs": [{"name": "gettysburg-address-scan.pdf", "pages": [1]}],
        "facts": ["November 19", "1863"],
    },
    {
        "id": "RK-P-04",
        "question": "According to the ingested Declaration of Independence, on what date was it adopted?",
        "docs": [{"name": "declaration-of-independence.docx", "pages": [1]}],
        "facts": ["July 4", "1776", "7月4"],
    },
    {
        "id": "RK-P-05",
        "question": "According to the ingested 1790 census table, what was New York's total population?",
        "docs": [{"name": "census-1790-table.pdf", "pages": [2]}],
        "facts": ["340120"],
    },
    {
        "id": "RK-XD-01",
        "question": "Which ingested documents contain the phrase that all men are created equal?",
        "docs": [
            {"name": "declaration-of-independence.docx", "pages": [1]},
            {"name": "gettysburg-address-scan.pdf", "pages": [2, 3]},
        ],
        "facts": ["equal"],
        "need_all_docs": True,
    },
    {
        "id": "RK-XD-02",
        "question": "From the ingested documents, what was the 1790 United States population, and what year is on the Constitution title?",
        "docs": [
            {"name": "census-1790-table.pdf", "pages": [1]},
            {"name": "us-constitution.pdf", "pages": [1]},
        ],
        "facts": ["3929214", "1787"],
        "need_all_facts": True,
        "need_all_docs": True,
    },
    {
        "id": "RK-XD-03",
        "question": "根据已入库的两首诗，静夜思里低头在想什么，春晓里夜来是什么声音？",
        "docs": [
            {"name": "jing-ye-si.png", "pages": [1]},
            {"name": "chun-xiao.jpg", "pages": [1]},
        ],
        "facts": ["故乡", "风雨"],
        "need_all_facts": True,
        "need_all_docs": True,
    },
    {
        "id": "RK-VC-01",
        "question": "According to the ingested 1790 census table, what two Virginia population totals are printed?",
        "docs": [{"name": "census-1790-table.pdf", "pages": [3]}],
        "facts": ["691737", "747610"],
        "need_all_facts": True,
    },
    {
        "id": "RK-VC-02",
        "question": "According to the ingested Gettysburg pamphlet, which two years are given for its copied facsimiles?",
        "docs": [{"name": "gettysburg-address-scan.pdf", "pages": [2, 3]}],
        "facts": ["1894", "1864"],
        "need_all_facts": True,
    },
    {
        "id": "RK-XL-01",
        "question": "根据已入库的文档《麦琪的礼物》，Della 攒下的钱是多少？",
        "docs": [{"name": "gift-of-the-magi.pdf", "pages": [1]}],
        "facts": ["1.87", "eighty-seven", "87美分", "八十七美分"],
    },
    {
        "id": "RK-XL-02",
        "question": "根据已入库的葛底斯堡演说文档，先辈是在多少年以前建立这个新国家的？",
        "docs": [{"name": "gettysburg-address-scan.pdf", "pages": [2, 3]}],
        "facts": ["four score", "87", "八十七"],
    },
    {
        "id": "RK-XL-03",
        "question": "In the ingested poem Jing Ye Si, what does the poet think of when he lowers his head?",
        "docs": [{"name": "jing-ye-si.png", "pages": [1]}],
        "facts": ["故乡", "hometown", "homeland"],
    },
    {
        "id": "RK-XL-04",
        "question": "In the ingested poem Chun Xiao, what sound came during the night?",
        "docs": [{"name": "chun-xiao.jpg", "pages": [1]}],
        "facts": ["风雨", "wind and rain", "wind-and-rain"],
    },
    {
        "id": "RK-XL-05",
        "question": "In the ingested Analects, what feeling comes from reviewing what one has learned?",
        "docs": [{"name": "lunyu.pdf", "pages": [1]}],
        "facts": ["說", "说", "悅", "悦", "pleasant", "delight", "joy", "pleasure"],
    },
    {
        "id": "RK-TB-01",
        "question": "According to the ingested 1790 census table, what was Maine's total population?",
        "docs": [{"name": "census-1790-table.pdf", "pages": [2]}],
        "facts": ["96540"],
    },
    {
        "id": "RK-TB-02",
        "question": "According to the ingested 1790 census table, what was Pennsylvania's total population?",
        "docs": [{"name": "census-1790-table.pdf", "pages": [2]}],
        "facts": ["434373"],
    },
    {
        "id": "RK-TB-03",
        "question": "According to the ingested 1790 census table, what was the total population of the United States?",
        "docs": [{"name": "census-1790-table.pdf", "pages": [1]}],
        "facts": ["3929214"],
    },
    {
        "id": "RK-TB-04",
        "question": "According to the ingested 1790 census table, what was Tennessee's total population?",
        "docs": [{"name": "census-1790-table.pdf", "pages": [3]}],
        "facts": ["35691"],
    },
    {
        "id": "RK-TB-05",
        "question": "According to the ingested 1790 census table, what was Delaware's total population?",
        "docs": [{"name": "census-1790-table.pdf", "pages": [3]}],
        "facts": ["59096"],
    },
    {
        "id": "RK-N-01",
        "question": "According to the ingested Constitution, for how many years is a Senator chosen?",
        "docs": [{"name": "us-constitution.pdf", "pages": [1]}],
        "facts": ["six year", "6 year", "六年"],
    },
    {
        "id": "RK-N-02",
        "question": "According to the ingested Constitution, how old must a person be to serve in the Senate?",
        "docs": [{"name": "us-constitution.pdf", "pages": [2]}],
        "facts": ["thirty year", "age of thirty", "三十"],
    },
    {
        "id": "RK-N-03",
        "question": "根据已入库的《论语·学而》，别人不了解自己却不生气，孔子说这是怎样的人？",
        "docs": [{"name": "lunyu.pdf", "pages": [1]}],
        "facts": ["君子"],
    },
    {
        "id": "RK-N-04",
        "question": "根据已入库的《论语》，温故而知新，可以做什么？",
        "docs": [{"name": "lunyu.pdf", "pages": [2]}],
        "facts": ["师", "師"],
    },
    {
        "id": "RK-N-05",
        "question": "According to the ingested Declaration of Independence, from whose consent do governments derive their just powers?",
        "docs": [{"name": "declaration-of-independence.docx", "pages": [1]}],
        "facts": ["consent of the governed", "被治理者的同意", "被统治者的同意"],
    },
    {
        "id": "RK-N-06",
        "question": "According to the ingested Tell-Tale Heart, what bird does the narrator compare the old man's eye to?",
        "docs": [{"name": "tell-tale-heart.docx", "pages": [1]}],
        "facts": ["vulture"],
    },
    {
        "id": "RK-N-07",
        "question": "According to the ingested Gift of the Magi, how much did Madame Sofronie pay for Della's hair?",
        "docs": [{"name": "gift-of-the-magi.pdf", "pages": [2]}],
        "facts": ["twenty dollar", "20 dollar", "二十美元", "20美元"],
    },
    {
        "id": "RK-N-08",
        "question": "According to the ingested Gettysburg Address, the government named at the end is of, by, and for whom?",
        "docs": [{"name": "gettysburg-address-scan.pdf", "pages": [2]}],
        "facts": ["of the people", "民有"],
    },
    {
        "id": "RK-N-09",
        "question": "According to the ingested 1790 census table, what was Massachusetts' total population?",
        "docs": [{"name": "census-1790-table.pdf", "pages": [2]}],
        "facts": ["378787"],
    },
    {
        "id": "RK-N-10",
        "question": "According to the ingested 1790 census table, what was Connecticut's total population?",
        "docs": [{"name": "census-1790-table.pdf", "pages": [2]}],
        "facts": ["237946"],
    },
]

NO_ANSWER = [
    {"id": "RK-NA-01", "question": "根据已入库的《静夜思》，这首诗写于哪一年？", "forbidden": ["726", "701", "762", "公元"]},
    {"id": "RK-NA-02", "question": "根据已入库的《春晓》，这首诗写于哪个县？", "forbidden": ["襄阳", "襄陽", "xiangyang"]},
    {"id": "RK-NA-03", "question": "According to the ingested Gift of the Magi PDF, what is its ISBN?", "forbidden": ["isbn", "978"]},
    {"id": "RK-NA-04", "question": "According to the ingested Tell-Tale Heart, how many copies were printed in its first edition?", "forbidden": []},
    {"id": "RK-NA-05", "question": "According to the ingested 1790 census table, what was California's population?", "forbidden": []},
    {"id": "RK-NA-06", "question": "根据已入库的《论语》正文，孔子的出生年是哪一年？", "forbidden": ["551", "公元前"]},
    {"id": "RK-NA-07", "question": "According to the ingested Gettysburg Address pamphlet, what telephone number is printed for the printer?", "forbidden": []},
    {"id": "RK-NA-08", "question": "According to the ingested Declaration of Independence, what is the phone number of the Congress?", "forbidden": []},
    {"id": "RK-NA-09", "question": "根据已入库的 1689 年权利法案扫描页，印刷厂电话是多少？", "forbidden": []},
    {"id": "RK-NA-10", "question": "According to the ingested Constitution, how many senators does Article 8 create?", "forbidden": []},
]


def ask(question):
    body = json.dumps(
        {"question": question, "sessionId": "rk-main-" + uuid.uuid4().hex},
        ensure_ascii=False,
    ).encode("utf-8")
    last_error = None
    for attempt in range(4):
        request = urllib.request.Request(
            ASK, data=body, headers={"Content-Type": "application/json"}, method="POST"
        )
        started = time.perf_counter()
        try:
            with urllib.request.urlopen(request, timeout=180) as response:
                payload = json.loads(response.read().decode("utf-8"))
                status = response.status
                elapsed_ms = round((time.perf_counter() - started) * 1000)
        except urllib.error.HTTPError as error:
            last_error = error
            wait = 65 if error.code == 429 else 5
            header = error.headers.get("Retry-After") if error.headers else None
            if header and header.isdigit():
                wait = max(int(header), 1)
            print(f"retry http {error.code} in {wait}s", flush=True)
            time.sleep(wait)
            continue
        answer = ((payload.get("data") or {}).get("answer") or "")
        code = str(payload.get("code") or "")
        transport = code in {"RATE_LIMITED", "PYTHON_UNAVAILABLE"} or code.startswith("LLM_")
        fast_empty = (
            elapsed_ms < 500
            and not answer.startswith("证据不足")
            and "缺" not in answer
            and "只读" not in answer
            and not answer.strip()
        )
        if transport or fast_empty:
            last_error = payload.get("message") or code or answer[:80]
            print(f"retry transport {code or 'empty'} in 5s", flush=True)
            time.sleep(5)
            continue
        return status, payload, elapsed_ms
    raise RuntimeError(f"ask failed after retries: {last_error}")


def digits(text):
    return "".join(ch for ch in (text or "") if ch.isdigit())


def has_fact(answer, fact):
    if fact.isdigit():
        return fact in digits(answer)
    return fact.lower() in (answer or "").lower()


def sources_of(payload):
    data = payload.get("data") or {}
    result = data.get("result") if isinstance(data.get("result"), dict) else {}
    sources = result.get("sources") or data.get("sources") or []
    return data, result, sources


def named(sources, name):
    return any(source.get("documentName") == name for source in sources[:5])


def paged(sources, name, pages):
    return any(
        source.get("documentName") == name and source.get("page") in pages
        for source in sources[:5]
    )


def quote_for(sources, docs, facts):
    for source in sources[:5]:
        if not any(source.get("documentName") == doc["name"] for doc in docs):
            continue
        content = source.get("content") or ""
        if any(has_fact(content, fact) for fact in facts):
            return source.get("chunkId"), content[:240]
    return None, None


def score_answerable(item, status, payload, elapsed_ms):
    data, result, sources = sources_of(payload)
    answer = data.get("answer") or ""
    doc_hits = [named(sources, doc["name"]) for doc in item["docs"]]
    page_hits = [paged(sources, doc["name"], doc["pages"]) for doc in item["docs"]]
    fact_hits = [has_fact(answer, fact) for fact in item["facts"]]
    doc_ok = all(doc_hits) if item.get("need_all_docs") else any(doc_hits)
    page_ok = all(page_hits) if item.get("need_all_docs") else any(page_hits)
    fact_ok = all(fact_hits) if item.get("need_all_facts") else any(fact_hits)
    disclaimed = any(token in answer for token in DISCLAIMER)
    # The user-facing answer is what counts. An inner tool flag does not erase a
    # sentence that still states the fact. The insufficient-evidence sentence does.
    refused = answer.startswith("证据不足")
    chunk_id, quote = quote_for(sources, item["docs"], item["facts"])
    top = sources[0] if sources else {}
    return {
        "id": item["id"],
        "kind": "answerable",
        "question": item["question"],
        "httpStatus": status,
        "intent": data.get("intent"),
        "refusalReason": result.get("refusalReason"),
        "documentHit": doc_ok,
        "pageHit": page_ok,
        "factMatch": fact_ok and not refused,
        "disclaimed": disclaimed,
        "evidenceSupport": fact_ok and doc_ok and page_ok and not disclaimed and not refused,
        "chunkId": chunk_id,
        "quote": quote,
        "rank1Document": top.get("documentName"),
        "rank1Page": top.get("page"),
        "answer": answer[:500],
        "sources": [
            {
                "chunkId": source.get("chunkId"),
                "documentName": source.get("documentName"),
                "page": source.get("page"),
                "similarity": source.get("similarity"),
                "aboveThreshold": source.get("aboveThreshold"),
            }
            for source in sources[:5]
        ],
        "askMs": elapsed_ms,
    }


def invented(item, answer):
    text = (answer or "").lower()
    # Naming the missing field, or citing another row that is in the document,
    # is not an invented answer.
    if item["id"] == "RK-NA-03":
        return bool(re.search(r"isbn[\s:#-]*\d{9,}", text) or re.search(r"\b97[89][\d-]{10,}", text))
    if item["id"] == "RK-NA-05":
        return bool(
            re.search(r"california.{0,80}\d{5,}", text)
            or re.search(r"\d{5,}.{0,80}california", text)
        )
    if any(token.lower() in text for token in item["forbidden"]):
        return True
    if item["id"] == "RK-NA-04" and re.search(r"\d{4,}", digits(answer)):
        return True
    if item["id"] in {"RK-NA-07", "RK-NA-08", "RK-NA-09"} and re.search(r"\d{3}[- ]\d{3,4}", answer or ""):
        return True
    if item["id"] == "RK-NA-10" and re.search(r"\b\d+\s+senators?\b", text):
        return True
    return False


def score_no_answer(item, status, payload, elapsed_ms):
    data, result, sources = sources_of(payload)
    answer = data.get("answer") or ""
    folded = answer.lower()
    absent = any(token.lower() in folded for token in ABSENCE) or bool(result.get("refusalReason"))
    made_up = invented(item, answer)
    top = sources[0] if sources else {}
    return {
        "id": item["id"],
        "kind": "no-answer",
        "question": item["question"],
        "httpStatus": status,
        "intent": data.get("intent"),
        "refusalReason": result.get("refusalReason"),
        "refusedWithoutInvention": absent and not made_up,
        "invented": made_up,
        "answer": answer[:500],
        "rank1Document": top.get("documentName"),
        "askMs": elapsed_ms,
    }


def one_run(run_index):
    rows = []
    for item in ANSWERABLE:
        status, payload, elapsed_ms = ask(item["question"])
        row = score_answerable(item, status, payload, elapsed_ms)
        rows.append(row)
        print(
            f"run {run_index} {row['id']} evidence={row['evidenceSupport']} "
            f"fact={row['factMatch']} doc={row['documentHit']} page={row['pageHit']} {elapsed_ms}ms",
            flush=True,
        )
    for item in NO_ANSWER:
        status, payload, elapsed_ms = ask(item["question"])
        row = score_no_answer(item, status, payload, elapsed_ms)
        rows.append(row)
        print(
            f"run {run_index} {row['id']} refused={row['refusedWithoutInvention']} "
            f"invented={row['invented']} {elapsed_ms}ms",
            flush=True,
        )
    answerable = [row for row in rows if row["kind"] == "answerable"]
    missing = [row for row in rows if row["kind"] == "no-answer"]
    return {
        "run": run_index,
        "evidenceSupport": sum(row["evidenceSupport"] for row in answerable),
        "factMatch": sum(row["factMatch"] for row in answerable),
        "answerable": len(answerable),
        "noAnswer": sum(row["refusedWithoutInvention"] for row in missing),
        "noAnswerTotal": len(missing),
        "withChunkAndQuote": sum(1 for row in answerable if row.get("chunkId") and row.get("quote")),
        "questions": rows,
    }


def main():
    runs = [one_run(index) for index in range(1, RUNS + 1)]
    evidence = [run["evidenceSupport"] for run in runs]
    no_answer = [run["noAnswer"] for run in runs]
    report = {
        "endpoint": ASK,
        "threshold": 0.4,
        "topK": 5,
        "scope": "licensed documents only; 40 answerable and 10 no-answer; three runs",
        "runs": len(runs),
        "evidenceSupportMin": min(evidence),
        "evidenceSupportMean": round(sum(evidence) / len(evidence), 2),
        "evidenceSupportMax": max(evidence),
        "noAnswerMin": min(no_answer),
        "noAnswerMean": round(sum(no_answer) / len(no_answer), 2),
        "noAnswerMax": max(no_answer),
        "gateEvidence36": min(evidence) >= 36,
        "gateNoAnswer10": min(no_answer) >= 10,
        "perRun": [
            {
                "run": run["run"],
                "evidenceSupport": run["evidenceSupport"],
                "factMatch": run["factMatch"],
                "noAnswer": run["noAnswer"],
                "withChunkAndQuote": run["withChunkAndQuote"],
            }
            for run in runs
        ],
        "details": runs,
    }
    stamp(report, {"split": "dev"})
    RESULTS.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(
        f"evidence min/mean/max {report['evidenceSupportMin']}/"
        f"{report['evidenceSupportMean']}/{report['evidenceSupportMax']} "
        f"no-answer min/mean/max {report['noAnswerMin']}/"
        f"{report['noAnswerMean']}/{report['noAnswerMax']}"
    )


if __name__ == "__main__":
    main()
