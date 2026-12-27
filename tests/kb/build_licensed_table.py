"""Transcribe one public-domain census column into a multi-page table PDF.

The source is U.S. Census Bureau Table A-26 (Internet release September 13, 2002),
a work of the federal government. Only the total-population column is kept.
The script refuses to write the PDF unless the downloaded table still contains
the national total, the Vermont total, and the 1790 published Virginia total.
"""

import hashlib
import re
import tempfile
import urllib.request
from pathlib import Path

from pypdf import PdfReader
from reportlab.lib import colors
from reportlab.lib.pagesizes import A4
from reportlab.lib.styles import ParagraphStyle
from reportlab.pdfbase import pdfmetrics
from reportlab.pdfbase.ttfonts import TTFont
from reportlab.platypus import PageBreak, Paragraph, SimpleDocTemplate, Spacer, Table, TableStyle

SOURCE = "https://www2.census.gov/library/working-papers/2002/demo/pop-twps0056/tableA-26.pdf"
ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "data" / "kb" / "real" / "census-1790-table.pdf"
FONT = Path(r"C:\Windows\Fonts\arial.ttf")

REGIONS = [
    ("United States", "3,929,214"),
    ("Northeast", "1,968,040"),
    ("New England", "1,009,408"),
    ("Middle Atlantic", "958,632"),
    ("South", "1,961,174"),
    ("South Atlantic", "1,851,806"),
    ("East South Central", "109,368"),
]
NORTH = [
    ("Maine", "96,540"),
    ("New Hampshire", "141,885"),
    ("Vermont", "85,425"),
    ("Massachusetts", "378,787"),
    ("Rhode Island", "68,825"),
    ("Connecticut", "237,946"),
    ("New York", "340,120"),
    ("New Jersey", "184,139"),
    ("Pennsylvania", "434,373"),
]
SOUTH = [
    ("Delaware", "59,096"),
    ("Maryland", "319,728"),
    ("Virginia, present-day area", "691,737"),
    ("West Virginia", "55,873"),
    ("North Carolina", "393,751"),
    ("South Carolina", "249,073"),
    ("Georgia", "82,548"),
    ("Kentucky", "73,677"),
    ("Tennessee", "35,691"),
]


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


def require_source_totals(path: Path):
    text = PdfReader(str(path)).pages[0].extract_text() or ""
    folded = text.replace(",", " ")
    for token in ("3 929 214", "85 425", "747 610", "Table A-26", "U.S. Census Bureau"):
        if token not in folded and token not in text:
            raise SystemExit(f"source table is missing {token}")


def grid(title, rows):
    header = [title, "Total population"]
    body = [list(row) for row in rows]
    table = Table([header, *body], colWidths=[280, 140])
    table.setStyle(
        TableStyle(
            [
                ("FONTNAME", (0, 0), (-1, -1), "Arial"),
                ("FONTSIZE", (0, 0), (-1, 0), 11),
                ("FONTSIZE", (0, 1), (-1, -1), 10),
                ("BACKGROUND", (0, 0), (-1, 0), colors.Color(0.9, 0.9, 0.9)),
                ("GRID", (0, 0), (-1, -1), 0.4, colors.black),
                ("BOTTOMPADDING", (0, 0), (-1, -1), 6),
                ("TOPPADDING", (0, 0), (-1, -1), 4),
            ]
        )
    )
    return table


def main():
    with tempfile.TemporaryDirectory() as temp:
        source = Path(temp) / "table-a-26.pdf"
        download(source)
        require_source_totals(source)
    pdfmetrics.registerFont(TTFont("Arial", str(FONT)))
    title = ParagraphStyle("title", fontName="Arial", fontSize=16, leading=20)
    body = ParagraphStyle("body", fontName="Arial", fontSize=10, leading=14)
    OUT.parent.mkdir(parents=True, exist_ok=True)
    story = [
        Paragraph("1790 census total population", title),
        Spacer(1, 10),
        Paragraph(
            "Total-population column transcribed from U.S. Census Bureau Table A-26, "
            "Race for the United States, Regions, Divisions, and States: 1790. "
            "Internet release September 13, 2002. Source: "
            + SOURCE
            + ". This file is a U.S. government work. Only the total-population column "
            "is kept, split across pages. It is not a scan of the 1791 printed return.",
            body,
        ),
        Spacer(1, 12),
        grid("Area", REGIONS),
        PageBreak(),
        Paragraph("States: New England and Middle Atlantic", title),
        Spacer(1, 10),
        Paragraph("Vermont total population 85,425.", body),
        Spacer(1, 8),
        grid("State", NORTH),
        PageBreak(),
        Paragraph("States: South Atlantic and East South Central", title),
        Spacer(1, 10),
        grid("State", SOUTH),
        Spacer(1, 12),
        Paragraph(
            "As published in the 1790 census, Virginia was 747,610. "
            "That figure includes the present-day Virginia total of 691,737 "
            "and West Virginia, 55,873, formed from part of Virginia in 1863.",
            body,
        ),
    ]
    SimpleDocTemplate(str(OUT), pagesize=A4, title="1790 census total population").build(story)
    data = OUT.read_bytes()
    pages = len(re.findall(rb"/Type\s*/Page(?!s)", data))
    if pages < 2:
        raise SystemExit(f"table PDF has only {pages} page")
    extracted = "\n".join((page.extract_text() or "") for page in PdfReader(str(OUT)).pages)
    if "Vermont" not in extracted or "85,425" not in extracted:
        raise SystemExit("packaged table lost the Vermont total")
    print(OUT)
    print(hashlib.sha256(data).hexdigest())
    print("bytes", len(data), "pages", pages)


if __name__ == "__main__":
    main()
