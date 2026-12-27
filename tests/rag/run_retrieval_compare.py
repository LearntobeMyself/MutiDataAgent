"""Compare vector, BM25, hybrid, and rerank on the frozen A2 questions.

Production retrieval stays cosine top-5 with threshold 0.4. BM25, hybrid, and
rerank are scored offline and are not added unless this run says they win
without a P95 increase above 15%. Document scope is a live /api/rag/ask filter.
"""

import json
import math
import re
import subprocess
import time
import urllib.request
from collections import Counter
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from answer_norm import normalize_answer
from rag_score import judge
from result_meta import stamp

ROOT = Path(__file__).resolve().parent
QUESTIONS = ROOT / "a2-questions.json"
OUT = ROOT / "retrieval-compare-results.json"
ASK = "http://localhost:8080/api/rag/ask"
TOP_K = 5
THRESHOLDS = (0.3, 0.4, 0.5, 0.6)
TOKEN = re.compile(r"[a-z0-9]+|[\u4e00-\u9fff]")


def p95(values):
    ordered = sorted(values)
    index = max(0, math.ceil(0.95 * len(ordered)) - 1)
    return ordered[index]


def load_chunks():
    sql = (
        "SELECT json_build_object('documentName', document_name, 'page', page, 'content', content)::text "
        "FROM document_chunk"
    )
    completed = subprocess.run(
        ["docker", "exec", "mda-postgres", "psql", "-U", "postgres", "-d", "mda_vector", "-t", "-A", "-c", sql],
        check=True,
        capture_output=True,
        text=True,
        encoding="utf-8",
    )
    rows = []
    for line in completed.stdout.splitlines():
        line = line.strip()
        if line:
            rows.append(json.loads(line))
    return rows


class Bm25:
    def __init__(self, docs):
        self.docs = [TOKEN.findall((doc or "").lower()) for doc in docs]
        self.k1 = 1.5
        self.b = 0.75
        self.count = len(self.docs)
        self.avg = sum(len(doc) for doc in self.docs) / self.count if self.count else 0
        self.df = Counter()
        for doc in self.docs:
            for token in set(doc):
                self.df[token] += 1

    def scores(self, query):
        tokens = TOKEN.findall((query or "").lower())
        scored = []
        for doc in self.docs:
            freq = Counter(doc)
            length = len(doc) or 1
            total = 0.0
            for token in tokens:
                seen = freq.get(token)
                if not seen:
                    continue
                n = self.df[token]
                idf = math.log(1 + (self.count - n + 0.5) / (n + 0.5))
                denom = seen + self.k1 * (1 - self.b + self.b * length / (self.avg or 1))
                total += idf * (seen * (self.k1 + 1)) / denom
            scored.append(total)
        return scored


def top_indexes(scores, limit):
    return sorted(range(len(scores)), key=lambda index: scores[index], reverse=True)[:limit]


def evidence_hit(chunks, item, document_name):
    evidence = normalize_answer(item.get("evidence"))
    page = item.get("expectedPage")
    for chunk in chunks:
        if chunk.get("documentName") != document_name or chunk.get("page") != page:
            continue
        if evidence and evidence in normalize_answer(chunk.get("content")):
            return True
    return False


