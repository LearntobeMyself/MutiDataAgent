"""Render image-only scan pages for the OCR sample set. No text layer."""

from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter, ImageFont

OUT = Path(__file__).resolve().parent / "pages"
SIMHEI = r"C:\Windows\Fonts\simhei.ttf"
MSJH = r"C:\Windows\Fonts\msjh.ttc"


def render(lines, font, blur=0):
    image = Image.new("RGB", (1240, 1754), "white")
    draw = ImageDraw.Draw(image)
    y = 200
    for line in lines:
        draw.text((100, y), line, font=font, fill="black")
        y += 90
    if blur:
        image = image.filter(ImageFilter.GaussianBlur(radius=blur))
    return image


def save(image, name):
    path = OUT / name
    image.save(path, "PDF", resolution=150.0)
    print(path.name, path.stat().st_size)


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    song = ImageFont.truetype(SIMHEI, 52)
    traditional = ImageFont.truetype(MSJH, 52, index=0)
    save(render([
        "北库备用钥匙的位置是抽屉甲。",
        "南库闭馆的时间是二十一点。",
        "东门访客的上限是六人。",
        "西门停车位的编号是丁十二。",
        "中厅失物的招领处是一楼。",
    ], song), "zh-upright-scan.pdf")
    save(render(["繁體樣本。圖書館在三樓。"], traditional), "zh-traditional.pdf")
    save(render(["常见错字。己经签收未件。"], song), "zh-typo.pdf")
    marker = ["低清晰度样本。模糊钥匙丙三。"]
    save(render(marker, song, blur=3), "zh-blur-light.pdf")
    save(render(["低清晰度失败边界。模糊钥匙丁四。"], song, blur=36), "zh-blur-heavy.pdf")


if __name__ == "__main__":
    main()
