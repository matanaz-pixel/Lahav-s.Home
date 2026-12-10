"""יד2: טופס הפרסום הוא אשף רב-שלבי (קטגוריה, כתובת, פרטים). ממלאים מה שמזוהה,
ואת השאר מתן משלים. הטקסט המלא נשלח אליו בטלגרם להעתקה."""
import os

from ..browser import Browser, blocked_reason, human_pause
from . import FillResult
from .common import fill_field, upload_photos

PUBLISH_URL = os.getenv("YAD2_PUBLISH_URL", "https://www.yad2.co.il/publish")


async def fill(browser: Browser, ad: dict, price: int, images: list[str]) -> FillResult:
    res = FillResult("יד2")
    page = await browser.new_page()
    await page.goto(PUBLISH_URL, wait_until="domcontentloaded", timeout=45000)
    await human_pause(3, 5)
    if reason := await blocked_reason(page):
        res.problem = reason
        return res
    for label, names, value in (
        ("כותרת", ["כותרת", "שם המוצר", "שם הפריט"], ad["title"]),
        ("מחיר", ["מחיר"], str(price)),
        ("תיאור", ["תיאור", "פרטים נוספים", "על המוצר"], ad["description"]),
    ):
        (res.filled if await fill_field(page, names, value) else res.missing).append(label)
    (res.filled if await upload_photos(page, images) else res.missing).append("תמונות")
    res.missing.insert(0, "בחירת קטגוריה ושלבי האשף")
    return res
