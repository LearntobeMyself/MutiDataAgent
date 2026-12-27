"""Package one public-domain scanned page as an image-only PDF.

The page is the Bill of Rights 1689 as printed in Fairburn's Edition of Magna
Charta (London, circa 1799). Wikimedia Commons marks the scan public domain.
The PDF has no text layer, so ingest must read it by OCR.
"""

import hashlib
import tempfile
import urllib.request
from pathlib import Path

from PIL import Image
from pypdf import PdfReader

SOURCE = (
    "https://upload.wikimedia.org/wikipedia/commons/8/8a/"
    "Fairburn%27s_Edition_of_Magna_Charta_%281799%3F%2C_Bill_of_Rights%29.jpg"
)
ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "data" / "kb" / "real" / "bill-of-rights-1689-scan.pdf"
EXPECTED_SIZE = (2710, 4653)


def download(dest: Path):
    request = urllib.request.Request(
        SOURCE,
        headers={"User-Agent": "MutiDataAgent/kb (public-domain packaging)"},
    )
    with urllib.request.urlopen(request, timeout=120) as response:
        data = response.read()
    if not data.startswith(b"\xff\xd8\xff"):
        raise SystemExit("download is not a JPEG")
    dest.write_bytes(data)


def main():
    OUT.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory() as temp:
        image_path = Path(temp) / "page.jpg"
        download(image_path)
        image = Image.open(image_path)
        if image.size != EXPECTED_SIZE:
            raise SystemExit(f"unexpected scan size {image.size}")
        image = image.convert("RGB")
        image.save(OUT, "PDF", resolution=150.0)
    reader = PdfReader(str(OUT))
    if len(reader.pages) != 1:
        raise SystemExit("scan PDF should be one page")
    text = reader.pages[0].extract_text() or ""
    if len(text.strip()) >= 20:
        raise SystemExit("scan PDF unexpectedly has a text layer")
    data = OUT.read_bytes()
    print(OUT)
    print(hashlib.sha256(data).hexdigest())
    print("bytes", len(data))
    print("pages", len(reader.pages))


if __name__ == "__main__":
    main()
