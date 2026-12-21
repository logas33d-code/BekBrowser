#!/usr/bin/env python3
"""Иконки, баннер ТВ и логотип домашней страницы из art/logo.png (логотип общий с BekScan).

Стиль — как у BekScan: пиксельный, розовый #FF3EA5 на тёмно-фиолетовом.
Запуск: python3 scripts/make_brand.py   (из корня репозитория, нужен Pillow)
"""
from pathlib import Path
from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parent.parent
RES = ROOT / "app/src/main/res"
LOGO = Image.open(ROOT / "art/logo.png").convert("RGBA")
PINK = (255, 62, 165)
BG_TOP = (42, 18, 64)
BG_BOTTOM = (13, 7, 22)
FONT = "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"


def gradient(w, h):
    im = Image.new("RGB", (w, h))
    d = ImageDraw.Draw(im)
    for y in range(h):
        t = y / max(1, h - 1)
        d.line([(0, y), (w, y)], fill=tuple(int(BG_TOP[i] * (1 - t) + BG_BOTTOM[i] * t) for i in range(3)))
    return im


def pixel_text(text, size, color, scale):
    """Текст «как в 16-битной игре»: рисуем мелко и увеличиваем без сглаживания."""
    font = ImageFont.truetype(FONT, size)
    box = font.getbbox(text)
    w, h = box[2] - box[0] + 2, box[3] - box[1] + 2
    small = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    ImageDraw.Draw(small).text((1 - box[0], 1 - box[1]), text, font=font, fill=color)
    # Порог по прозрачности — чёткие пиксели без полутонов
    alpha = small.getchannel("A").point(lambda a: 255 if a > 110 else 0)
    small.putalpha(alpha)
    return small.resize((w * scale, h * scale), Image.NEAREST)


def icon(size, path):
    path.parent.mkdir(parents=True, exist_ok=True)
    LOGO.resize((size, size), Image.LANCZOS).save(path)


def banner(path):
    w, h = 640, 360  # xhdpi для 320×180 dp
    im = gradient(w, h).convert("RGBA")
    logo_size = 208
    lx, ly = 36, (h - logo_size) // 2
    im.alpha_composite(LOGO.resize((logo_size, logo_size), Image.NEAREST), (lx, ly))
    title = pixel_text("BekBrowser", 12, (248, 248, 248, 255), 4)
    sub = pixel_text("без рекламы", 10, PINK + (255,), 3)
    tx = lx + logo_size + 26
    im.alpha_composite(title, (tx, h // 2 - title.height - 6))
    im.alpha_composite(sub, (tx + 4, h // 2 + 14))
    path.parent.mkdir(parents=True, exist_ok=True)
    im.convert("RGB").save(path)


icon(96, RES / "mipmap-xhdpi/ic_launcher.png")
icon(144, RES / "mipmap-xxhdpi/ic_launcher.png")
banner(RES / "drawable-xhdpi/banner.png")
LOGO.resize((128, 128), Image.NEAREST).save(ROOT / "app/src/main/assets/home/logo.png")
print("ok")
