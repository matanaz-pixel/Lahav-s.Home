"""יד2: הטופס הוא אשף רב-שלבי, לכן משתמשים ב-form_agent שעובר שלב-שלב ועוצר לפני "פרסם"."""
import os

from ..browser import Browser, blocked_reason, human_pause
from . import FillResult, form_agent, goal_for

PUBLISH_URL = os.getenv("YAD2_PUBLISH_URL", "https://www.yad2.co.il/publish")


async def fill(browser: Browser, llm, it: dict, images: list[str]) -> FillResult:
    res = FillResult("יד2")
    page = await browser.new_page()  # הדף נשאר פתוח בשביל מתן
    await page.goto(PUBLISH_URL, wait_until="domcontentloaded", timeout=45000)
    await human_pause(3, 5)
    if reason := await blocked_reason(page):
        res.problem = reason
        return res
    res.page = page
    res.status, res.notes = await form_agent.run(page, llm, goal_for(it, "yad2"), images)
    return res
