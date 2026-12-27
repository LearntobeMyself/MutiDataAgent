"""Package the Declaration of Independence as a DOCX.

The text is Project Gutenberg eBook 1. Only the declaration is kept, from
the July 4, 1776 heading through the closing pledge.
"""

import hashlib
import urllib.request
from pathlib import Path

from docx import Document
from docx.shared import Pt

SOURCE = "https://www.gutenberg.org/cache/epub/1/pg1.txt"
ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "data" / "kb" / "real" / "declaration-of-independence.docx"
HEADING = "IN CONGRESS, July 4, 1776"


def download():
    request = urllib.request.Request(
        SOURCE,
        headers={"User-Agent": "MutiDataAgent/kb (public-domain packaging)"},
    )
    with urllib.request.urlopen(request, timeout=60) as response:
        return response.read().decode("utf-8")


def declaration_body(text):
    start = text.find("*** START OF THE PROJECT GUTENBERG EBOOK")
    end = text.find("*** END OF THE PROJECT GUTENBERG EBOOK")
    if start < 0 or end < 0 or end <= start:
        raise SystemExit("Gutenberg markers were not found")
    body = text[start:end].replace("\r\n", "\n")
    title_at = body.find(HEADING)
    if title_at < 0:
        raise SystemExit("downloaded text is not the Declaration of Independence")
    body = body[title_at:].strip()
    folded = " ".join(body.split())
    if "pursuit of Happiness" not in folded or "sacred Honor" not in folded:
        raise SystemExit("declaration body failed the title check")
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
    body = paragraphs(declaration_body(download()))
    document = Document()
    title = document.add_paragraph("The Declaration of Independence")
    title.runs[0].bold = True
    title.runs[0].font.size = Pt(16)
    document.add_paragraph(
        "Public domain in the United States. Text from Project Gutenberg eBook 1, "
        "from the July 4, 1776 heading through the closing pledge. "
        "Source: https://www.gutenberg.org/ebooks/1"
    )
    for chunk in body:
        document.add_paragraph(chunk)
    OUT.parent.mkdir(parents=True, exist_ok=True)
    document.save(OUT)
    read_back = "\n".join(paragraph.text for paragraph in Document(str(OUT)).paragraphs)
    if "pursuit of Happiness" not in read_back or "July 4, 1776" not in read_back:
        raise SystemExit("saved DOCX lost the Declaration text")
    data = OUT.read_bytes()
    print(OUT)
    print(hashlib.sha256(data).hexdigest())
    print("bytes", len(data), "paragraphs", len(body))


if __name__ == "__main__":
    main()
