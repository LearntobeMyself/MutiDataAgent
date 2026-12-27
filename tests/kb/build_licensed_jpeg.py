"""Render Meng Haoran's public-domain poem Chun Xiao as a JPEG for OCR ingest."""

import hashlib
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "data" / "kb" / "real" / "chun-xiao.jpg"
FONT = Path(r"C:\Windows\Fonts\simhei.ttf")
LINES = [
    "春晓",
    "孟浩然",
    "春眠不觉晓，处处闻啼鸟。",
    "夜来风雨声，花落知多少。",
    "唐孟浩然《春晓》。作品属公有领域。",
]


def main():
    image = Image.new("RGB", (1400, 900), "white")
    draw = ImageDraw.Draw(image)
    title = ImageFont.truetype(str(FONT), 72)
    body = ImageFont.truetype(str(FONT), 48)
    note = ImageFont.truetype(str(FONT), 28)
    fonts = [title, body, body, body, note]
    y = 120
    for line, font in zip(LINES, fonts):
        draw.text((80, y), line, fill="black", font=font)
        y += 110 if font is not note else 80
    OUT.parent.mkdir(parents=True, exist_ok=True)
    image.save(OUT, format="JPEG", quality=95)
    data = OUT.read_bytes()
    print(OUT)
    print(hashlib.sha256(data).hexdigest())
    print("bytes", len(data))


if __name__ == "__main__":
    main()
