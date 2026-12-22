#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""生成 v1.4 全新品牌资源：应用名「鹦鹉跟读 TV」，图标为鹦鹉 + 声波（跟读/回声）。

配色直接取自 UI 的 Theme.java（墨蓝底 + 橙 / 青强调色），保证 launcher 图标、
TV banner 与 10-foot 界面视觉一致；不沿用旧「福宝语法修炼 / 福字花朵」品牌。

产物：tv/app/res/drawable/ic_launcher.png (192x192)
      tv/app/res/drawable/banner.png     (320x180, Android TV LEANBACK_LAUNCHER)
"""
import math, os
import numpy as np
from PIL import Image, ImageDraw, ImageFont

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(os.path.dirname(HERE), 'tv', 'app', 'res', 'drawable')
S = 4  # 超采样

BG0 = (14, 24, 34)      # #0E1822
BG1 = (21, 33, 45)      # #15212D
INK = (246, 242, 234)   # #F6F2EA
TEAL = (69, 214, 195)   # #45D6C3
TEAL_D = (38, 160, 148)
ORANGE = (255, 139, 75) # #FF8B4B
ORANGE_D = (226, 104, 42)
DARK = (16, 27, 37)     # #101B25
LINE = (42, 60, 78)     # #2A3C4E

CN = '/System/Library/Fonts/STHeiti Medium.ttc'
EN = '/System/Library/Fonts/Helvetica.ttc'


def bg(w, h, scale=S):
    """斜向深色渐变，圆角外透明。"""
    W, H = w * scale, h * scale
    yy, xx = np.mgrid[0:H, 0:W].astype(np.float32)
    t = np.clip((xx / W * 0.55 + yy / H * 0.45), 0, 1)[..., None]
    a = np.array(BG0, np.float32)[None, None, :]
    b = np.array(BG1, np.float32)[None, None, :]
    rgb = (a * (1 - t) + b * t).astype(np.uint8)
    rgba = np.dstack([rgb, np.full((H, W), 255, np.uint8)])
    im = Image.fromarray(rgba, 'RGBA')
    mask = Image.new('L', (W, H), 0)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, W - 1, H - 1), radius=round(min(w, h) * 0.19 * scale), fill=255)
    im.putalpha(mask)
    return im


def parrot(d, ox, oy, s, with_waves=True):
    """几何化鹦鹉侧影：青色头身 + 橙色弯喙 + 声波弧线。ox/oy 为左上，s 为缩放系数。"""
    P = lambda x, y: (ox + x * s, oy + y * s)
    def poly(pts, fill):
        d.polygon([P(*p) for p in pts], fill=fill)
    def ell(box, fill):
        d.ellipse((*P(*box[:2]), *P(*box[2:])), fill=fill)
    # 羽冠
    poly([(28, 20), (24, 3), (43, 15), (53, 1), (58, 22)], TEAL_D)
    poly([(31, 22), (29, 10), (44, 19), (51, 9), (55, 24)], TEAL)
    # 身体与翅膀
    ell((12, 48, 62, 99), TEAL_D)
    poly([(22, 60), (52, 55), (58, 88), (30, 94)], (32, 138, 130, 255))
    # 头
    ell((24, 16, 82, 76), TEAL)
    ell((30, 20, 78, 68), (92, 226, 208, 255))
    # 喙（上喙弯钩 + 下喙）
    poly([(76, 38), (100, 45), (82, 60), (74, 54)], ORANGE)
    poly([(76, 52), (92, 55), (79, 64)], ORANGE_D)
    # 眼
    ell((63, 34, 73, 44), DARK)
    ell((67, 36, 70, 39), INK)
    # 声波：从喙前方发出的三段同心弧（跟读 / 回声）
    if with_waves:
        cx, cy = P(96, 50)
        for i, (r, wdt, col) in enumerate([(18, 3.4, ORANGE), (30, 2.8, (255, 179, 125, 255)), (42, 2.2, (69, 214, 195, 220))]):
            rr = r * s
            box = (cx - rr, cy - rr, cx + rr, cy + rr)
            d.arc(box, start=-58, end=58, fill=col, width=max(1, round(wdt * s)))


def make_launcher():
    w = h = 192
    im = bg(w, h)
    d = ImageDraw.Draw(im)
    # 细描边
    d.rounded_rectangle((0, 0, w * S - 1, h * S - 1), radius=round(w * 0.19 * S), outline=LINE + (255,), width=2 * S)
    # 鹦鹉居中偏左，整体缩放 1.55（原图 100 单位 → 155）
    parrot(d, 12 * S, 18 * S, 1.55 * S)
    return im.resize((w, h), Image.LANCZOS)


def make_banner():
    w, h = 320, 180
    im = bg(w, h)
    d = ImageDraw.Draw(im)
    d.rounded_rectangle((0, 0, w * S - 1, h * S - 1), radius=round(min(w, h) * 0.19 * S), outline=LINE + (255,), width=2 * S)
    parrot(d, 14 * S, 40 * S, 1.0 * S, with_waves=False)
    # 右下角小声波装饰（不侵入文字区）
    cx, cy = 288 * S, 148 * S
    for r, col in ((10, ORANGE + (255,)), (17, (255, 179, 125, 255)), (24, TEAL + (200,))):
        rr = r * S
        d.arc((cx - rr, cy - rr, cx + rr, cy + rr), start=-70, end=70, fill=col, width=max(1, round(1.6 * S)))
    # 文字区
    f1 = ImageFont.truetype(CN, round(25 * S))
    f2 = ImageFont.truetype(EN, round(9 * S))
    f3 = ImageFont.truetype(CN, round(10 * S))
    x = 132 * S
    d.text((x, 52 * S), '鹦鹉跟读 TV', font=f1, fill=INK + (255,))
    d.rounded_rectangle((x, 91 * S, x + 30 * S, 94 * S), radius=2 * S, fill=ORANGE + (255,))
    d.text((x, 102 * S), 'PARROT SHADOWING TV', font=f2, fill=TEAL + (255,))
    d.text((x, 121 * S), '影子跟读 · 整句精练 · 七步法', font=f3, fill=(154, 171, 186, 255))
    return im.resize((w, h), Image.LANCZOS)


if __name__ == '__main__':
    os.makedirs(OUT, exist_ok=True)
    a = make_launcher()
    a.save(os.path.join(OUT, 'ic_launcher.png'))
    b = make_banner()
    b.save(os.path.join(OUT, 'banner.png'))
    print('[out]', os.path.join(OUT, 'ic_launcher.png'), a.size)
    print('[out]', os.path.join(OUT, 'banner.png'), b.size)
