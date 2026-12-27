"""Draw the /api/ask order used by AskService.

Write-intent rejection happens before clarification. The model is not called on that path.
"""

from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

OUT = Path(__file__).resolve().parents[1] / "submission" / "assets" / "architecture"
FONT = Path(r"C:\Windows\Fonts\msyh.ttc")

# x, y, w, h
MAIN = [
    (40, 70, 860, 72, "1. Vue 调用 POST /api/ask", "问题、可选会话、原问题和数据库目录"),
    (40, 166, 860, 72, "2. 合并补充并做指代消解", "未知目录先拒绝；会话只在当前 Java 进程"),
    (40, 262, 860, 72, "3. 写意图检查", "ReadOnlyQuestionGuard，位于槽位检查之前"),
    (40, 358, 860, 72, "4. 槽位检查", "缺信息才澄清；连续两轮仍缺则停止"),
    (40, 454, 860, 72, "5. 模型选择 sql 或 rag", "最多 4 次；参数必须是自然语言"),
    (40, 550, 860, 72, "6. sql：链接、生成、SQL Guard、只读执行", "Chinook 为默认库；AdventureWorks 必须显式指定目录"),
    (40, 646, 860, 72, "7. rag：BGE、pgvector、证据门控", "阈值 0.4，Top-K 5；Python 只做解析和向量"),
    (40, 742, 860, 72, "8. 返回答案、来源和 Trace", "SQL、文档名、页码、章节和原文"),
]
BRANCH = [
    (940, 262, 420, 72, "命中则拒绝", "不澄清，不调用模型，不执行工具"),
    (940, 358, 420, 72, "缺槽位则追问", "不生成 SQL，不检索文档"),
]
LINES = [
    (470, 142, 470, 166),
    (470, 238, 470, 262),
    (470, 334, 470, 358),
    (470, 430, 470, 454),
    (470, 526, 470, 550),
    (470, 622, 470, 646),
    (470, 718, 470, 742),
    (900, 298, 940, 298),
    (900, 394, 940, 394),
]


def svg() -> str:
    def box(x, y, w, h, dashed=False):
        cls = "dash" if dashed else "box"
        return f'<rect class="{cls}" x="{x}" y="{y}" width="{w}" height="{h}" rx="6"/>'

    def text(value, x, y, kind):
        return f'<text class="{kind}" x="{x}" y="{y}" text-anchor="middle">{value}</text>'

    parts = [
        '<svg xmlns="http://www.w3.org/2000/svg" width="1400" height="860" viewBox="0 0 1400 860">',
        "<style>",
        'text { font-family: "Microsoft YaHei", SimHei, sans-serif; fill: #1a1a1a; }',
        ".box { fill: #f7f9fb; stroke: #1f4e79; stroke-width: 2; }",
        ".dash { fill: #fff; stroke: #666; stroke-width: 2; stroke-dasharray: 6 4; }",
        ".line { stroke: #1f4e79; stroke-width: 2; fill: none; }",
        ".title { font-size: 28px; font-weight: 700; }",
        ".label { font-size: 22px; font-weight: 700; }",
        ".sub { font-size: 16px; }",
        "</style>",
        '<rect width="1400" height="860" fill="#ffffff"/>',
        text("统一问题处理顺序", 700, 42, "title"),
    ]
    for x, y, w, h, title, sub in MAIN:
        parts.append(box(x, y, w, h))
        parts.append(text(title, x + w / 2, y + 30, "label"))
        parts.append(text(sub, x + w / 2, y + 54, "sub"))
    for x, y, w, h, title, sub in BRANCH:
        parts.append(box(x, y, w, h, dashed=True))
        parts.append(text(title, x + w / 2, y + 30, "label"))
        parts.append(text(sub, x + w / 2, y + 54, "sub"))
    for x1, y1, x2, y2 in LINES:
        parts.append(f'<line class="line" x1="{x1}" y1="{y1}" x2="{x2}" y2="{y2}"/>')
    parts.append("</svg>")
    return "\n".join(parts)


def png() -> None:
    image = Image.new("RGB", (1400, 860), "white")
    draw = ImageDraw.Draw(image)
    title_font = ImageFont.truetype(str(FONT), 28)
    label = ImageFont.truetype(str(FONT), 22)
    sub = ImageFont.truetype(str(FONT), 16)

    def center(value, font, x, w, y):
        width = draw.textlength(value, font=font)
        draw.text((x + (w - width) / 2, y), value, font=font, fill="#1a1a1a")

    title = "统一问题处理顺序"
    draw.text(((1400 - draw.textlength(title, font=title_font)) / 2, 12), title, font=title_font, fill="#1a1a1a")
    for x, y, w, h, heading, note in MAIN:
        draw.rounded_rectangle((x, y, x + w, y + h), radius=6, fill="#f7f9fb", outline="#1f4e79", width=2)
        center(heading, label, x, w, y + 12)
        center(note, sub, x, w, y + 42)
    for x, y, w, h, heading, note in BRANCH:
        draw.rounded_rectangle((x, y, x + w, y + h), radius=6, fill="#ffffff", outline="#666666", width=2)
        center(heading, label, x, w, y + 12)
        center(note, sub, x, w, y + 42)
    for x1, y1, x2, y2 in LINES:
        draw.line((x1, y1, x2, y2), fill="#1f4e79", width=2)
    image.save(OUT / "ask-sequence.png", "PNG")


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    (OUT / "ask-sequence.svg").write_text(svg(), encoding="utf-8")
    png()


if __name__ == "__main__":
    main()
