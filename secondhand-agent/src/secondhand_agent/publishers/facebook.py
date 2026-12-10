import os

from ..browser import Browser, blocked_reason, human_pause
from . import FillResult
from .common import fill_field, upload_photos

CREATE_URL = os.getenv("FB_CREATE_URL", "https://www.facebook.com/marketplace/create/item")


async def fill(browser: Browser, ad: dict, price: int, images: list[str]) -> FillResult:
    res = FillResult("פייסבוק מרקטפלייס")
    page = await browser.new_page()  # הדף נשאר פתוח בשביל מתן
    await page.goto(CREATE_URL, wait_until="domcontentloaded", timeout=45000)
    await human_pause(3, 5)
    if reason := await blocked_reason(page):
        res.problem = reason
        return res
    (res.filled if await upload_photos(page, images) else res.missing).append("תמונות")
    for label, names, value in (
        ("כותרת", ["Title", "כותרת"], ad["title"]),
        ("מחיר", ["Price", "מחיר"], str(price)),
        ("תיאור", ["Description", "תיאור"], ad["description"]),
    ):
        (res.filled if await fill_field(page, names, value) else res.missing).append(label)
    res.missing += ["קטגוריה", "מצב הפריט", "מיקום (אם לא מולא)"]
    return res
