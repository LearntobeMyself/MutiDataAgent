"""Save one public-domain Gettysburg Address pamphlet scan.

The file is the Internet Archive pamphlet reproduced on Wikimedia Commons.
It is copied unchanged. The script checks that the scan still has four pages
and that the noisy text layer still contains the opening sentence.
"""

import hashlib
import urllib.request
from pathlib import Path

from pypdf import PdfReader

SOURCE = (
    "https://upload.wikimedia.org/wikipedia/commons/7/7b/"
    "The_Gettysburg_Address_of_Abraham_Lincoln_-_November_19%2C_1863_"
    "%28IA_gettysburgaddres4299linc%29.pdf"
)
ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "data" / "kb" / "real" / "gettysburg-address-scan.pdf"


def download(dest: Path):
    request = urllib.request.Request(
        SOURCE,
        headers={"User-Agent": "MutiDataAgent/kb (public-domain packaging)"},
    )
    with urllib.request.urlopen(request, timeout=120) as response:
        data = response.read()
    if not data.startswith(b"%PDF"):
        raise SystemExit("download is not a PDF")
    dest.write_bytes(data)


def main():
    OUT.parent.mkdir(parents=True, exist_ok=True)
    download(OUT)
    reader = PdfReader(str(OUT))
    if len(reader.pages) != 4:
        raise SystemExit(f"expected 4 pages, got {len(reader.pages)}")
    text = "\n".join((page.extract_text() or "") for page in reader.pages)
    if "Four score and seven years ago" not in text:
        raise SystemExit("scan text layer lost the opening sentence")
    if "GETTYSBURG" not in text.upper():
        raise SystemExit("scan text layer is not the Gettysburg pamphlet")
    data = OUT.read_bytes()
    print(OUT)
    print(hashlib.sha256(data).hexdigest())
    print("bytes", len(data), "pages", len(reader.pages))


if __name__ == "__main__":
    main()
