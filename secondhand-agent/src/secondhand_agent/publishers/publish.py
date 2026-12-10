"""לחיצה על "פרסם" רק אחרי שמתן לחץ על הכפתור בטלגרם עבור הפריט הזה."""
import logging
import re

from ..browser import blocked_reason, human_pause

log = logging.getLogger(__name__)

PUBLISH_NAMES = ["פרסם מודעה", "פרסם את המודעה", "פרסם", "פרסמו", "פרסום", "Publish", "Post"]
PAID = re.compile(r"₪|VIP|קידום|קדם|הקפצ|תשלום|שלם|boost|promote|pay", re.I)


async def click_publish(page) -> str | None:
    """מחזיר None אם נלחץ, אחרת הסבר בעברית."""
    if page is None or page.is_closed():
        return "חלון הטופס נסגר. לחץ שוב \"מלא\" בכרטיס."
    if reason := await blocked_reason(page):
        return reason
    for name in PUBLISH_NAMES:
        for role in ("button", "link"):
            loc = page.get_by_role(role, name=name, exact=False)
            for i in range(await loc.count()):
                el = loc.nth(i)
                try:
                    text = (await el.inner_text()).strip()
                    if not await el.is_visible() or PAID.search(text) or await el.is_disabled():
                        continue
                    await el.scroll_into_view_if_needed()
                    url = page.url
                    await el.click()
                    await human_pause(4, 7)
                    if reason := await blocked_reason(page):
                        return reason
                    log.info("publish clicked: %s (url %s -> %s)", text, url, page.url)
                    return None
                except Exception:  # noqa: BLE001
                    log.exception("publish click failed")
    return "לא מצאתי כפתור פרסום פעיל. ייתכן שחסר שדה חובה, בדוק בחלון הדפדפן."
