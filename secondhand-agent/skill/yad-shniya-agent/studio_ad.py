"""סטודיו תמונה: מתמונת rembg (cut.png) למודעה 1080x1350.

שימוש:
  rembg i -m isnet-general-use input.jpg cut.png
  python studio_ad.py cut.png ad.html --title "בקבוק ילדים nimrod" \
      --subtitle "למסירה בחינם · משומש" --features "פיית שתייה מתקפלת,ידית נשיאה,איסוף עצמי"
אחר כך מצלמים את ad.html ב-Playwright בגודל 1080x1350 (מטמיעים פונט Rubik כ-@font-face).

הפרמטרים של תיקון הידית (--fix-handle) ושל הצבעים מותאמים לבקבוק הראשון; לכל פריט משנים.
מייפים את ההצגה בלבד: לא מסירים פגמים ולא משנים צבע או צורה של הפריט.
"""
import argparse
import base64
import html

import cv2
import numpy as np
from PIL import Image


def build_hero(src: str, dst: str, fix_handle: bool, exposure: float) -> str:
    im = np.array(Image.open(src).convert("RGBA"))
    rgb, a = im[..., :3], im[..., 3]
    # קצה חד, בלי הילה חלשה, שומרים רק את החלק הגדול ביותר
    a = np.clip((a.astype(int) - 110) * 255 // 110, 0, 255).astype(np.uint8)
    n, lab, st, _ = cv2.connectedComponentsWithStats((a > 20).astype(np.uint8))
    a[lab != 1 + np.argmax(st[1:, 4])] = 0
    a = cv2.erode(a, np.ones((3, 3), np.uint8))
    a = cv2.GaussianBlur(a, (3, 3), 0)
    if fix_handle:  # החלקת קצה הידית במקום שבו היה האגודל
        ys, xs = np.nonzero(a > 128)
        y0, y1, x0, x1 = ys.min(), ys.max(), xs.min(), xs.max()
        top = int(y0 + (y1 - y0) * 0.125)
        cutx = int(x0 + (x1 - x0) * 0.06)
        reg = a[:top].copy()
        reg = cv2.morphologyEx(reg, cv2.MORPH_OPEN, cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (15, 15)))
        reg = np.where(cv2.GaussianBlur(reg, (0, 0), 5) > 128, 255, 0).astype(np.uint8)
        reg[:, :cutx] = 0
        reg = cv2.morphologyEx(reg, cv2.MORPH_OPEN, cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (25, 25)))
        a[:top] = cv2.GaussianBlur(reg, (3, 3), 0)
    # אור וצבע
    lab_ = cv2.cvtColor(rgb, cv2.COLOR_RGB2LAB)
    lab_[..., 0] = cv2.createCLAHE(1.15, (8, 8)).apply(lab_[..., 0])
    x = cv2.cvtColor(lab_, cv2.COLOR_LAB2RGB)
    x = cv2.LUT(x, np.clip(255 * (np.arange(256) / 255) ** exposure, 0, 255).astype(np.uint8))
    h = cv2.cvtColor(x, cv2.COLOR_RGB2HSV)
    h[..., 1] = np.clip(h[..., 1] * 1.12, 0, 255).astype(np.uint8)
    x = cv2.cvtColor(h, cv2.COLOR_HSV2RGB)
    x = cv2.addWeighted(x, 1.45, cv2.GaussianBlur(x, (0, 0), 2), -0.45, 0)
    out = Image.fromarray(np.dstack([x, a]))
    out = out.crop(out.getbbox())
    out.save(dst)
    return base64.b64encode(open(dst, "rb").read()).decode()


def page(b64: str, title: str, subtitle: str, features: list[str], fg: str, bg_mid: str, bg_edge: str) -> str:
    chips = "".join(f"<span>{html.escape(f)}</span>" for f in features)
    return f"""<!doctype html><html dir="rtl"><meta charset="utf-8"><style>
body{{margin:0;width:1080px;height:1350px;overflow:hidden;font-family:Rubik,Heebo,Assistant,"DejaVu Sans",sans-serif;
background:radial-gradient(ellipse at 50% 45%,#fff 0%,{bg_mid} 45%,{bg_edge} 100%);color:{fg};text-align:center}}
h1{{margin:48px 0 0;font-size:84px;line-height:1}} h2{{margin:12px 0 0;font-size:40px;font-weight:400}}
.floor{{position:absolute;left:0;right:0;top:1105px;bottom:0;background:linear-gradient({bg_edge},#f4fbfd)}}
.sh{{position:absolute;left:340px;top:1080px;width:400px;height:60px;border-radius:50%;background:rgba(18,73,92,.35);filter:blur(22px)}}
img{{position:absolute;left:50%;transform:translateX(-50%);top:245px;height:882px}}
.f{{position:absolute;left:0;right:0;bottom:48px;display:flex;gap:20px;justify-content:center}}
.f span{{background:#fff;border-radius:50px;padding:18px 30px;font-size:32px;box-shadow:0 6px 18px #12495c22}}
</style><body><h1>{html.escape(title)}</h1><h2>{html.escape(subtitle)}</h2>
<div class="floor"></div><div class="sh"></div><img src="data:image/png;base64,{b64}">
<div class="f">{chips}</div></body></html>"""


def main():
    p = argparse.ArgumentParser()
    p.add_argument("cut")
    p.add_argument("out_html")
    p.add_argument("--title", required=True)
    p.add_argument("--subtitle", default="")
    p.add_argument("--features", default="", help="עד 3, מופרדות בפסיק")
    p.add_argument("--fix-handle", action="store_true")
    p.add_argument("--exposure", type=float, default=0.96, help="גמא; מעל 1 מכהה")
    p.add_argument("--fg", default="#12495c")
    p.add_argument("--bg-mid", default="#e9f7fb")
    p.add_argument("--bg-edge", default="#bfe3ef")
    a = p.parse_args()
    b64 = build_hero(a.cut, "hero.png", a.fix_handle, a.exposure)
    feats = [f.strip() for f in a.features.split(",") if f.strip()][:3]
    open(a.out_html, "w", encoding="utf-8").write(page(b64, a.title, a.subtitle, feats, a.fg, a.bg_mid, a.bg_edge))


if __name__ == "__main__":
    main()
