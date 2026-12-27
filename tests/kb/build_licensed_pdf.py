"""Package one public-domain short story as an extractable PDF.

The story text is O. Henry, The Gift of the Magi, Project Gutenberg eBook 7256.
Only the body between the Gutenberg start and end markers is kept.
"""

import hashlib
import re
import urllib.request
from pathlib import Path

from reportlab.lib.pagesizes import A4
from reportlab.lib.styles import ParagraphStyle
from reportlab.pdfbase import pdfmetrics
from reportlab.pdfbase.ttfonts import TTFont
from reportlab.platypus import Paragraph, SimpleDocTemplate, Spacer

SOURCE = "https://www.gutenberg.org/cache/epub/7256/pg7256.txt"
ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "data" / "kb" / "real" / "gift-of-the-magi.pdf"
FONT = Path(r"C:\Windows\Fonts\arial.ttf")


def download():
    request = urllib.request.Request(
        SOURCE,
        headers={"User-Agent": "MutiDataAgent/kb (public-domain packaging)"},
    )
    with urllib.request.urlopen(request, timeout=60) as response:
        return response.read().decode("utf-8")


def story_body(text):
    start = text.find("*** START OF THE PROJECT GUTENBERG EBOOK")
    end = text.find("*** END OF THE PROJECT GUTENBERG EBOOK")
    if start < 0 or end < 0 or end <= start:
        raise SystemExit("Gutenberg markers were not found")
    body = text[start:end]
    body = body.split("\n", 1)[1]
    if "One dollar and eighty-seven cents." not in body:
        raise SystemExit("downloaded text is not The Gift of the Magi")
    return body.replace("\r\n", "\n").strip()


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
    pdfmetrics.registerFont(TTFont("Arial", str(FONT)))
    OUT.parent.mkdir(parents=True, exist_ok=True)
    style = ParagraphStyle("body", fontName="Arial", fontSize=11, leading=15)
    title = ParagraphStyle("title", fontName="Arial", fontSize=16, leading=20)
    note = ParagraphStyle("note", fontName="Arial", fontSize=9, leading=12)
    story = [
        Paragraph("The Gift of the Magi", title),
        Spacer(1, 8),
        Paragraph("O. Henry", style),
        Spacer(1, 8),
        Paragraph(
            "Public domain in the United States. Story text from Project Gutenberg eBook 7256. "
            "Source: https://www.gutenberg.org/ebooks/7256",
            note,
        ),
        Spacer(1, 14),
    ]
    for chunk in paragraphs(body):
        safe = (
            chunk.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
        )
        story.append(Paragraph(safe, style))
        story.append(Spacer(1, 8))
    SimpleDocTemplate(str(OUT), pagesize=A4, title="The Gift of the Magi").build(story)
    data = OUT.read_bytes()
    pages = len(re.findall(rb"/Type\s*/Page(?!s)", data))
    print(OUT)
    print(hashlib.sha256(data).hexdigest())
    print("bytes", len(data), "pages", pages)


if __name__ == "__main__":
    main()
