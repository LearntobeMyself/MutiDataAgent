"""Package the original United States Constitution as an extractable PDF.

The text is Project Gutenberg eBook 5. Gutenberg states that this file does
not include the amendments. Only the constitution body is kept, from the
1787 title through the closing signatures.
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

SOURCE = "https://www.gutenberg.org/cache/epub/5/pg5.txt"
ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "data" / "kb" / "real" / "us-constitution.pdf"
FONT = Path(r"C:\Windows\Fonts\arial.ttf")
TITLE = "THE CONSTITUTION OF THE UNITED STATES OF AMERICA, 1787"


def download():
    request = urllib.request.Request(
        SOURCE,
        headers={"User-Agent": "MutiDataAgent/kb (public-domain packaging)"},
    )
    with urllib.request.urlopen(request, timeout=60) as response:
        return response.read().decode("utf-8")


def constitution_body(text):
    start = text.find("*** START OF THE PROJECT GUTENBERG EBOOK")
    end = text.find("*** END OF THE PROJECT GUTENBERG EBOOK")
    if start < 0 or end < 0 or end <= start:
        raise SystemExit("Gutenberg markers were not found")
    body = text[start:end]
    title_at = body.find(TITLE)
    if title_at < 0:
        raise SystemExit("downloaded text is not the United States Constitution")
    body = body[title_at:]
    if "We the people of the United States" not in body or "four Years" not in body:
        raise SystemExit("constitution body failed the title check")
    if "ARTICLE SEVEN" not in body:
        raise SystemExit("constitution body does not reach Article Seven")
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


def is_article(chunk):
    return re.fullmatch(r"Article \d+|ARTICLE [A-Z]+", chunk) is not None


def main():
    body = paragraphs(constitution_body(download()))
    pdfmetrics.registerFont(TTFont("Arial", str(FONT)))
    OUT.parent.mkdir(parents=True, exist_ok=True)
    style = ParagraphStyle("body", fontName="Arial", fontSize=11, leading=15)
    title = ParagraphStyle("title", fontName="Arial", fontSize=14, leading=18)
    article = ParagraphStyle("article", fontName="Arial", fontSize=13, leading=16)
    note = ParagraphStyle("note", fontName="Arial", fontSize=9, leading=12)
    story = [
        Paragraph("The United States Constitution", title),
        Spacer(1, 8),
        Paragraph(
            "Public domain in the United States. Original articles only, from Project Gutenberg "
            "eBook 5. This file does not include the amendments. "
            "Source: https://www.gutenberg.org/ebooks/5",
            note,
        ),
        Spacer(1, 12),
    ]
    for chunk in body:
        safe = chunk.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        chosen = article if is_article(chunk) else style
        story.append(Paragraph(safe, chosen))
        story.append(Spacer(1, 8))
    SimpleDocTemplate(str(OUT), pagesize=A4, title="The United States Constitution").build(story)
    data = OUT.read_bytes()
    pages = len(re.findall(rb"/Type\s*/Page(?!s)", data))
    print(OUT)
    print(hashlib.sha256(data).hexdigest())
    print("bytes", len(data), "pages", pages)


if __name__ == "__main__":
    main()