def ask(question, document_names=None):
    body = {"question": question}
    if document_names is not None:
        body["documentNames"] = document_names
    payload = json.dumps(body, ensure_ascii=False).encode("utf-8")
    request = urllib.request.Request(
        ASK,
        data=payload,
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    started = time.perf_counter()
    with urllib.request.urlopen(request, timeout=180) as response:
        parsed = json.loads(response.read().decode("utf-8"))
        status = response.status
    return status, parsed, round((time.perf_counter() - started) * 1000)


def source_view(source):
    return {
        "documentName": source.get("documentName"),
        "page": source.get("page"),
        "similarity": source.get("similarity"),
        "aboveThreshold": source.get("aboveThreshold"),
    }


def main():
    spec = json.loads(QUESTIONS.read_text(encoding="utf-8"))
    document_name = spec["documentName"]
    chunks = load_chunks()
    bm25 = Bm25([chunk.get("content") or "" for chunk in chunks])
    other_names = sorted({chunk["documentName"] for chunk in chunks if chunk["documentName"] != document_name})
    other_name = other_names[0] if other_names else None
    rows = []
    vector_retrieval_ms = []
    bm25_ms = []
    hybrid_ms = []
    for item in spec["questions"]:
        status, payload, elapsed = ask(item["question"])
        data = payload.get("data") or {}
        sources = data.get("sources") or []
        retrieval = data.get("retrieval") or {}
        elapsed_ms = data.get("elapsedMs") or {}
        judged = judge(item, document_name, data.get("answer") or "", sources, retrieval.get("topK") or TOP_K)
        started = time.perf_counter()
        scores = bm25.scores(item["question"])
        bm25_elapsed = round((time.perf_counter() - started) * 1000, 3)
        bm25_top = [chunks[index] for index in top_indexes(scores, TOP_K)]
        vector_keys = [
            (source.get("documentName"), source.get("page"), source.get("content") or "")
            for source in sources[:TOP_K]
        ]
        bm25_keys = [
            (chunk.get("documentName"), chunk.get("page"), chunk.get("content") or "")
            for chunk in bm25_top
        ]
        fused_scores = {}
        for rank, key in enumerate(vector_keys, start=1):
            fused_scores[key] = fused_scores.get(key, 0) + 1 / (60 + rank)
        for rank, key in enumerate(bm25_keys, start=1):
            fused_scores[key] = fused_scores.get(key, 0) + 1 / (60 + rank)
        fused = sorted(fused_scores, key=fused_scores.get, reverse=True)[:TOP_K]
        fused_chunks = [{"documentName": key[0], "page": key[1], "content": key[2]} for key in fused]
        rerank_started = time.perf_counter()
        query_tokens = TOKEN.findall(item["question"].lower())
        by_content = {}
        for source in sources[:TOP_K]:
            freq = Counter(TOKEN.findall((source.get("content") or "").lower()))
            by_content[id(source)] = sum(freq.get(token, 0) for token in query_tokens)
        reranked = sorted(sources[:TOP_K], key=lambda source: by_content[id(source)], reverse=True)
        rerank_elapsed = round((time.perf_counter() - rerank_started) * 1000, 3)
        page_sources = [
            source for source in sources
            if source.get("documentName") == document_name and source.get("page") == item["expectedPage"]
        ]
        best_similarity = max((source.get("similarity") or 0) for source in page_sources) if page_sources else None
        vector_retrieval_ms.append(elapsed_ms.get("retrieval") or 0)
        bm25_ms.append(bm25_elapsed)
        hybrid_ms.append((elapsed_ms.get("retrieval") or 0) + bm25_elapsed)
        rows.append({
            "id": item["id"],
            "httpStatus": status,
            "topK": retrieval.get("topK"),
            "threshold": retrieval.get("threshold"),
            "vector": judged,
            "vectorRetrievalMs": elapsed_ms.get("retrieval"),
            "answer": data.get("answer"),
            "sources": [source_view(source) for source in sources],
            "bm25EvidenceHit": evidence_hit(bm25_top, item, document_name),
            "bm25Ms": bm25_elapsed,
            "hybridEvidenceHit": evidence_hit(fused_chunks, item, document_name),
            "rerankEvidenceHit": evidence_hit(reranked, item, document_name),
            "rerankOrderChanged": [source.get("chunkId") for source in reranked] != [source.get("chunkId") for source in sources[:TOP_K]],
            "rerankMs": rerank_elapsed,
            "bestPageSimilarity": best_similarity,
            "clientElapsedMs": elapsed,
        })
        print(item["id"], "vector", judged["recallAt5"], "bm25", rows[-1]["bm25EvidenceHit"], "hybrid", rows[-1]["hybridEvidenceHit"], flush=True)

    vector_hits = hits_from(rows, lambda row: row["vector"]["recallAt5"])
    answer_hits = hits_from(rows, lambda row: row["vector"]["answerFact"])
    bm25_hits = hits_from(rows, lambda row: row["bm25EvidenceHit"])
    hybrid_hits = hits_from(rows, lambda row: row["hybridEvidenceHit"])
    rerank_hits = hits_from(rows, lambda row: row["rerankEvidenceHit"])
    sensitivity = {}
    for threshold in THRESHOLDS:
        found = 0
        for row, item in zip(rows, spec["questions"]):
            evidence = normalize_answer(item["evidence"])
            for source in row["sources"]:
                if source["documentName"] != document_name or source["page"] != item["expectedPage"]:
                    continue
                if (source["similarity"] or 0) >= threshold and evidence:
                    found += 1
                    break
        sensitivity[str(threshold)] = {"hits": found, "total": len(rows)}

    vector_p95 = p95(vector_retrieval_ms) if vector_retrieval_ms else 0
    bm25_p95 = p95(bm25_ms) if bm25_ms else 0
    hybrid_p95 = p95(hybrid_ms) if hybrid_ms else 0
    # Keyword overlap rerank of the same five chunks cannot add a miss that vector already missed.
    ship_bm25 = bm25_hits["hits"] > vector_hits["hits"] and bm25_p95 <= vector_p95 * 1.15
    ship_hybrid = hybrid_hits["hits"] > vector_hits["hits"] and hybrid_p95 <= vector_p95 * 1.15
    ship_rerank = False

    scope = {}
    first = spec["questions"][0]
    _, scoped_payload, _ = ask(first["question"], [document_name])
    scoped = (scoped_payload.get("data") or {})
    scoped_sources = scoped.get("sources") or []
    _, blocked_payload, _ = ask(first["question"], [other_name] if other_name else ["missing-document.pdf"])
    blocked = blocked_payload.get("data") or {}
    blocked_sources = blocked.get("sources") or []
    scope = {
        "questionId": first["id"],
        "allowedDocument": document_name,
        "allowedNames": sorted({source.get("documentName") for source in scoped_sources}),
        "allowedPageHit": any(
            source.get("documentName") == document_name and source.get("page") == first["expectedPage"]
            for source in scoped_sources
        ),
        "blockedDocument": other_name,
        "blockedNames": sorted({source.get("documentName") for source in blocked_sources}),
        "blockedExcludesTarget": all(source.get("documentName") != document_name for source in blocked_sources),
    }
    print("scope", scope["allowedPageHit"], scope["blockedExcludesTarget"], flush=True)

    report = stamp({
        "endpoint": ASK,
        "questionFile": "tests/rag/a2-questions.json",
        "split": spec.get("split"),
        "documentName": document_name,
        "chunkCount": len(chunks),
        "topK": TOP_K,
        "threshold": 0.4,
        "vectorEvidence": vector_hits,
        "vectorAnswerFact": answer_hits,
        "bm25Evidence": bm25_hits,
        "hybridEvidence": hybrid_hits,
        "rerankEvidence": rerank_hits,
        "vectorRetrievalP95Ms": vector_p95,
        "bm25P95Ms": bm25_p95,
        "hybridP95Ms": hybrid_p95,
        "thresholdSensitivity": sensitivity,
        "thresholdUnchanged": 0.4,
        "topKUnchanged": TOP_K,
        "shipBm25": ship_bm25,
        "shipHybrid": ship_hybrid,
        "shipRerank": ship_rerank,
        "documentScope": scope,
        "rerankOrderChanged": sum(1 for row in rows if row["rerankOrderChanged"]),
        "questions": rows,
        "note": "BM25 and hybrid are offline on the current chunk text. Rerank only reorders the vector top-5. None are added to the request path when they do not beat vector evidence inside the latency bound.",
    }, spec)
    OUT.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps({
        "vector": vector_hits,
        "answer": answer_hits,
        "bm25": bm25_hits,
        "hybrid": hybrid_hits,
        "rerank": rerank_hits,
        "p95": {"vector": vector_p95, "bm25": bm25_p95, "hybrid": hybrid_p95},
        "sensitivity": sensitivity,
        "ship": {"bm25": ship_bm25, "hybrid": ship_hybrid, "rerank": ship_rerank},
    }, ensure_ascii=False), flush=True)


def hits_from(rows, picker):
    found = sum(1 for row in rows if picker(row))
    return {"hits": found, "total": len(rows)}


if __name__ == "__main__":
    main()
