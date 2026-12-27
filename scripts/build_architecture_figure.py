"""Draw the contest architecture figure as SVG and PNG.

The boxes match the running split: Vue, Java, Python, MySQL, PostgreSQL, Redis health only.
"""

from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

OUT = Path(__file__).resolve().parents[1] / "submission" / "assets" / "architecture"
FONT = Path(r"C:\Windows\Fonts\msyh.ttc")

# x, y, w, h
BOXES = {
    "user": (560, 70, 280, 64),
    "vue": (430, 170, 540, 88),
    "java": (80, 300, 1000, 140),
    "redis": (1120, 320, 220, 100),
    "python": (90, 560, 230, 120),
    "mysql": (340, 560, 230, 120),
    "pg": (590, 560, 230, 120),
    "llm": (840, 560, 230, 120),
}
LINES = [
    (700, 134, 700, 170),
    (700, 258, 700, 300),
    (1080, 370, 1120, 370),
    (205, 440, 205, 560),
    (455, 440, 455, 560),
    (705, 440, 705, 560),
    (955, 440, 955, 560),
]


def svg() -> str:
    def rect(name, dashed=False):
        x, y, w, h = BOXES[name]
        cls = "dash" if dashed else "box"
        return f'<rect class="{cls}" x="{x}" y="{y}" width="{w}" height="{h}" rx="6"/>'

    def text(value, x, y, kind):
        return f'<text class="{kind}" x="{x}" y="{y}" text-anchor="middle">{value}</text>'

    lines = "\n".join(
        f'<line class="line" x1="{x1}" y1="{y1}" x2="{x2}" y2="{y2}"/>' for x1, y1, x2, y2 in LINES
    )
    return f"""<svg xmlns="http://www.w3.org/2000/svg" width="1400" height="720" viewBox="0 0 1400 720">
<style>
text {{ font-family: "Microsoft YaHei", SimHei, sans-serif; fill: #1a1a1a; }}
.box {{ fill: #f7f9fb; stroke: #1f4e79; stroke-width: 2; }}
.dash {{ fill: #fff; stroke: #666; stroke-width: 2; stroke-dasharray: 6 4; }}
.line {{ stroke: #1f4e79; stroke-width: 2; fill: none; }}
.title {{ font-size: 28px; font-weight: 700; }}
.label {{ font-size: 22px; font-weight: 700; }}
.small {{ font-size: 18px; font-weight: 700; }}
.sub {{ font-size: 16px; }}
</style>
<rect width="1400" height="720" fill="#ffffff"/>
{text("系统总体架构", 700, 40, "title")}
{rect("user")}
{text("用户问题", 700, 110, "label")}
{rect("vue")}
{text("Vue 前端 · 5173", 700, 206, "label")}
{text("一条提问入口，展示答案、SQL、页码和原文", 700, 236, "sub")}
{rect("java")}
{text("Java / Spring Boot · 8080", 580, 348, "label")}
{text("/api/ask · 工具编排 · Schema Linking · NL2SQL · RAG 编排", 580, 382, "sub")}
{text("Trace · SQL Guard · 写意图在澄清之前拒绝", 580, 410, "sub")}
{rect("redis", dashed=True)}
{text("Redis", 1230, 362, "label")}
{text("只做健康检查", 1230, 392, "sub")}
{rect("python")}
{text("Python / FastAPI · 8000", 205, 604, "small")}
{text("解析 · OCR · BGE", 205, 634, "sub")}
{text("不做第二套 Agent", 205, 658, "sub")}
{rect("mysql")}
{text("MySQL", 455, 604, "label")}
{text("Chinook 演示库", 455, 634, "sub")}
{text("只读账号执行", 455, 658, "sub")}
{rect("pg")}
{text("PostgreSQL", 705, 604, "label")}
{text("AdventureWorks", 705, 634, "sub")}
{text("pgvector 文档向量", 705, 658, "sub")}
{rect("llm")}
{text("大语言模型", 955, 604, "label")}
{text("工具选择 · SQL 生成", 955, 634, "sub")}
{text("只依据工具结果作答", 955, 658, "sub")}
{lines}
</svg>
"""


def png() -> None:
    image = Image.new("RGB", (1400, 720), "white")
    draw = ImageDraw.Draw(image)
    title = ImageFont.truetype(str(FONT), 28)
    label = ImageFont.truetype(str(FONT), 22)
    small = ImageFont.truetype(str(FONT), 18)
    sub = ImageFont.truetype(str(FONT), 16)

    def center(value, font, box, y):
        x, _, w, _ = box
        width = draw.textlength(value, font=font)
        draw.text((x + (w - width) / 2, y), value, font=font, fill="#1a1a1a")

    def draw_box(name, dashed=False):
        x, y, w, h = BOXES[name]
        outline = "#666666" if dashed else "#1f4e79"
        fill = "#ffffff" if dashed else "#f7f9fb"
        draw.rounded_rectangle((x, y, x + w, y + h), radius=6, fill=fill, outline=outline, width=2)

    title_width = draw.textlength("系统总体架构", font=title)
    draw.text(((1400 - title_width) / 2, 12), "系统总体架构", font=title, fill="#1a1a1a")
    for name in BOXES:
        draw_box(name, dashed=name == "redis")
    center("用户问题", label, BOXES["user"], 88)
    center("Vue 前端 · 5173", label, BOXES["vue"], 190)
    center("一条提问入口，展示答案、SQL、页码和原文", sub, BOXES["vue"], 222)
    center("Java / Spring Boot · 8080", label, BOXES["java"], 322)
    center("/api/ask · 工具编排 · Schema Linking · NL2SQL · RAG 编排", sub, BOXES["java"], 358)
    center("Trace · SQL Guard · 写意图在澄清之前拒绝", sub, BOXES["java"], 388)
    center("Redis", label, BOXES["redis"], 342)
    center("只做健康检查", sub, BOXES["redis"], 376)
    center("Python / FastAPI · 8000", small, BOXES["python"], 584)
    center("解析 · OCR · BGE", sub, BOXES["python"], 616)
    center("不做第二套 Agent", sub, BOXES["python"], 642)
    center("MySQL", label, BOXES["mysql"], 582)
    center("Chinook 演示库", sub, BOXES["mysql"], 616)
    center("只读账号执行", sub, BOXES["mysql"], 642)
    center("PostgreSQL", label, BOXES["pg"], 582)
    center("AdventureWorks", sub, BOXES["pg"], 616)
    center("pgvector 文档向量", sub, BOXES["pg"], 642)
    center("大语言模型", label, BOXES["llm"], 582)
    center("工具选择 · SQL 生成", sub, BOXES["llm"], 616)
    center("只依据工具结果作答", sub, BOXES["llm"], 642)
    for x1, y1, x2, y2 in LINES:
        draw.line((x1, y1, x2, y2), fill="#1f4e79", width=2)
    image.save(OUT / "system-overview.png", "PNG")


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    (OUT / "system-overview.svg").write_text(svg(), encoding="utf-8")
    png()


if __name__ == "__main__":
    main()
