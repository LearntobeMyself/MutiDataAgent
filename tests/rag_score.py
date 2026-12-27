"""Split RAG scoring into retrieval, answer fact, and evidence support.

A unique token in the answer is not enough. The expected evidence phrase must
also be in the retrieved page.
"""

from answer_norm import normalize_answer


def top_sources(sources, top_k):
    ranked = sorted(sources or [], key=lambda source: source.get("similarity") or 0, reverse=True)
    return ranked[:top_k]


def judge(item, document_name, answer, sources, top_k=5):
    ranked = top_sources(sources, top_k)
    evidence = normalize_answer(item.get("evidence"))
    page = item.get("expectedPage")
    document_hit = any(source.get("documentName") == document_name for source in ranked)
    page_hits = [
        source
        for source in ranked
        if source.get("documentName") == document_name and source.get("page") == page
    ]
    page_hit = bool(page_hits)
    evidence_in_page = any(evidence and evidence in normalize_answer(source.get("content")) for source in page_hits)
    supported = [
        source
        for source in page_hits
        if source.get("aboveThreshold") is True
        and evidence
        and evidence in normalize_answer(source.get("content"))
    ]
    answer_text = normalize_answer(answer)
    answer_fact = any(normalize_answer(fact) in answer_text for fact in item.get("answerFacts") or [])
    unique_marker_only = answer_fact and not evidence_in_page
    correct = page_hit and evidence_in_page and answer_fact and bool(supported)
    return {
        "documentHit": document_hit,
        "pageHit": page_hit,
        "recallAt5": evidence_in_page,
        "answerFact": answer_fact,
        "answerHasEvidence": bool(supported),
        "uniqueMarkerOnly": unique_marker_only,
        "correct": correct,
    }


def rates(records):
    total = len(records)

    def ratio(key):
        hits = sum(1 for record in records if record.get(key))
        return {"hits": hits, "total": total, "rate": 0 if total == 0 else round(hits / total, 3)}

    return {
        "retrievalRecallAt5": ratio("recallAt5"),
        "documentHitRate": ratio("documentHit"),
        "pageHitRate": ratio("pageHit"),
        "answerFactRate": ratio("answerFact"),
        "answerHasEvidenceRate": ratio("answerHasEvidence"),
    }


def unique_marker_does_not_pass():
    item = {
        "expectedPage": 1,
        "evidence": "Bluetooth version: V5.0",
        "answerFacts": ["V5.0"],
    }
    sources = [
        {
            "documentName": "manual.pdf",
            "page": 1,
            "similarity": 0.9,
            "aboveThreshold": True,
            "content": "device code V5.0",
        }
    ]
    judged = judge(item, "manual.pdf", "The version is V5.0", sources)
    return judged["answerFact"] is True and judged["uniqueMarkerOnly"] is True and judged["correct"] is False


def refusal_reason(data, rag):
    reason = (rag or {}).get("refusalReason") or (data or {}).get("refusalReason")
    if reason in {"NO_RETRIEVAL", "INSUFFICIENT_EVIDENCE", "LLM_REFUSAL"}:
        return reason
    answer = ((data or {}).get("answer") or (rag or {}).get("answer") or "").replace("’", "'").lower()
    if answer == "没有检索到足够相关的文档内容":
        return "NO_RETRIEVAL"
    if answer.startswith("证据不足"):
        return "INSUFFICIENT_EVIDENCE"
    if "不知道" in answer or "i don't know" in answer or "i do not know" in answer:
        return "LLM_REFUSAL"
    return None


def duration_phrase_still_passes():
    item = {
        "expectedPage": 1,
        "evidence": "hold the play/pause button 2 seconds",
        "answerFacts": ["2 seconds"],
    }
    sources = [
        {
            "documentName": "manual.pdf",
            "page": 1,
            "similarity": 0.8,
            "aboveThreshold": True,
            "content": "hold the play/pause button 2 seconds for frequency auto search",
        }
    ]
    judged = judge(item, "manual.pdf", "按住播放键 2 秒", sources)
    return judged["answerFact"] is True and judged["answerHasEvidence"] is True and judged["correct"] is True
