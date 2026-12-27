import collections
import json
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / "data" / "ohr-bench" / "official" / "qas_v2.json"
PDFS = ROOT / "data" / "ohr-bench" / "official" / "pdfs.zip"
rows = json.loads(SOURCE.read_text(encoding="utf-8"))
print("records", len(rows), "keys", sorted(rows[0]))
sources = collections.Counter(row.get("evidence_source") for row in rows)
print("sources", dict(sources))
with zipfile.ZipFile(PDFS) as archive:
    names = set(archive.namelist())
available = collections.Counter()
for row in rows:
    if row["doc_name"] + ".pdf" in names:
        available[row.get("evidence_source")] += 1
print("pages in pdfs.zip", dict(available))
