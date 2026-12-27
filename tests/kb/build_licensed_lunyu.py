"""Package the public-domain Analects as an extractable Chinese PDF.

The text is Project Gutenberg eBook 23839, traditional Chinese. The kept body
starts at the first chapter heading and runs through the Gutenberg end marker.
"""

import hashlib
import re
import urllib.request
from pathlib import Path

from pypdf import PdfReader
from reportlab.lib.pagesizes import A4
from reportlab.lib.styles import ParagraphStyle
from reportlab.pdfbase import pdfmetrics
from reportlab.pdfbase.ttfonts import TTFont
from reportlab.platypus import Paragraph, SimpleDocTemplate, Spacer

SOURCE = "https://www.gutenberg.org/cache/epub/23839/pg23839.txt"
ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "data" / "kb" / "real" / "lunyu.pdf"
FONT = Path(r"C:\Windows\Fonts\simhei.ttf")
FIRST = "學而第一"
LAST = "堯曰第二十"
OPENING = "學而時習之"


def download():
    request = urllib.request.Request(
        SOURCE,
        headers={"User-Agent": "MutiDataAgent/kb (public-domain packaging)"},
    )
    with urllib.request.urlopen(request, timeout=60) as response:
        return response.read().decode("utf-8")


def analects_body(text):
    start = text.find("*** START OF THE PROJECT GUTENBERG EBOOK")
    end = text.find("*** END OF THE PROJECT GUTENBERG EBOOK")
    if start < 0 or end < 0 or end <= start:
        raise SystemExit("Gutenberg markers were not found")
    body = text[start:end].replace("\r\n", "\n")
    title_at = body.find(FIRST)
    if title_at < 0 or OPENING not in body or LAST not in body[title_at:]:
        raise SystemExit("downloaded text is not the Analects")
    return body[title_at:].strip()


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


def is_chapter(chunk):
    return re.fullmatch(r".{1,8}第[一二三四五六七八九十百]+", chunk) is not None


def main():
    body = paragraphs(analects_body(download()))
    pdfmetrics.registerFont(TTFont("SimHei", str(FONT)))
    OUT.parent.mkdir(parents=True, exist_ok=True)
    style = ParagraphStyle("body", fontName="SimHei", fontSize=11, leading=16)
    chapter = ParagraphStyle("chapter", fontName="SimHei", fontSize=13, leading=18)
    note = ParagraphStyle("note", fontName="SimHei", fontSize=9, leading=12)
    story = [
        Paragraph("论语", chapter),
        Spacer(1, 8),
        Paragraph(
            "原文在美国属于公有领域。繁体正文来自 Project Gutenberg eBook 23839，"
            "从「学而第一」收到 Gutenberg 结束标记，不含前面的制作说明。"
            "Source: https://www.gutenberg.org/ebooks/23839",
            note,
        ),
        Spacer(1, 12),
    ]
    for chunk in body:
        safe = chunk.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        story.append(Paragraph(safe, chapter if is_chapter(chunk) else style))
        story.append(Spacer(1, 8))
    SimpleDocTemplate(str(OUT), pagesize=A4, title="论语").build(story)
    data = OUT.read_bytes()
    pages = len(re.findall(rb"/Type\s*/Page(?!s)", data))
    extracted = "\n".join((page.extract_text() or "") for page in PdfReader(str(OUT)).pages)
    if OPENING not in extracted or LAST not in extracted:
        raise SystemExit("packaged PDF lost the Analects text")
    print(OUT)
    print(hashlib.sha256(data).hexdigest())
    print("bytes", len(data), "pages", pages)


if __name__ == "__main__":
    main()
