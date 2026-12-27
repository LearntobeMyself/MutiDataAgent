"""Count OHR-Bench evidence sources. Does not upload or rewrite the subset."""

import json
from collections import Counter
from pathlib import Path

import pandas as pd

PARQUET = Path(__file__).resolve().parents[2] / "data" / "ohr-bench" / "official" / "OHR-Bench.parquet"
OUT = Path(__file__).resolve().parent / "source-census.json"


def main():
    frame = pd.read_parquet(PARQUET)
    sources = Counter()
    forms = Counter()
    domains = Counter()
    questions = 0
    for _, row in frame.iterrows():
        qas = row.qas
        if qas is None:
            continue
        ids = list(qas["ID"])
        for index in range(len(ids)):
            questions += 1
            sources[str(qas["evidence_source"][index])] += 1
            forms[str(qas["answer_form"][index])] += 1
            domains[str(qas["doc_type"][index] or row.domain)] += 1
    keys = set()
    sample = frame.iloc[0].qas
    if sample is not None:
        keys = sorted(sample.keys())
    report = {
        "parquet": "data/ohr-bench/official/OHR-Bench.parquet",
        "rows": int(len(frame)),
        "columns": [str(column) for column in frame.columns],
        "qaFields": keys,
        "questions": questions,
        "evidenceSource": dict(sources.most_common()),
        "answerForm": dict(forms.most_common()),
        "domain": dict(domains.most_common()),
        "qasV2Present": (PARQUET.parent / "qas_v2.json").exists(),
    }
    OUT.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(report, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
