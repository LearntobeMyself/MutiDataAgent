"""Measure OCR character error rate on frozen short marker pages. Does not change unwarping."""

import json
import time
import urllib.request
from pathlib import Path
import sys
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

ROOT = Path(__file__).resolve().parents[2]
SPEC = Path(__file__).resolve().parent / "cer-samples.json"
RESULTS = Path(__file__).resolve().parent / "cer-results.json"
URL = "http://127.0.0.1:8000/documents/parse"


def levenshtein(left, right):
    if left == right:
        return 0
    if not left:
        return len(right)
    if not right:
        return len(left)
    previous = list(range(len(right) + 1))
    for i, a in enumerate(left, start=1):
        current = [i]
        for j, b in enumerate(right, start=1):
            insert = current[j - 1] + 1
            delete = previous[j] + 1
            replace = previous[j - 1] + (0 if a == b else 1)
            current.append(min(insert, delete, replace))
        previous = current
    return previous[-1]


def normalize(text):
    return " ".join((text or "").replace("\n", " ").split())


def parse_pdf(path):
    data = path.read_bytes()
    boundary = "----CerBoundary"
    filename = path.name
    body = (
        f"--{boundary}\r\n"
        f'Content-Disposition: form-data; name="file"; filename="{filename}"\r\n'
        "Content-Type: application/pdf\r\n\r\n"
    ).encode() + data + f"\r\n--{boundary}--\r\n".encode()
    request = urllib.request.Request(
        URL,
        data=body,
        method="POST",
        headers={"Content-Type": f"multipart/form-data; boundary={boundary}"},
    )
    started = time.perf_counter()
    with urllib.request.urlopen(request, timeout=180) as response:
        payload = json.loads(response.read().decode("utf-8"))
        status = response.status
    return status, payload, round((time.perf_counter() - started) * 1000)


def main():
    spec = json.loads(SPEC.read_text(encoding="utf-8"))
    rows = []
    for item in spec["samples"]:
        path = ROOT / item["file"]
        status, payload, elapsed = parse_pdf(path)
        pages = payload.get("pages") or []
        ocr_text = "\n".join(page.get("text") or "" for page in pages)
        gold = normalize(item["gold"])
        recognized = normalize(ocr_text)
        distance = levenshtein(gold, recognized)
        cer = 0.0 if not gold else distance / len(gold)
        token_found = gold in recognized
        rows.append({
            "id": item["id"],
            "file": item["file"],
            "kind": item["kind"],
            "gold": item["gold"],
            "ocrText": ocr_text,
            "distance": distance,
            "goldChars": len(gold),
            "cer": round(cer, 4),
            "tokenFound": token_found,
            "http": status,
            "elapsedMs": elapsed,
        })
        print(f"{item['id']} cer={cer:.4f} tokenFound={token_found} elapsedMs={elapsed}")
    mean_cer = sum(row["cer"] for row in rows) / len(rows)
    found = sum(1 for row in rows if row["tokenFound"])
    report = stamp({
        "endpoint": URL,
        "use_doc_unwarping": False,
        "lang": spec.get("lang"),
        "meanCer": round(mean_cer, 4),
        "tokenFound": f"{found}/{len(rows)}",
        "note": "Short synthetic markers, not a full-document OCR benchmark.",
        "samples": rows,
    }, spec)
    RESULTS.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"meanCer={mean_cer:.4f} tokenFound={found}/{len(rows)}")


if __name__ == "__main__":
    main()
