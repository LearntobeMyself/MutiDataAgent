"""Score saved OHR answers with the official page hit and token F1.

This does not call the model again and does not upload documents.
Page hit uses the already saved /api/rag/ask sources. Each uploaded file is
the single official evidence page, so a hit is that file among sources at or
above the saved threshold. The response page is the page inside that
one-page file, not a second copy of evidence_page_no.

Token F1 and exact match follow OHR-Bench src/metric/common.py:
normalize_answer, whitespace tokens, and jieba.lcut when either side has CJK.
"""

import json
import re
import string
import unicodedata
from collections import Counter, defaultdict
from pathlib import Path
import sys

import jieba

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

ROOT = Path(__file__).resolve().parent
OUT = ROOT / "official-metrics.json"


def normalize_answer(value):
    text = str(value or "").lower()
    text = re.sub(r"\b(a|an|the)\b", " ", text)
    text = "".join(ch for ch in text if ch not in set(string.punctuation))
    return " ".join(text.split())


def has_cjk(value):
    for char in value:
        try:
            if "CJK" in unicodedata.name(char):
                return True
        except ValueError:
            continue
    return False


def f1_score(prediction, ground_truth):
    normalized_prediction = normalize_answer(prediction)
    normalized_ground_truth = normalize_answer(ground_truth)
    if normalized_prediction in {"yes", "no", "noanswer"} and normalized_prediction != normalized_ground_truth:
        return 0.0
    if normalized_ground_truth in {"yes", "no", "noanswer"} and normalized_prediction != normalized_ground_truth:
        return 0.0
    if has_cjk(str(prediction or "")) or has_cjk(str(ground_truth or "")):
        prediction_tokens = jieba.lcut(normalized_prediction)
        ground_truth_tokens = jieba.lcut(normalized_ground_truth)
    else:
        prediction_tokens = normalized_prediction.split()
        ground_truth_tokens = normalized_ground_truth.split()
    if not prediction_tokens or not ground_truth_tokens:
        return 0.0
    common = Counter(prediction_tokens) & Counter(ground_truth_tokens)
    num_same = sum(common.values())
    if num_same == 0:
        return 0.0
    precision = num_same / len(prediction_tokens)
    recall = num_same / len(ground_truth_tokens)
    return (2 * precision * recall) / (precision + recall)


def exact_match(prediction, ground_truth):
    return 1.0 if normalize_answer(prediction) == normalize_answer(ground_truth) else 0.0


def above_names(sources):
    found = []
    for source in sources or []:
        if source.get("aboveThreshold") is True:
            found.append(source.get("documentName"))
    return found


def gold_answers(record):
    expected = record.get("expectedAnswer")
    if isinstance(expected, list):
        return [str(item) for item in expected]
    return [str(expected or "")]


def evidence_files(question):
    if question.get("evidenceSource") == "cross-document":
        return [part["fileName"] for part in question.get("parts") or []]
    return [question["fileName"]]


def load_questions(path):
    spec = json.loads(path.read_text(encoding="utf-8"))
    return {item["id"]: item for item in spec["questions"]}


def score_file(result_path, question_path):
    report = json.loads(result_path.read_text(encoding="utf-8"))
    questions = load_questions(question_path)
    rows = []
    for record in report["questions"]:
        question = questions[record["id"]]
        files = evidence_files(question)
        names = above_names(record.get("sources"))
        hits = [name for name in files if name in names]
        answers = gold_answers(record)
        f1_values = [f1_score(record.get("answer"), answer) for answer in answers]
        em_values = [exact_match(record.get("answer"), answer) for answer in answers]
        rows.append(
            {
                "id": record["id"],
                "evidenceSource": record["evidenceSource"],
                "officialEvidenceSource": question.get("officialEvidenceSource")
                or {"equation": "formula"}.get(record["evidenceSource"], record["evidenceSource"]),
                "docName": question.get("docName"),
                "evidencePageNo": question.get("sourcePage"),
                "fileName": files,
                "pageHit": len(hits) == len(files) and len(files) > 0,
                "pageHits": len(hits),
                "pageCount": len(files),
                "responsePages": [
                    source.get("page")
                    for source in record.get("sources") or []
                    if source.get("documentName") in files and source.get("aboveThreshold") is True
                ],
                "f1": round(sum(f1_values) / len(f1_values), 4) if f1_values else 0.0,
                "exactMatch": round(sum(em_values) / len(em_values), 4) if em_values else 0.0,
                "recallAtK": record.get("recallAtK"),
            }
        )
    return rows


