"""Render Li Bai's public-domain poem Jing Ye Si as a PNG for OCR ingest."""

import hashlib
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "data" / "kb" / "real" / "jing-ye-si.png"
FONT = Path(r"C:\Windows\Fonts\simhei.ttf")
LINES = [
    "静夜思",
    "李白",
    "床前明月光，疑是地上霜。",
    "举头望明月，低头思故乡。",
    "唐李白《静夜思》。作品属公有领域。",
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
    image.save(OUT, format="PNG")
    data = OUT.read_bytes()
    print(OUT)
    print(hashlib.sha256(data).hexdigest())
    print("bytes", len(data))


if __name__ == "__main__":
    main()
