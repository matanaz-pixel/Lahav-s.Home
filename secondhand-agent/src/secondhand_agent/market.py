"""חיפוש מודעות מקבילות בפייסבוק מרקטפלייס וביד2, לקריאה בלבד.

לא תלוי במבנה מדויק של הדף: אוספים כרטיסים שמקשרים לפריט ומכילים מחיר,
ונותנים למודל לסנן מה באמת דומה (ראה prompts/pricing.md).
"""
import logging
import os
import re
from urllib.parse import quote

from .browser import Browser, blocked_reason, human_pause

log = logging.getLogger(__name__)

SOURCES = {
    "facebook": {
        "url": os.getenv("FB_SEARCH_URL", "https://www.facebook.com/marketplace/search/?query={q}"),
        "selector": 'a[href*="/marketplace/item/"]',
    },
    "yad2": {
        "url": os.getenv("YAD2_SEARCH_URL", "https://www.yad2.co.il/products?text={q}"),
        "selector": 'a[href*="/item/"]',
    },
}
MAX_CARDS = 25
PRICE_RE = re.compile(r"(?:₪\s?([\d,]{2,7})|([\d,]{2,7})\s?₪)")

_JS = """(sel) => Array.from(document.querySelectorAll(sel)).map(a => ({
  text: (a.innerText || '').replace(/\\s+/g, ' ').trim().slice(0, 280), href: a.href }))"""


def parse_price(text: str) -> int | None:
    m = PRICE_RE.search(text)
    if not m:
        return None
    n = int((m.group(1) or m.group(2)).replace(",", ""))
    return n if 0 < n < 1_000_000 else None


def clean_cards(raw: list[dict], source: str) -> list[dict]:
    seen, out = set(), []
    for c in raw:
        href = c.get("href", "").split("?")[0]
        price = parse_price(c.get("text", ""))
        if not price or href in seen:
            continue
        seen.add(href)
        out.append({"source": source, "price": price, "text": c["text"], "url": href})
        if len(out) >= MAX_CARDS:
            break
    return out


async def search_source(browser: Browser, source: str, query: str) -> tuple[list[dict], str | None]:
    cfg = SOURCES[source]
    page = await browser.new_page()
    try:
        await page.goto(cfg["url"].format(q=quote(query)), wait_until="domcontentloaded", timeout=45000)
        await human_pause(3, 5)
        reason = await blocked_reason(page)
        if reason:
            return [], f"{source}: {reason}"
        for _ in range(3):
            await page.mouse.wheel(0, 1600)
            await human_pause(1.2, 2.4)
        raw = await page.evaluate(_JS, cfg["selector"])
        return clean_cards(raw, source), None
    except Exception as e:  # noqa: BLE001
        log.exception("market search failed: %s", source)
        return [], f"{source}: החיפוש נכשל ({type(e).__name__})"
    finally:
        await page.close()


async def find_comparables(browser: Browser, query: str) -> dict:
    """מחזיר {"comparables": [...], "problems": [...]}."""
    async with browser.lock:
        comps, problems = [], []
        for source in SOURCES:
            cards, problem = await search_source(browser, source, query)
            comps += cards
            if problem:
                problems.append(problem)
            elif not cards:
                problems.append(f"{source}: לא נמצאו מודעות עם מחיר")
        return {"comparables": comps, "problems": problems}


def search_query(item: dict) -> str:
    return (item.get("brand_model") or item.get("name") or "").strip()
