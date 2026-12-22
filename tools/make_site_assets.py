#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Generate illustrations for the bilingual GitHub Pages site.

Outputs (under assets/):
  brand-logo.png     512x512 app icon (from the v1.4 brand)
  brand-art.png      1280x720 text-free hero illustration (parrot + echo waves + TV frame)
  screens/home-v14.png   rebranded home screenshot (v1.3 UI archive logged as v1.4 brand)

All colors come from tools/make_brand_assets.py / Theme.java so the web page matches the TV UI.
"""
import os, sys
import numpy as np
from PIL import Image, ImageDraw, ImageFont

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
sys.path.insert(0, HERE)
import make_brand_assets as B

ASSETS = os.path.join(ROOT, 'assets')
SCREENS = os.path.join(ASSETS, 'screens')
os.makedirs(SCREENS, exist_ok=True)


def gradient_bg(w, h, scale=2):
    W, H = w * scale, h * scale
    yy, xx = np.mgrid[0:H, 0:W].astype(np.float32)
    t = np.clip(xx / W * 0.62 + yy / H * 0.38, 0, 1)[..., None]
    a = np.array(B.BG0, np.float32)[None, None, :]
    b = np.array((17, 30, 42), np.float32)[None, None, :]
    rgb = (a * (1 - t) + b * t).astype(np.uint8)
    return Image.fromarray(np.dstack([rgb, np.full((H, W), 255, np.uint8)]), 'RGBA'), scale


def make_logo():
    im = B.make_launcher().resize((512, 512), Image.LANCZOS)
    im.save(os.path.join(ASSETS, 'brand-logo.png'))
    print('[out] assets/brand-logo.png', im.size)


def make_hero_art():
    w, h = 1280, 720
    im, S = gradient_bg(w, h)
    d = ImageDraw.Draw(im)
    # subtle grid
    for x in range(0, w * S, 64 * S):
        d.line([(x, 0), (x, h * S)], fill=(20, 33, 45, 255), width=S)
    for y in range(0, h * S, 64 * S):
        d.line([(0, y), (w * S, y)], fill=(20, 33, 45, 255), width=S)

    # --- stylized TV frame on the left ---
    tx, ty, tw, th = 92 * S, 138 * S, 640 * S, 390 * S
    d.rounded_rectangle((tx - 8 * S, ty - 8 * S, tx + tw + 8 * S, ty + th + 8 * S),
                        radius=30 * S, fill=(19, 32, 44, 255), outline=B.LINE + (255,), width=2 * S)
    d.rounded_rectangle((tx, ty, tx + tw, ty + th), radius=24 * S, fill=(12, 21, 30, 255))
    # top accent bar
    d.rounded_rectangle((tx + 34 * S, ty + 34 * S, tx + 40 * S, ty + 84 * S), radius=3 * S, fill=B.ORANGE + (255,))
    d.rounded_rectangle((tx + 56 * S, ty + 38 * S, tx + 280 * S, ty + 48 * S), radius=5 * S, fill=B.TEAL + (235,))
    d.rounded_rectangle((tx + 56 * S, ty + 60 * S, tx + 390 * S, ty + 70 * S), radius=5 * S, fill=(226, 232, 238, 220))
    d.rounded_rectangle((tx + 56 * S, ty + 82 * S, tx + 310 * S, ty + 90 * S), radius=4 * S, fill=(120, 140, 158, 200))
    # 3 course cards (16:9 thumbnails)
    for i in range(3):
        cx = tx + (34 + i * 198) * S
        cy = ty + 122 * S
        cw, ch = 180 * S, 132 * S
        d.rounded_rectangle((cx, cy, cx + cw, cy + ch), radius=14 * S, fill=B.BG1 + (255,), outline=B.LINE + (255,), width=S)
        thumb_cols = [(38, 72, 88), (72, 48, 44), (40, 62, 84)]
        d.rounded_rectangle((cx + 8 * S, cy + 8 * S, cx + cw - 8 * S, cy + 102 * S), radius=9 * S, fill=thumb_cols[i] + (255,))
        # level chip
        d.rounded_rectangle((cx + 16 * S, cy + 16 * S, cx + 44 * S, cy + 36 * S), radius=10 * S,
                            fill=[B.TEAL, B.ORANGE, (186, 152, 255)][i] + (255,))
        # play triangle
        mx, my = cx + cw / 2, cy + 55 * S
        d.polygon([(mx - 12 * S, my - 15 * S), (mx - 12 * S, my + 15 * S), (mx + 16 * S, my)], fill=(205, 218, 228, 255))
        d.rounded_rectangle((cx + 14 * S, cy + 110 * S, cx + cw - 40 * S, cy + 120 * S), radius=5 * S, fill=(220, 228, 235, 200))
    # 7-step strip
    for i in range(7):
        sx = tx + (34 + i * 82) * S
        sy = ty + 278 * S
        col = B.ORANGE if i == 1 else B.TEAL_D if i == 0 else (34, 50, 66)
        d.rounded_rectangle((sx, sy, sx + 72 * S, sy + 34 * S), radius=17 * S, fill=col + (255,))
        d.ellipse((sx + 29 * S, sy + 13 * S, sx + 43 * S, sy + 21 * S), fill=(255, 255, 255, 255))
    # TV stand
    d.rounded_rectangle((tx + 290 * S, ty + th + 8 * S, tx + 350 * S, ty + th + 34 * S), radius=4 * S, fill=B.LINE + (255,))
    d.rounded_rectangle((tx + 230 * S, ty + th + 32 * S, tx + 410 * S, ty + th + 42 * S), radius=6 * S, fill=(42, 60, 78, 255))
    # focus ring on first card
    d.rounded_rectangle((tx + 30 * S, ty + 118 * S, tx + 216 * S, ty + 258 * S), radius=17 * S,
                        outline=B.ORANGE + (255,), width=3 * S)

    # --- big parrot + echo waves on the right ---
    B.parrot(d, 822 * S, 186 * S, 2.55 * S, with_waves=True)
    # soft halo behind parrot
    for r, alpha in ((300, 18), (235, 22), (170, 26)):
        cx, cy = 960 * S, 360 * S
        d.ellipse((cx - r * S, cy - r * S, cx + r * S, cy + r * S), outline=(22, 62, 66, 255), width=2 * S)

    im = im.resize((w, h), Image.LANCZOS).convert('RGB')
    im.save(os.path.join(ASSETS, 'brand-art.png'), optimize=True)
    print('[out] assets/brand-art.png', im.size)


def make_rebranded_home():
    """Replace the old SHADOWING TV / 影子跟读 TV header with the v1.4 brand lockup."""
    src = os.path.join(ROOT, 'tv', 'docs', 'screenshots', '01_home.png')
    im = Image.open(src).convert('RGB')
    d = ImageDraw.Draw(im)
    # exact header background sampled from screenshot
    bg = im.getpixel((600, 20))
    d.rectangle((140, 66, 1200, 190), fill=bg)
    # orange vertical bar (same position & width as original UI)
    d.rounded_rectangle((144, 86, 150, 172), radius=3, fill=B.ORANGE)
    cn = ImageFont.truetype(B.CN, 38)
    en = ImageFont.truetype(B.EN, 17)
    sub = ImageFont.truetype(B.CN, 19)
    d.text((166, 80), 'PARROT SHADOWING TV · v1.4.0 · NATIVE ANDROID TV', font=en, fill=B.TEAL)
    d.text((164, 106), '鹦鹉跟读 TV', font=cn, fill=B.INK)
    d.text((166, 158), '真实 YouTube 语料在线获取 · 764 个视频 / 274 个频道 · 整句精练 · 七步法', font=sub, fill=(198, 211, 222))
    out = os.path.join(SCREENS, 'home-v14.png')
    im.save(out, optimize=True)
    print('[out] assets/screens/home-v14.png', im.size)


if __name__ == '__main__':
    make_logo()
    make_hero_art()
    make_rebranded_home()
