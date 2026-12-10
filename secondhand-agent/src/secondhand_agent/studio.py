"""סטודיו תמונה: הסרת רקע, רקע סטודיו, צל רך וכותרת עם 3 תכונות (1080x1350).

מייפים את ההצגה בלבד: לא מוחקים פגמים ולא משנים צבע או צורה של הפריט.
"""
import colorsys
import os
from pathlib import Path

from PIL import Image, ImageDraw, ImageEnhance, ImageFilter, ImageFont, ImageOps, features

try:
    from bidi import get_display
except ImportError:  # python-bidi ישן
    from bidi.algorithm import get_display

W, H = 1080, 1350
# עם libraqm Pillow כבר מסדר עברית ימין-לשמאל לבד. בלי זה צריך להפוך ידנית.
_RAQM = features.check("raqm")


def get_visual(text: str) -> str:
    return text if _RAQM else get_display(text)

TEXT_BAND = 330
FONT_CANDIDATES = [
    "C:/Windows/Fonts/arialbd.ttf",
    "C:/Windows/Fonts/segoeuib.ttf",
    "C:/Windows/Fonts/tahomabd.ttf",
    "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf",
    "/usr/share/fonts/truetype/freefont/FreeSansBold.ttf",
]
_session = None


def _font(size: int) -> ImageFont.FreeTypeFont:
    env = os.getenv("STUDIO_FONT")
    for p in ([env] if env else []) + FONT_CANDIDATES:
        if p and Path(p).exists():
            return ImageFont.truetype(p, size, layout_engine=None if _RAQM else ImageFont.Layout.BASIC)
    return ImageFont.load_default()


def remove_background(img: Image.Image) -> Image.Image:
    """מחזיר RGBA עם רקע שקוף (rembg, isnet-general-use)."""
    global _session
    from rembg import new_session, remove

    if _session is None:
        _session = new_session("isnet-general-use")
    return remove(img.convert("RGB"), session=_session).convert("RGBA")


def _studio_color(cutout: Image.Image) -> tuple[int, int, int]:
    small = cutout.resize((64, 64))
    px = [p for p in small.getdata() if p[3] > 200]
    if not px:
        return (236, 238, 241)
    r, g, b = (sum(c) / len(px) / 255 for c in zip(*[p[:3] for p in px]))
    h, s, v = colorsys.rgb_to_hsv(r, g, b)
    hue = (h + 0.5) % 1.0
    if v > 0.62:  # פריט בהיר: רקע בינוני
        rr, gg, bb = colorsys.hsv_to_rgb(hue, 0.10, 0.78)
    else:  # פריט כהה או בינוני: רקע בהיר
        rr, gg, bb = colorsys.hsv_to_rgb(hue, 0.08, 0.95)
    return (int(rr * 255), int(gg * 255), int(bb * 255))


def _background(color: tuple[int, int, int]) -> Image.Image:
    top = tuple(min(255, int(c * 1.04) + 4) for c in color)
    bot = tuple(int(c * 0.90) for c in color)
    bg = Image.new("RGB", (W, H))
    d = ImageDraw.Draw(bg)
    for y in range(H):
        t = y / (H - 1)
        d.line([(0, y), (W, y)], fill=tuple(int(top[i] + (bot[i] - top[i]) * t) for i in range(3)))
    return bg


def _wrap(draw, text: str, font, max_w: int, max_lines: int) -> list[str]:
    lines, cur = [], ""
    for word in text.split():
        trial = f"{cur} {word}".strip()
        if draw.textlength(get_visual(trial), font=font) <= max_w or not cur:
            cur = trial
        else:
            lines.append(cur)
            cur = word
    if cur:
        lines.append(cur)
    if len(lines) > max_lines:
        lines = lines[:max_lines]
        lines[-1] = lines[-1].rstrip(" ,.-") + "…"
    return lines


def compose(cutout: Image.Image, title: str, highlights: list[str]) -> Image.Image:
    cutout = cutout.convert("RGBA")
    bbox = cutout.getchannel("A").point(lambda a: 255 if a > 20 else 0).getbbox()
    if bbox:
        cutout = cutout.crop(bbox)
    color = _studio_color(cutout)
    canvas = _background(color)

    # הפריט: שיפור תאורה/צבע/חדות עדין, בלי לשנות את מה שהוא
    rgb = cutout.convert("RGB")
    rgb = ImageEnhance.Contrast(rgb).enhance(1.06)
    rgb = ImageEnhance.Color(rgb).enhance(1.06)
    rgb = ImageEnhance.Sharpness(rgb).enhance(1.25)
    cutout = Image.merge("RGBA", (*rgb.split(), cutout.getchannel("A")))

    area_w, area_h = W - 140, H - TEXT_BAND - 120
    scale = min(area_w / cutout.width, area_h / cutout.height)
    cutout = cutout.resize((max(1, int(cutout.width * scale)), max(1, int(cutout.height * scale))), Image.LANCZOS)
    x = (W - cutout.width) // 2
    y = 60 + (area_h - cutout.height) // 2 + 20
    bottom = y + cutout.height

    # צל רך מתחת לפריט
    shadow = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    sd = ImageDraw.Draw(shadow)
    sw = int(cutout.width * 0.8)
    sd.ellipse([(W - sw) // 2, bottom - 18, (W + sw) // 2, bottom + 26], fill=(0, 0, 0, 120))
    shadow = shadow.filter(ImageFilter.GaussianBlur(22))
    canvas = Image.alpha_composite(canvas.convert("RGBA"), shadow)
    canvas.alpha_composite(cutout, (x, y))

    # פס טקסט תחתון
    d = ImageDraw.Draw(canvas)
    ink = (28, 34, 48, 255)
    tf = _font(56)
    lines = _wrap(d, title, tf, W - 120, 2)
    ty = H - TEXT_BAND + 24
    for ln in lines:
        txt = get_visual(ln)
        d.text(((W - d.textlength(txt, font=tf)) / 2, ty), txt, font=tf, fill=ink)
        ty += 70

    items = [h for h in highlights if h][:3]
    if items:
        size = 34
        while size > 22:
            hf = _font(size)
            widths = [d.textlength(get_visual(h), font=hf) + 56 for h in items]
            if sum(widths) + 20 * (len(items) - 1) <= W - 80:
                break
            size -= 2
        hf = _font(size)
        widths = [d.textlength(get_visual(h), font=hf) + 56 for h in items]
        total = sum(widths) + 20 * (len(items) - 1)
        cx = (W + total) / 2  # RTL: מתחילים מימין
        py = H - 120
        for h, w in zip(items, widths):
            d.rounded_rectangle([cx - w, py, cx, py + 64], radius=32, fill=(255, 255, 255, 235))
            txt = get_visual(h)
            d.text((cx - w + 28, py + 64 / 2 - size * 0.62), txt, font=hf, fill=ink)
            cx -= w + 20
    return canvas.convert("RGB")


def make_studio_image(src: Path, dst: Path, title: str, highlights: list[str]) -> Path:
    img = ImageOps.exif_transpose(Image.open(src)).convert("RGB")
    img.thumbnail((1800, 1800))
    out = compose(remove_background(img), title, highlights)
    dst.parent.mkdir(parents=True, exist_ok=True)
    out.save(dst, "JPEG", quality=90)
    return dst
