"""Generate the adaptive-icon assets + feature graphic + Play icon.

Outputs into app/src/main/res/ — circular-sync glyph on a dark slate tile.
"""
import math
from pathlib import Path
from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parent.parent
RES = ROOT / 'app/src/main/res'

BG = (24, 28, 36, 255)          # dark slate
FG = (94, 200, 150, 255)        # green accent
FG2 = (120, 170, 240, 255)      # blue accent


def glyph(draw, cx, cy, r, w):
    """Two curved arrows chasing each other."""
    for start, end, color in ((20, 160, FG), (200, 340, FG2)):
        bbox = [cx - r, cy - r, cx + r, cy + r]
        draw.arc(bbox, start, end, fill=color, width=w)
        # arrowhead at the END angle
        a = math.radians(end)
        tip = (cx + r * math.cos(a), cy + r * math.sin(a))
        # tangent direction (counterclockwise)
        tx, ty = math.sin(a), -math.cos(a)
        # normal (outward)
        nx, ny = math.cos(a), math.sin(a)
        L, H = w * 2.4, w * 1.9
        p1 = (tip[0] + tx * L, tip[1] + ty * L)
        p2 = (tip[0] + nx * H * 0.5, tip[1] + ny * H * 0.5)
        p3 = (tip[0] - nx * H * 0.5, tip[1] - ny * H * 0.5)
        draw.polygon([p1, p2, p3], fill=color)


def icon(size, pad_ratio=0.16):
    im = Image.new('RGBA', (size, size), BG)
    d = ImageDraw.Draw(im)
    r = size * (0.5 - pad_ratio)
    glyph(d, size / 2, size / 2, r, int(size * 0.085))
    return im


def foreground(size=432):
    """Adaptive foreground: transparent canvas, glyph in the safe zone."""
    im = Image.new('RGBA', (size, size), (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    r = size * 0.24
    glyph(d, size / 2, size / 2, r, int(size * 0.045))
    return im


def feature_graphic():
    w, h = 1024, 500
    im = Image.new('RGBA', (w, h), BG)
    d = ImageDraw.Draw(im)
    glyph(d, 210, 250, 140, 42)
    font = None
    for cand in ('C:/Windows/Fonts/segoeui.ttf', 'C:/Windows/Fonts/arial.ttf'):
        if Path(cand).exists():
            font = ImageFont.truetype(cand, 95)
            sub = ImageFont.truetype(cand, 38)
            break
    if font:
        d.text((430, 165), 'Vault Sync', font=font, fill=(235, 238, 245, 255))
        d.text((434, 300), 'Git sync for your vaults — free, scheduled, safe',
               font=sub, fill=(160, 170, 185, 255))
    return im


def main():
    # legacy launcher icons per density
    dens = {'mdpi': 48, 'hdpi': 72, 'xhdpi': 96, 'xxhdpi': 144, 'xxxhdpi': 192}
    for d, px in dens.items():
        od = RES / f'mipmap-{d}'
        od.mkdir(parents=True, exist_ok=True)
        icon(px).save(od / 'ic_launcher.png')
    # adaptive icon foreground + descriptor
    (RES / 'drawable').mkdir(exist_ok=True)
    foreground().save(RES / 'drawable/ic_launcher_foreground.png')
    (RES / 'mipmap-anydpi-v26').mkdir(exist_ok=True)
    (RES / 'mipmap-anydpi-v26/ic_launcher.xml').write_text(
        '<?xml version="1.0" encoding="utf-8"?>\n'
        '<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n'
        '    <background android:drawable="@color/ic_launcher_background"/>\n'
        '    <foreground android:drawable="@drawable/ic_launcher_foreground"/>\n'
        '</adaptive-icon>\n')
    (RES / 'values/colors.xml').write_text(
        '<?xml version="1.0" encoding="utf-8"?>\n'
        '<resources><color name="ic_launcher_background">#181C24</color></resources>\n')
    # Play assets
    icon(512).save(ROOT / 'play-assets/icon-512.png')
    feature_graphic().save(ROOT / 'play-assets/feature-graphic-1024x500.png')
    print('icons written')


if __name__ == '__main__':
    main()
