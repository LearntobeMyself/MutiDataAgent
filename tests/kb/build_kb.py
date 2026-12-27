"""Build ten original, redistributable knowledge-base PDFs."""

from pathlib import Path

from PIL import Image, ImageDraw, ImageFont
from reportlab.lib import colors
from reportlab.lib.pagesizes import A4
from reportlab.lib.styles import ParagraphStyle
from reportlab.pdfbase import pdfmetrics
from reportlab.pdfbase.ttfonts import TTFont
from reportlab.pdfgen import canvas
from reportlab.platypus import Paragraph, SimpleDocTemplate, Spacer, Table, TableStyle

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "data" / "kb"
FONT = Path(r"C:\Windows\Fonts\simhei.ttf")


def text_pdf(name, pages):
    pdfmetrics.registerFont(TTFont("SimHei", str(FONT)))
    path = OUT / name
    writer = canvas.Canvas(str(path), pagesize=A4)
    writer.setFont("SimHei", 14)
    for lines in pages:
        y = 760
        for line in lines:
            writer.drawString(64, y, line)
            y -= 28
        writer.showPage()
        writer.setFont("SimHei", 14)
    writer.save()
    return path


def table_pdf():
    pdfmetrics.registerFont(TTFont("SimHei", str(FONT)))
    path = OUT / "kb-02-table-stock.pdf"
    style = ParagraphStyle("body", fontName="SimHei", fontSize=12, leading=18)
    rows = [
        ["物品", "数量", "台账标记"],
        ["冷藏箱", "14台", "KB02-STOCK-14"],
        ["干燥剂", "6盒", "本行不是冷藏箱台账"],
    ]
    table = Table(rows, colWidths=[140, 100, 180])
    table.setStyle(TableStyle([
        ("FONTNAME", (0, 0), (-1, -1), "SimHei"),
        ("FONTSIZE", (0, 0), (-1, -1), 12),
        ("GRID", (0, 0), (-1, -1), 0.5, colors.black),
        ("BACKGROUND", (0, 0), (-1, 0), colors.lightgrey),
    ]))
    doc = SimpleDocTemplate(str(path), pagesize=A4)
    doc.build([
        Paragraph("样本库库存表。下表只统计在库数量。", style),
        Spacer(1, 16),
        table,
        Spacer(1, 16),
        Paragraph("冷藏箱库存台账标记是KB02-STOCK-14。", style),
    ])
    return path


def scan_pdf():
    path = OUT / "kb-03-scan-notice.pdf"
    image = Image.new("RGB", (1600, 360), "white")
    draw = ImageDraw.Draw(image)
    font = ImageFont.truetype(r"C:\Windows\Fonts\arial.ttf", 42)
    draw.text((40, 140), "The north gate spare key code is KB03-GATE-4418.", fill="black", font=font)
    image.save(path, "PDF", resolution=150)
    return path


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    made = [
        text_pdf("kb-01-text-visitor.pdf", [
            ["样本库访客须知。进入前要换鞋，并在前台领取临时卡。", "本页不写登记册编号。"],
            ["接待室在二楼西侧。", "访客登记册编号是KB01-VISITOR-7301。"],
        ]),
        table_pdf(),
        scan_pdf(),
        text_pdf("kb-04-heading-long.pdf", [
            ["库房备忘标题编号不连续，也没有统一的字体标记。", "1 开箱 样本库开箱只核对电源。", "3 验收 本页不写防潮剂更换标记。"],
            ["4 存放 样本库存放在阴凉柜。", "4.3 标签 柜门标签每月核对一次。"],
            ["6 搬运 搬运时保持直立，不可倒放。", "6.1 防潮 样本库防潮剂更换标记是KB04-DRY-21。"],
            ["9 保修 保修说明不含防潮剂更换标记。本页只写保修范围。"],
        ]),
        text_pdf("kb-05-text-safety.pdf", [
            ["样本库安全说明。通道保持畅通。", "急救箱位置标记是KB05-AID-东墙。"],
        ]),
        text_pdf("kb-06-text-calendar.pdf", [
            ["样本库开放日历。工作日白天可以预约进入。", "本页不写停机窗口。"],
            ["夜间不做常规接待。", "停机窗口标记是KB06-WINDOW-周五22点。"],
        ]),
        text_pdf("kb-07-text-vendor.pdf", [
            ["样本库供应商说明。送货前要预约。", "供应商回访标记是KB07-VENDOR-青禾。"],
        ]),
        text_pdf("kb-08-text-facility.pdf", [
            ["样本库门禁说明。卡片丢失要立刻停用。", "门禁失效标记是KB08-DOOR-午休。"],
            ["备用卡片放在接待室。", "本页不写门禁失效标记。"],
        ]),
        text_pdf("kb-09-text-faq.pdf", [
            ["样本库常见问题。借出样本需要登记。", "复核规则标记是KB09-FAQ-双人复核。"],
        ]),
        text_pdf("kb-10-text-shipping.pdf", [
            ["样本库发运说明。包装前核对目的地。", "发运温控标记是KB10-SHIP-2到8度。"],
        ]),
    ]
    for path in made:
        print(path.name)


if __name__ == "__main__":
    main()
