"""Draws the thirty icons: a chart with the office's number on its color."""
import sys
from pathlib import Path
from PIL import Image, ImageDraw, ImageFont
FONT = "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"
COLORS = "F7BD55 4FD0BD 7FB2FF FF9DBA C3E06A FFA36B C7A6FF E6E8F5 6FE07F FFE45C".split()
for n in range(1, 31):
    color = "#" + COLORS[(n - 1) % 10]
    k = 4
    im = Image.new("RGB", (192 * k, 192 * k), "#101418")
    d = ImageDraw.Draw(im)
    for i, h in enumerate((40, 66, 92)):
        x = 42 + i * 26
        d.rounded_rectangle([x * k, (138 - h) * k, (x + 18) * k, 138 * k], 6 * k, fill="#F2F5F7")
    d.ellipse([104 * k, 84 * k, 164 * k, 144 * k], fill=color, outline="#101418", width=6 * k)
    d.text((134 * k, 114 * k), str(n), font=ImageFont.truetype(FONT, (36 if n < 10 else 28) * k), fill="#14162A", anchor="mm")
    out = Path(f"app/src/office{n}/res/mipmap-xxxhdpi")
    out.mkdir(parents=True, exist_ok=True)
    im.resize((192, 192), Image.LANCZOS).save(out / "icon.png")