def aggregate(rows):
    grouped = defaultdict(list)
    for row in rows:
        grouped[row["evidenceSource"]].append(row)
        grouped["all"].append(row)
    rendered = {}
    for name, bucket in grouped.items():
        total = len(bucket)
        page_hit = sum(1 for row in bucket if row["pageHit"])
        pages = sum(row["pageCount"] for row in bucket)
        page_hits = sum(row["pageHits"] for row in bucket)
        rendered[name] = {
            "questions": total,
            "pageHit": page_hit,
            "pageHitRate": round(page_hit / total, 4) if total else None,
            "evidencePages": pages,
            "evidencePagesHit": page_hits,
            "evidencePageRate": round(page_hits / pages, 4) if pages else None,
            "avgF1": round(sum(row["f1"] for row in bucket) / total, 4) if total else None,
            "avgExactMatch": round(sum(row["exactMatch"] for row in bucket) / total, 4) if total else None,
        }
    return rendered


def main():
    assert exact_match("280,714", "280,714") == 1.0
    assert f1_score("280,714", "280,714") == 1.0
    assert abs(f1_score("the total is 280,714", "280,714") - 0.5) < 1e-9
    assert f1_score("yes", "no") == 0.0
    frozen = score_file(ROOT / "results.json", ROOT / "questions.json")
    layout = score_file(ROOT / "layout-results.json", ROOT / "layout-questions.json")
    combined = frozen + layout
    report = {
        "benchmark": "OHR-Bench official metrics on the local subset",
        "notOfficialFullSet": True,
        "officialClaim": "指标公式来自 OHR-Bench 的 RetrievalTask 和 QuestAnswer，题集不是完整官方评测，也不是主办方成绩。",
        "officialScript": "opendatalab/OHR-Bench evaluator.py，检索见 src/tasks/retrieval.py，生成见 src/tasks/quest_answer.py，F1 见 src/metric/common.py 的 f1_score。",
        "fieldMap": {
            "ID": "officialId",
            "questions": "question",
            "answers": "answer",
            "doc_name": "docName",
            "doc_type": "domain",
            "answer_form": "answerForm",
            "evidence_source": "evidenceSource；冻结题里的 formula 记为 equation，qas_v2 的 reading_order 记为 reading-order",
            "evidence_page_no": "sourcePage",
            "evidence_context": "不入库。冻结题文件里有原文，布局题文件没有复制",
            "retrieval.file_name": "source.documentName。官方比较去掉域名前缀后的 doc_name；这里比较的是抽页后的文件名",
            "retrieval.page_idx": "抽页文件只有证据页，接口返回的 page 是该文件内部页码，期望为 1",
        },
        "pageHitDefinition": "阈值以上的来源里包含该题抽取出的证据页文件。跨文档题要求两页都在。",
        "generationDefinition": "官方 normalize_answer 后的 token F1，跨文档题对两个标准答案分别计算再平均。精确匹配是归一化后全文相等。",
        "frozen52": aggregate(frozen),
        "layout25": aggregate(layout),
        "combined77": aggregate(combined),
        "questions": combined,
    }
    stamp(report)
    OUT.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print("frozen", report["frozen52"]["all"])
    print("layout", report["layout25"]["all"])
    print("combined", report["combined77"]["all"])


if __name__ == "__main__":
    main()
