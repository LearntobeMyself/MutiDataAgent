"""Build a text PDF of notes that Chinook does not store."""

from pathlib import Path

from reportlab.lib.pagesizes import A4
from reportlab.pdfbase import pdfmetrics
from reportlab.pdfbase.ttfonts import TTFont
from reportlab.pdfgen import canvas

ROOT = Path(__file__).resolve().parent
PDF = ROOT / "chinook-notes.pdf"
CONFLICT = ROOT / "chinook-conflict.pdf"
FONT = Path(r"C:\Windows\Fonts\simhei.ttf")

PAGES = [
    "Iron Maiden 艺术家说明。Iron Maiden 的演奏特点是以双吉他和史诗旋律著称。本页不记载专辑数量。",
    "Richard Cunningham 客户说明。Richard Cunningham 汇总发票的方式是按自然年汇总。本页不记载发票金额。",
    "AC/DC 艺术家说明。AC/DC 的节奏吉他特点是以硬朗节奏吉他著称。本页不记载专辑数量。",
    "Rock 音乐类型说明。Rock 的典型配器是电吉他与鼓。本页不记载歌曲数量。",
    "MPEG audio file 媒体类型说明。MPEG audio file 属于有损压缩音频。本页不记载歌曲数量。",
]


def write_pdf(path, pages):
    pdfmetrics.registerFont(TTFont("SimHei", str(FONT)))
    writer = canvas.Canvas(str(path), pagesize=A4)
    for text in pages:
        writer.setFont("SimHei", 14)
        y = 760
        for sentence in text.split("。"):
            line = sentence.strip()
            if not line:
                continue
            writer.drawString(64, y, line + "。")
            y -= 32
        writer.showPage()
    writer.save()
    print(path)


def main():
    write_pdf(PDF, PAGES)
    write_pdf(CONFLICT, [
        "发行对照说明。文档记载的 AC/DC 专辑数量是 9。该数字只出现在这份对照说明中。本页不评价节奏吉他。",
    ])


if __name__ == "__main__":
    main()
