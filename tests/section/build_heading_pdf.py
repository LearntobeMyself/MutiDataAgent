"""Build a text PDF whose headings skip numbers and sit in the body."""

from pathlib import Path

from reportlab.lib.pagesizes import A4
from reportlab.pdfbase import pdfmetrics
from reportlab.pdfbase.ttfonts import TTFont
from reportlab.pdfgen import canvas

ROOT = Path(__file__).resolve().parent
PDF = ROOT / "heading-messy-manual.pdf"
FONT = Path(r"C:\Windows\Fonts\simhei.ttf")
LINES = [
    "库房备忘不是正式目录，标题编号不连续，也没有统一的字体标记。",
    "1 开箱 打开包装后先核对附件是否齐全。",
    "1.2 附件清单 附件包括电源线和滤网各一件。",
    "2.4 保养 每周用干布清洁滤网，不要水洗。",
    "4 存放 不用时放在干燥处并盖上防尘罩。",
    "4.3 防潮 梅雨季要放入干燥剂。",
    "6 搬运 搬运时保持直立，不可倒放。",
    "6.1 重量 单台毛重是640克。",
    "9 保修 保修期是18个月，不含人为损坏。",
]


def main():
    pdfmetrics.registerFont(TTFont("SimHei", str(FONT)))
    writer = canvas.Canvas(str(PDF), pagesize=A4)
    writer.setFont("SimHei", 14)
    y = 760
    for line in LINES:
        writer.drawString(64, y, line)
        y -= 28
    writer.save()
    print(PDF)


if __name__ == "__main__":
    main()
