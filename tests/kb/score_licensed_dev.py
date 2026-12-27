"""Score the ten licensed-document questions already stored in result JSON.

This is the dev set written while each file was added. It is not the frozen
holdout of 30 positives and 10 no-answer questions. No request is sent.
"""

import json
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

ROOT = Path(__file__).resolve().parent
OUT = ROOT / "licensed-dev-scorecard.json"
# Pages that contain the sentence used for that question.
EXPECT = [
    ("licensed-ingest-results.json", "gift-of-the-magi.pdf", [1]),
    ("licensed-docx-results.json", "tell-tale-heart.docx", [1]),
    ("licensed-png-results.json", "jing-ye-si.png", [1]),
    ("licensed-jpeg-results.json", "chun-xiao.jpg", [1]),
    ("licensed-scan-results.json", "bill-of-rights-1689-scan.pdf", [1]),
    ("licensed-table-results.json", "census-1790-table.pdf", [2]),
    ("licensed-constitution-results.json", "us-constitution.pdf", [5]),
    ("licensed-lunyu-results.json", "lunyu.pdf", [1]),
    ("licensed-gettysburg-results.json", "gettysburg-address-scan.pdf", [2, 3]),
    ("licensed-declaration-results.json", "declaration-of-independence.docx", [1]),
]
DISCLAIMER = ("常识", "而非文档依据", "不属于本次文档检索", "无法回答", "无法根据文档")


def top_sources(report):
    return report.get("sources") or []


def document_hit(sources, name):
    return any(source.get("documentName") == name for source in sources[:5])


def page_hit(sources, name, pages):
    return any(
        source.get("documentName") == name and source.get("page") in pages
        for source in sources[:5]
    )


def main():
    rows = []
    for filename, name, pages in EXPECT:
        report = json.loads((ROOT / filename).read_text(encoding="utf-8"))
        sources = top_sources(report)
        answer = report.get("answer") or ""
        fact = bool(report.get("factMatch"))
        doc_hit = document_hit(sources, name)
        page = page_hit(sources, name, pages)
        disclaimed = any(token in answer for token in DISCLAIMER)
        evidence = fact and doc_hit and page and not disclaimed
        top = sources[0] if sources else {}
        rank1_page = top.get("documentName") == name and top.get("page") in pages
        rows.append(
            {
                "file": name,
                "question": report.get("question"),
                "documentHit": doc_hit,
                "pageHit": page,
                "rank1PageHit": rank1_page,
                "expectedPages": pages,
                "rank1Page": top.get("page"),
                "rank1Document": top.get("documentName"),
                "factMatch": fact,
                "disclaimed": disclaimed,
                "evidenceSupport": evidence,
            }
        )
    count = len(rows)

    def rate(key):
        return sum(1 for row in rows if row[key])

    summary = {
        "split": "dev",
        "scope": "ten questions written with the licensed files, not the frozen holdout",
        "n": count,
        "recallAt5": rate("documentHit"),
        "documentHit": rate("documentHit"),
        "pageHit": rate("pageHit"),
        "rank1PageHit": rate("rank1PageHit"),
        "factMatch": rate("factMatch"),
        "evidenceSupport": rate("evidenceSupport"),
        "noAnswerSet": None,
        "rows": rows,
    }
    stamp(summary, {"split": "dev"})
    OUT.write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")
    print(
        f"n={count} recallAt5={summary['recallAt5']} pageHit={summary['pageHit']} "
        f"rank1Page={summary['rank1PageHit']} fact={summary['factMatch']} "
        f"evidence={summary['evidenceSupport']}"
    )


if __name__ == "__main__":
    main()
