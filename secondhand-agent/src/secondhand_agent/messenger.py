"""קריאה ושליחה אוטומטית של הודעות קונים בפייסבוק מרקטפלייס, דרך הדפדפן המחובר.

הזיהוי לא תלוי בשמות מחלקות של פייסבוק: שיחות = קישורים ל-/messages/t/ או /marketplace/t/,
הודעות = שורות role=row, והודעה שלנו = בועה בצבע כחול. נבדק רק מול דף מדומה, לא מול פייסבוק אמיתי.
"""
import logging
import os
import re

from .browser import Browser, blocked_reason, human_pause

log = logging.getLogger(__name__)

INBOX_URL = os.getenv("FB_INBOX_URL", "https://www.facebook.com/marketplace/inbox/")
THREAD_SEL = 'a[href*="/messages/t/"], a[href*="/marketplace/t/"]'
MAX_THREADS = int(os.getenv("FB_MAX_THREADS", "8"))

_JS_THREADS = """(sel) => Array.from(document.querySelectorAll(sel)).map(a => ({
  href: a.href, text: (a.innerText || '').replace(/\\s+/g, ' ').trim().slice(0, 200) }))"""

_JS_MESSAGES = r"""() => {
  const root = document.querySelector('[role="main"]') || document.body;
  const rows = Array.from(root.querySelectorAll('[role="row"]'));
  const isMine = (el) => {
    for (let e = el; e && e !== root; e = e.parentElement) {
      const c = getComputedStyle(e).backgroundColor;
      const m = (c.match(/[\d.]+/g) || []).map(Number);
      if (m.length < 3 || (m.length === 4 && m[3] === 0)) continue;
      const [r, g, b] = m;
      return b > r + 60 && b > g + 20;
    }
    return false;
  };
  const out = [];
  for (const r of rows) {
    const bubble = r.querySelector('[dir="auto"]');
    const t = ((bubble || r).innerText || '').trim();
    if (!t) continue;
    out.push({ text: t.slice(0, 1000), mine: isMine(bubble || r) });
  }
  return out.slice(-15);
}"""

COMPOSER = '[role="textbox"][contenteditable="true"]'


def thread_id(href: str) -> str:
    m = re.search(r"/t/([^/?#]+)", href)
    return m.group(1) if m else href


def new_incoming(messages: list[dict]) -> str | None:
    """ההודעות של הקונה מאז ההודעה האחרונה שלנו. None אם האחרונה היא שלנו."""
    tail = []
    for m in reversed(messages):
        if m["mine"]:
            break
        tail.append(m["text"])
    return "\n".join(reversed(tail)) or None


def match_item(header: str, items: list[dict]) -> int | None:
    """מתאים שיחה לפריט לפי חפיפת מילים בין כותרת המודעה לטקסט השיחה."""
    head = set(re.findall(r"\w{3,}", header.lower()))
    best, best_score = None, 0.0
    for it in items:
        words = set(re.findall(r"\w{3,}", it["data"]["listing"]["title"].lower()))
        if not words:
            continue
        score = len(words & head) / len(words)
        if score > best_score:
            best, best_score = it["id"], score
    return best if best_score >= 0.5 else None


async def read_threads(browser: Browser) -> tuple[list[dict], str | None]:
    """מחזיר [{id, href, preview, header, messages}] של השיחות האחרונות."""
    page = await browser.new_page()
    try:
        await page.goto(INBOX_URL, wait_until="domcontentloaded", timeout=45000)
        await human_pause(3, 5)
        if reason := await blocked_reason(page):
            return [], reason
        seen, threads = set(), []
        for t in await page.evaluate(_JS_THREADS, THREAD_SEL):
            tid = thread_id(t["href"])
            if tid not in seen:
                seen.add(tid)
                threads.append({"id": tid, "href": t["href"], "preview": t["text"]})
        threads = threads[:MAX_THREADS]
        for t in threads:
            await page.goto(t["href"], wait_until="domcontentloaded", timeout=45000)
            await human_pause(2.5, 4.5)
            t["messages"] = await page.evaluate(_JS_MESSAGES)
            try:
                main = await page.inner_text('[role="main"]', timeout=5000)
            except Exception:  # noqa: BLE001
                main = ""
            t["header"] = (t["preview"] + " " + main[:600]).strip()
        return threads, None
    except Exception as e:  # noqa: BLE001
        log.exception("messenger read failed")
        return [], f"קריאת ההודעות נכשלה ({type(e).__name__})"
    finally:
        await page.close()


async def send(browser: Browser, href: str, text: str) -> str | None:
    """שולח הודעה בשיחה. מחזיר שגיאה בעברית או None."""
    page = await browser.new_page()
    try:
        await page.goto(href, wait_until="domcontentloaded", timeout=45000)
        await human_pause(2.5, 4)
        if reason := await blocked_reason(page):
            return reason
        box = page.locator(COMPOSER).last
        if not await box.count():
            return "לא מצאתי את תיבת ההודעה"
        await box.click()
        await human_pause(0.5, 1.2)
        for i, line in enumerate(text.split("\n")):
            if i:
                await page.keyboard.press("Shift+Enter")
            await box.type(line, delay=45)
        await human_pause(0.8, 1.6)
        await page.keyboard.press("Enter")
        await human_pause(1.5, 2.5)
        return None
    except Exception as e:  # noqa: BLE001
        log.exception("messenger send failed")
        return f"השליחה נכשלה ({type(e).__name__})"
    finally:
        await page.close()
