"""קריאה ושליחה של הודעות קונים ביד2. לא תלוי במבנה הדף: המודל קורא צילום מסך
של רשימת השיחות ושל כל שיחה. כתובת עמוד ההודעות ניתנת לשינוי ב-/yad2inbox."""
import asyncio
import hashlib
import json
import logging
import re
import tempfile
from pathlib import Path

from .browser import Browser, blocked_reason, human_pause
from .config import prompt
from .publishers.form_agent import _JS_EXTRACT, is_forbidden

log = logging.getLogger(__name__)

DEFAULT_INBOX = "https://www.yad2.co.il/my-messages"
MAX_THREADS = 6
_last_inbox_hash: dict[str, str] = {}  # חוסך קריאות למודל כשרשימת השיחות לא השתנתה
COMPOSER = 'textarea, [contenteditable="true"], input[type="text"]'


async def _shot(page) -> Path:
    path = Path(tempfile.mkdtemp(prefix="y2_")) / "s.jpg"
    await page.screenshot(path=str(path), type="jpeg", quality=70)
    return path


def thread_key(buyer: str, item: str) -> str:
    return "y2:" + hashlib.sha1(f"{buyer}|{item}".encode()).hexdigest()[:16]


async def _open_inbox(page, url: str):
    await page.goto(url, wait_until="domcontentloaded", timeout=45000)
    await human_pause(3, 5)


async def read_threads(browser: Browser, llm, inbox_url: str) -> tuple[list[dict], str | None]:
    """מחזיר שיחות בפורמט של messenger: {id, href, preview, header, messages:[{text, mine}]}."""
    page = await browser.new_page()
    try:
        await _open_inbox(page, inbox_url)
        if reason := await blocked_reason(page):
            return [], f"יד2: {reason}"
        body = await page.inner_text("body", timeout=10000)
        digest = hashlib.sha1(re.sub(r"\d", "", body).encode()).hexdigest()  # בלי שעות ותאריכים
        if _last_inbox_hash.get(inbox_url) == digest:
            return [], None
        snap = await page.evaluate(_JS_EXTRACT)
        payload = {"url": page.url, "elements": [{"id": e["id"], "text": e["text"] or e["label"]} for e in snap["elements"]]}
        inbox = await asyncio.to_thread(llm.json_call, prompt("inbox_reader"),
                                        json.dumps(payload, ensure_ascii=False), [await _shot(page)], 1500)
        if not inbox.get("is_inbox"):
            return [], ("יד2: לא מצאתי את עמוד ההודעות (" + inbox.get("note", "") + "). "
                        "פתח ביד2 את עמוד ההודעות שלך ושלח לי: /yad2inbox והכתובת שלו")
        threads = [t for t in inbox.get("threads") or [] if t.get("unread")][:MAX_THREADS]
        out = []
        for t in threads:
            loc = page.locator(f'[data-fa-id="{t["id"]}"]').first
            if not await loc.count():
                continue
            await loc.click()
            await human_pause(2.5, 4)
            chat = await asyncio.to_thread(llm.json_call, prompt("chat_reader"), "קרא את השיחה הפתוחה.",
                                           [await _shot(page)], 2000)
            buyer = chat.get("buyer") or t.get("buyer") or "קונה"
            item = chat.get("item") or t.get("item") or ""
            out.append({
                "id": thread_key(buyer, item),
                "href": page.url if page.url != inbox_url else "",
                "preview": f"{buyer} (יד2)",
                "header": f"{item} {buyer}",
                "buyer_name": buyer,
                "messages": [{"text": m.get("text", ""), "mine": m.get("from") == "me"}
                             for m in chat.get("messages") or [] if m.get("text")],
            })
            await _open_inbox(page, inbox_url)  # חזרה לרשימה, ה-ids מתחדשים בכל קריאה
            snap = await page.evaluate(_JS_EXTRACT)
            # ממפים שוב לפי שם הקונה כי ה-ids התחלפו
            for later in threads:
                match = next((e for e in snap["elements"] if later.get("buyer") and later["buyer"] in (e["text"] or "")), None)
                if match:
                    later["id"] = match["id"]
        _last_inbox_hash[inbox_url] = digest
        return out, None
    except Exception as e:  # noqa: BLE001
        log.exception("yad2 read failed")
        return [], f"יד2: קריאת ההודעות נכשלה ({type(e).__name__})"
    finally:
        await page.close()


async def send(browser: Browser, inbox_url: str, href: str, buyer: str, text: str) -> str | None:
    page = await browser.new_page()
    try:
        if href:
            await page.goto(href, wait_until="domcontentloaded", timeout=45000)
            await human_pause(2.5, 4)
        else:
            await _open_inbox(page, inbox_url)
            entry = page.get_by_text(buyer, exact=False).first
            if not await entry.count():
                return f"לא מצאתי את השיחה עם {buyer}"
            await entry.click()
            await human_pause(2.5, 4)
        if reason := await blocked_reason(page):
            return reason
        box = page.locator(COMPOSER).last
        if not await box.count():
            return "לא מצאתי את תיבת ההודעה"
        await box.click()
        await box.type(text, delay=40)
        await human_pause(0.8, 1.5)
        before = await box.evaluate("e => e.value ?? e.innerText")
        await page.keyboard.press("Enter")
        await human_pause(1.5, 2.5)
        after = await box.evaluate("e => e.value ?? e.innerText")
        if after and after.strip() == (before or "").strip():  # Enter לא שלח: מחפשים כפתור שליחה
            for name in ("שלח", "שליחה", "Send"):
                btn = page.get_by_role("button", name=name).first
                if await btn.count() and not is_forbidden(name):
                    await btn.click()
                    break
            else:
                return "ההודעה נכתבה אבל לא מצאתי כפתור שליחה"
        await human_pause(1.5, 2.5)
        return None
    except Exception as e:  # noqa: BLE001
        log.exception("yad2 send failed")
        return f"השליחה ביד2 נכשלה ({type(e).__name__})"
    finally:
        await page.close()
