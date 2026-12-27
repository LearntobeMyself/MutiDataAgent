"""Build 10, 100, and 500 page copies used only for timing."""

from pathlib import Path

from reportlab.lib.pagesizes import A4
from reportlab.pdfbase import pdfmetrics
from reportlab.pdfbase.ttfonts import TTFont
from reportlab.pdfgen import canvas

ROOT = Path(__file__).resolve().parent
FONT = Path(r"C:\Windows\Fonts\simhei.ttf")
SIZES = (10, 100, 500)
FONT_READY = False


def build(page_count):
    global FONT_READY
    if not FONT_READY:
        pdfmetrics.registerFont(TTFont("SimHei", str(FONT)))
        FONT_READY = True
    path = ROOT / f"scale-{page_count}.pdf"
    writer = canvas.Canvas(str(path), pagesize=A4)
    writer.setFont("SimHei", 14)
    for index in range(1, page_count + 1):
        marker = f"SCALE-{page_count}-{index:04d}"
        writer.drawString(64, 760, f"规模实验 {marker}。")
        writer.drawString(64, 728, "此页只用于耗时测量，不是知识库样本。")
        writer.drawString(64, 696, f"标记语是 {marker}。")
        writer.showPage()
        writer.setFont("SimHei", 14)
    writer.save()
    return path


def main():
    for size in SIZES:
        print(build(size))


if __name__ == "__main__":
    main()
