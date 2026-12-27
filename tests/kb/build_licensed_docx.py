"""Package The Tell-Tale Heart as a DOCX from a public-domain Gutenberg volume.

Source is Project Gutenberg eBook 2148, The Works of Edgar Allan Poe, Volume 2.
Only the story body is kept, from its heading through the line before Berenice.
"""

import hashlib
import urllib.request
from pathlib import Path

from docx import Document
from docx.shared import Pt

SOURCE = "https://www.gutenberg.org/cache/epub/2148/pg2148.txt"
ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "data" / "kb" / "real" / "tell-tale-heart.docx"


def download():
    request = urllib.request.Request(
        SOURCE,
        headers={"User-Agent": "MutiDataAgent/kb (public-domain packaging)"},
    )
    with urllib.request.urlopen(request, timeout=90) as response:
        return response.read().decode("utf-8")


def story_body(text):
    marker = "TELL-TALE HEART."
    start = text.upper().rfind(marker)
    if start < 0:
        raise SystemExit("story heading was not found")
    rest = text[start + len(marker):]
    end = rest.upper().find("\nBERENICE")
    if end < 0:
        raise SystemExit("following story heading was not found")
    body = rest[:end].replace("\r\n", "\n").strip()
    if "dreadfully nervous" not in body:
        raise SystemExit("downloaded text is not The Tell-Tale Heart")
    return body


def paragraphs(body):
    chunks = []
    current = []
    for line in body.split("\n"):
        if line.strip() == "":
            if current:
                chunks.append(" ".join(part.strip() for part in current))
                current = []
            continue
        current.append(line)
    if current:
        chunks.append(" ".join(part.strip() for part in current))
    return [chunk for chunk in chunks if chunk]


def main():
    body = story_body(download())
    document = Document()
    title = document.add_paragraph("The Tell-Tale Heart")
    title.runs[0].bold = True
    title.runs[0].font.size = Pt(16)
    document.add_paragraph("Edgar Allan Poe")
    document.add_paragraph(
        "Public domain in the United States. Story text from Project Gutenberg eBook 2148, "
        "The Works of Edgar Allan Poe, Volume 2. Source: https://www.gutenberg.org/ebooks/2148"
    )
    for chunk in paragraphs(body):
        document.add_paragraph(chunk)
    OUT.parent.mkdir(parents=True, exist_ok=True)
    document.save(OUT)
    data = OUT.read_bytes()
    print(OUT)
    print(hashlib.sha256(data).hexdigest())
    print("bytes", len(data), "paragraphs", len(paragraphs(body)))


if __name__ == "__main__":
    main()
