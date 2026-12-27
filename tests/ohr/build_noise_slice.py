"""Freeze 8 OHR questions, 15 percent of the 52-question subset, for one official noise tier.

The page body is read from the parquet at run time. This file does not copy it.
"""

import json
from pathlib import Path

import pandas as pd

ROOT = Path(__file__).resolve().parent
QUESTIONS = ROOT / "questions.json"
PARQUET = ROOT.parents[1] / "data" / "ohr-bench" / "official" / "OHR-Bench.parquet"
OUT = ROOT / "noise-questions.json"
NOISE = "semantic_noise_severe"
TAKE = {"text": 3, "table": 3, "equation": 2}


def main():
    spec = json.loads(QUESTIONS.read_text(encoding="utf-8"))
    frame = pd.read_parquet(PARQUET, columns=["doc_name", "page_idx", NOISE])
    available = {
        (str(row.doc_name), int(row.page_idx))
        for _, row in frame.iterrows()
        if isinstance(row[NOISE], str) and row[NOISE].strip()
    }
    chosen = []
    for source, count in TAKE.items():
        pool = [
            item
            for item in spec["questions"]
            if item.get("evidenceSource") == source
            and (item["docName"], int(item["sourcePage"])) in available
        ]
        pool.sort(key=lambda item: item["id"])
        if len(pool) < count:
            raise SystemExit(f"{source} has {len(pool)} pages with {NOISE}, need {count}")
        chosen.extend(pool[:count])
    payload = {
        "benchmark": "OHR-Bench noise slice",
        "source": "data/ohr-bench/official/OHR-Bench.parquet",
        "subset": "tests/ohr/questions.json",
        "subsetSize": len(spec["questions"]),
        "noiseField": NOISE,
        "notOfficialFullSet": True,
        "endpoint": spec["endpoint"],
        "uploadEndpoint": spec["uploadEndpoint"],
        "topK": spec["topK"],
        "threshold": spec["threshold"],
        "questions": [
            {
                "id": item["id"],
                "evidenceSource": item["evidenceSource"],
                "domain": item["domain"],
                "docName": item["docName"],
                "fileName": "ohr-noise-" + item["id"] + ".pdf",
                "sourcePage": item["sourcePage"],
                "officialId": item["officialId"],
                "question": item["question"],
                "answer": item["answer"],
                "noiseField": NOISE,
            }
            for item in chosen
        ],
    }
    OUT.write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")
    print("wrote", len(payload["questions"]), "of", payload["subsetSize"])


if __name__ == "__main__":
    main()
