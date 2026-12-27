"""Show the shape of one official noise field. Does not upload."""

from pathlib import Path

import pandas as pd

PARQUET = Path(__file__).resolve().parents[2] / "data" / "ohr-bench" / "official" / "OHR-Bench.parquet"


def describe(value):
    if value is None or (isinstance(value, float) and value != value):
        return {"type": "empty"}
    if isinstance(value, str):
        return {"type": "str", "chars": len(value), "head": value[:180]}
    if isinstance(value, dict):
        return {"type": "dict", "keys": sorted(value.keys())[:20]}
    return {"type": type(value).__name__, "repr": repr(value)[:180]}


def main():
    frame = pd.read_parquet(PARQUET)
    row = frame.iloc[0]
    print("page", row.doc_name, int(row.page_idx))
    for name in [
        "formatting_noise_mild",
        "formatting_noise_moderate",
        "formatting_noise_severe",
        "semantic_noise_mild",
        "semantic_noise_moderate",
        "semantic_noise_severe",
    ]:
        print(name, describe(row[name]))


if __name__ == "__main__":
    main()
