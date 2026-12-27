"""Count evidence sources in the local v2 parquet. Does not upload."""

import json
from collections import Counter
from pathlib import Path

import pandas as pd

PARQUET = Path(__file__).resolve().parents[2] / "data" / "ohr-bench" / "official" / "OHR-Bench_v2.parquet"
OUT = Path(__file__).resolve().parent / "source-census-v2.json"


def main():
    frame = pd.read_parquet(PARQUET)
    print("columns", list(frame.columns), "rows", len(frame))
    sources = Counter()
    questions = 0
    sample_keys = []
    if "qas" in frame.columns:
        for _, row in frame.iterrows():
            qas = row.qas
            if qas is None:
                continue
            if not sample_keys:
                sample_keys = sorted(qas.keys())
            ids = list(qas["ID"])
            for index in range(len(ids)):
                questions += 1
                sources[str(qas["evidence_source"][index])] += 1
    elif "evidence_source" in frame.columns:
        questions = len(frame)
        sources.update(str(value) for value in frame["evidence_source"])
        sample_keys = list(frame.columns)
    report = {
        "parquet": "data/ohr-bench/official/OHR-Bench_v2.parquet",
        "rows": int(len(frame)),
        "columns": [str(column) for column in frame.columns],
        "qaFields": sample_keys,
        "questions": questions,
        "evidenceSource": dict(sources.most_common()),
    }
    OUT.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(report, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
