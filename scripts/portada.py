"""Dibuja docs/portada.png con el mismo sombreado que el anillo de la app (ui/Ring.kt).

    python3 scripts/portada.py captura1.png captura2.png captura3.png
"""
import pathlib
import sys

import numpy as np
from PIL import Image, ImageDraw, ImageFilter, ImageFont

ROOT = pathlib.Path(__file__).resolve().parent.parent
W, H = 2400, 1000


def rgb(h):
    return np.array([int(h[i:i + 2], 16) for i in (0, 2, 4)], np.float32) / 255


def step(a, b, x):
    t = np.clip((x - a) / (b - a), 0, 1)
    return t * t * (3 - 2 * t)


def sky():
    y, x = np.mgrid[0:H // 4, 0:W // 4].astype(np.float32) * 4
    img = rgb("FFE6EE") + (rgb("FFC4D8") - rgb("FFE6EE")) * (y / H)[..., None]
    for cx, cy, r, c in ((2150, 60, 1050, "FF86B0"), (150, 900, 900, "FFB39E"), (1350, 1080, 800, "E59BEF")):
        a = 0.72 * np.clip(1 - np.hypot(x - cx, y - cy) / r, 0, 1) ** 1.5
        img += (rgb(c) - img) * a[..., None]
    return Image.fromarray((img * 255).astype(np.uint8)).resize((W, H), Image.BICUBIC)


def ring(size, r, th, gap=0.72):
    y, x = np.mgrid[0:size, 0:size].astype(np.float32) + 0.5 - size / 2
    ap = np.pi - gap
    ax, ay = np.abs(y), -x
    s, c = np.sin(ap), np.cos(ap)
    d = np.where(c * ax > s * ay, np.hypot(ax - s * r, ay - c * r), np.abs(np.hypot(ax, ay) - r)) - th
    gy, gx = np.gradient(d)
    k = np.clip(-d / th, 0, 1)
    h = np.sqrt(np.maximum(1 - (1 - k) ** 2, 0))
    n = np.stack([gx * (1 - k), gy * (1 - k), h + 1e-3], -1)
    n /= np.linalg.norm(n, axis=-1, keepdims=True)

    def dot(*v):
        v = np.array(v, np.float32)
        return n @ (v / np.linalg.norm(v))

    lit = dot(-0.45, -0.75, 0.6) * 0.5 + 0.5
    mid, high = rgb("FF86B0"), rgb("FFF4F8")
    low = mid + (rgb("C71F63") - mid) * 0.55
    col = low + (mid - low) * step(0.1, 0.62, lit)[..., None]
    col += (high - col) * 0.75 * step(0.66, 1, lit)[..., None]
    col += high * 0.45 * np.maximum(dot(0.5, 0.8, 0.4), 0)[..., None] ** 7
    col += np.maximum(dot(-0.38, -0.6, 0.85), 0)[..., None] ** 60
    a = np.clip(0.5 - d, 0, 1)[..., None]
    return Image.fromarray((np.concatenate([np.clip(col, 0, 1), a], -1) * 255).astype(np.uint8), "RGBA")


def font(name, size, weight):
    f = ImageFont.truetype(str(ROOT / f"app/src/main/res/font/{name}.ttf"), size)
    f.set_variation_by_axes([weight])
    return f


def phone(path, height):
    shot = Image.open(path).convert("RGB")
    w = round(shot.width * height / shot.height)
    shot = shot.resize((w, height), Image.LANCZOS)
    big = Image.new("L", (w * 2, height * 2))
    ImageDraw.Draw(big).rounded_rectangle((0, 0, w * 2 - 1, height * 2 - 1), 104, fill=255)
    shot.putalpha(big.resize((w, height), Image.LANCZOS))
    return shot


page = sky().convert("RGBA")
mark = font("outfit", 270, 600)
cap = 0.7 * 270
th = cap * 0.125
r = cap / 2 - th
base, left = 520, 150
glyph = ring(int(cap * 1.4), r, th)
page.alpha_composite(glyph, (round(left + cap / 2 - glyph.width / 2), round(base - cap / 2 - glyph.height / 2)))
draw = ImageDraw.Draw(page)
draw.text((left + cap + 6, base), "elio", font=mark, fill="#43102A", anchor="ls")
draw.multiline_text((left, base + 70), "Gestiona Android por ADB inalámbrico\no Shizuku. Sin root ni ordenador.", font=font("figtree", 54, 500), fill="#7E3F5B", spacing=18)

shots = sys.argv[1:4]
places = [(1270, 150), (1640, 70), (2010, 190)]
for path, (x, y) in zip(shots, places):
    img = phone(path, 960)
    shade = Image.new("RGBA", page.size)
    shade.paste(Image.new("RGBA", img.size, (122, 15, 61, 90)), (x, y + 24), img.getchannel("A"))
    page.alpha_composite(shade.resize((W // 4, H // 4)).filter(ImageFilter.GaussianBlur(9)).resize((W, H)))
    page.alpha_composite(img, (x, y))
page.convert("RGB").resize((W * 2 // 3, H * 2 // 3), Image.LANCZOS).save(ROOT / "docs/portada.png")
