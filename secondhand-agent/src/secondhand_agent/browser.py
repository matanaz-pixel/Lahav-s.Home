"""דפדפן Chrome עם פרופיל נפרד ומחובר של מתן. מתחברים פעם אחת (/login) והסשן נשמר.

עקרונות: חלון גלוי (לא headless), השהיות אנושיות, לא לוחצים "פרסם" ולא עוקפים CAPTCHA.
"""
import asyncio
import logging
import random
from pathlib import Path

log = logging.getLogger(__name__)

CAPTCHA_HINTS = ("captcha", "are you a human", "אינך רובוט", "אני לא רובוט", "press & hold", "checkpoint")


async def human_pause(a: float = 0.7, b: float = 1.9) -> None:
    await asyncio.sleep(random.uniform(a, b))


class BrowserError(RuntimeError):
    """שגיאה שמוצגת למתן כמו שהיא (בעברית)."""


class Browser:
    def __init__(self, profile_dir: Path):
        self.profile_dir = profile_dir
        self._pw = None
        self._ctx = None
        self.lock = asyncio.Lock()

    async def context(self):
        if self._ctx is not None:
            return self._ctx
        try:
            from playwright.async_api import async_playwright
        except ImportError as e:
            raise BrowserError("חסרה הספרייה playwright. הרץ שוב את run.bat.") from e
        self.profile_dir.mkdir(parents=True, exist_ok=True)
        self._pw = await async_playwright().start()
        kw = dict(user_data_dir=str(self.profile_dir), headless=False, locale="he-IL",
                  viewport=None, args=["--start-maximized"])
        try:  # Chrome שכבר מותקן במחשב, בלי להוריד דפדפן
            self._ctx = await self._pw.chromium.launch_persistent_context(channel="chrome", **kw)
        except Exception:  # noqa: BLE001
            log.warning("Chrome not found, falling back to Playwright Chromium")
            try:
                self._ctx = await self._pw.chromium.launch_persistent_context(**kw)
            except Exception as e:  # noqa: BLE001
                raise BrowserError("לא הצלחתי לפתוח דפדפן. התקן Google Chrome או הרץ: py -3 -m playwright install chromium") from e
        self._ctx.on("close", lambda *_: setattr(self, "_ctx", None))
        return self._ctx

    async def new_page(self):
        return await (await self.context()).new_page()

    async def close(self):
        if self._ctx is not None:
            await self._ctx.close()
        if self._pw is not None:
            await self._pw.stop()
        self._ctx = self._pw = None


async def blocked_reason(page) -> str | None:
    """מחזיר סיבה אם הדף דורש התחברות או אימות אנושי."""
    url = page.url.lower()
    if "login" in url or "/checkpoint" in url:
        return "צריך להתחבר (שלח /login ותתחבר בחלון שנפתח)"
    try:
        body = (await page.inner_text("body", timeout=5000)).lower()[:5000]
    except Exception:  # noqa: BLE001
        return None
    if any(h in body for h in CAPTCHA_HINTS):
        return "האתר מבקש אימות אנושי (CAPTCHA). פתור אותו בחלון הדפדפן ונסה שוב"
    return None
