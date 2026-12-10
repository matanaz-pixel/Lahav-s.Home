"""מילוי טופס רב-שלבי בלי סלקטורים קבועים: בכל שלב שולחים למודל את רשימת הרכיבים הגלויים,
הוא מחזיר פעולות (מילוי, בחירה, לחיצה), וממשיכים עד שמגיעים לכפתור הפרסום. שם עוצרים.

חסימה קשיחה בקוד: אין לחיצה על כפתור שהטקסט שלו נראה כמו פרסום, תשלום או קידום,
גם אם המודל ביקש.
"""
import asyncio
import json
import logging
import re

from ..browser import blocked_reason, human_pause
from ..config import prompt

log = logging.getLogger(__name__)

MAX_STEPS = 25
FORBIDDEN = re.compile(
    r"פרסם|פרסום המודעה|לפרסום|שלם|תשלום|לתשלום|קדם|קידום|הקפצ|VIP|רכוש|publish|post now|pay|checkout|boost|promote",
    re.I,
)
# "פרסום" לבד מופיע גם בכותרות כמו "פרסום מודעה חדשה", לכן חוסמים רק על כפתורים קצרים
FORBIDDEN_MAX_LEN = 40

_JS_EXTRACT = r"""() => {
  document.querySelectorAll('[data-fa-id]').forEach(e => e.removeAttribute('data-fa-id'));
  const vis = (e) => { const r = e.getBoundingClientRect(); const s = getComputedStyle(e);
    return r.width > 2 && r.height > 2 && s.visibility !== 'hidden' && s.display !== 'none' && r.bottom > 0; };
  const labelOf = (e) => {
    const parts = [];
    if (e.labels) for (const l of e.labels) parts.push(l.innerText);
    const lb = e.getAttribute('aria-labelledby');
    if (lb) for (const id of lb.split(' ')) { const x = document.getElementById(id); if (x) parts.push(x.innerText); }
    parts.push(e.getAttribute('aria-label') || '', e.getAttribute('placeholder') || '', e.getAttribute('name') || '');
    return parts.join(' ').replace(/\s+/g, ' ').trim().slice(0, 80);
  };
  const sel = 'input, textarea, select, button, a[role=button], [role=button], [role=option], [role=radio], [role=checkbox], [role=tab], [role=combobox], [role=listbox] [role=option], [contenteditable=true]';
  const set = new Set(document.querySelectorAll(sel));
  // אריחים לחיצים בלי role (נפוץ בבחירת קטגוריה)
  for (const e of document.querySelectorAll('div, li, span, label')) {
    if (getComputedStyle(e).cursor === 'pointer') {
      const t = (e.innerText || '').trim();
      if (t && t.length <= 40 && !e.querySelector('input, button, [role=button]')) set.add(e);
    }
  }
  const out = []; let n = 0;
  for (const e of set) {
    if (!vis(e) || out.length >= 160) continue;
    if (e.tagName === 'INPUT' && e.type === 'hidden') continue;
    const id = ++n; e.setAttribute('data-fa-id', id);
    const tag = e.tagName.toLowerCase();
    const item = { id, kind: e.getAttribute('role') || (tag === 'input' ? 'input:' + (e.type || 'text') : tag),
      text: ((e.innerText || '').trim() || e.value || '').replace(/\s+/g, ' ').slice(0, 80), label: labelOf(e) };
    if (tag === 'input' || tag === 'textarea') item.value = (e.type === 'file') ? '' : (e.value || '').slice(0, 80);
    if (tag === 'input' && (e.type === 'checkbox' || e.type === 'radio')) item.checked = e.checked;
    if (e.getAttribute('aria-checked')) item.checked = e.getAttribute('aria-checked') === 'true';
    if (e.getAttribute('aria-selected')) item.selected = e.getAttribute('aria-selected') === 'true';
    if (tag === 'select') item.options = Array.from(e.options).map(o => o.text).slice(0, 40);
    if (e.disabled || e.getAttribute('aria-disabled') === 'true') item.disabled = true;
    out.push(item);
  }
  const heads = Array.from(document.querySelectorAll('h1, h2, h3, legend, [role=heading]')).filter(vis)
    .map(h => h.innerText.trim()).filter(Boolean).slice(0, 8);
  const errs = Array.from(document.querySelectorAll('[role=alert], [aria-invalid=true]')).filter(vis)
    .map(e => (e.innerText || e.getAttribute('aria-label') || '').trim()).filter(Boolean).slice(0, 5);
  return { url: location.href, headings: heads, errors: errs, elements: out };
}"""


def is_forbidden(text: str) -> bool:
    t = (text or "").strip()
    return bool(t) and len(t) <= FORBIDDEN_MAX_LEN and bool(FORBIDDEN.search(t))


async def _act(page, a: dict, el: dict, images: list[str]) -> str:
    loc = page.locator(f'[data-fa-id="{a["id"]}"]').first
    op, value = a.get("op"), str(a.get("value", ""))
    if op == "click":
        if is_forbidden(el.get("text", "")) or is_forbidden(el.get("label", "")):
            return f"חסום: לא לוחץ על '{el.get('text') or el.get('label')}'"
        await loc.scroll_into_view_if_needed()
        await loc.click()
    elif op == "fill":
        await loc.click()
        try:
            await loc.fill("")
        except Exception:  # noqa: BLE001
            pass
        await loc.type(value, delay=30)
    elif op == "select":
        if el.get("kind") == "select":
            await loc.select_option(label=value)
        else:  # combobox מותאם: לוחצים, מקלידים, ובוחרים את האפשרות
            await loc.click()
            await human_pause(0.4, 0.9)
            try:
                await loc.type(value, delay=40)
            except Exception:  # noqa: BLE001
                pass
            await human_pause(0.8, 1.5)
            opt = page.get_by_role("option", name=value).first
            if await opt.count():
                await opt.click()
            else:
                await page.keyboard.press("Enter")
    elif op == "upload":
        if not images:
            return "אין תמונות"
        await loc.set_input_files(images)
        await human_pause(2, 4)
    else:
        return f"פעולה לא מוכרת {op}"
    await human_pause(0.6, 1.4)
    return "ok"


async def run(page, llm, goal: dict, images: list[str]) -> tuple[str, list[str]]:
    """מחזיר (status, notes). status: done | stuck | max_steps."""
    history: list[str] = []
    notes: list[str] = []
    last_sig = None
    repeats = 0
    uploaded = False
    for _ in range(MAX_STEPS):
        await human_pause(1.2, 2.2)
        if reason := await blocked_reason(page):
            return "stuck", notes + [reason]
        snap = await page.evaluate(_JS_EXTRACT)
        sig = json.dumps([snap["headings"], [(e["kind"], e["text"], e.get("value")) for e in snap["elements"]]],
                         ensure_ascii=False)
        repeats = repeats + 1 if sig == last_sig else 0
        last_sig = sig
        if repeats >= 2:
            return "stuck", notes + ["הטופס לא מתקדם"]
        payload = {"goal": goal, "page": {k: snap[k] for k in ("url", "headings", "errors")},
                   "elements": snap["elements"], "history": history[-30:], "photos_uploaded": uploaded}
        out = await asyncio.to_thread(
            llm.json_call, prompt("form_filler"), json.dumps(payload, ensure_ascii=False), None, 1500
        )
        if out.get("note"):
            notes.append(out["note"])
        by_id = {e["id"]: e for e in snap["elements"]}
        for a in (out.get("actions") or [])[:6]:
            el = by_id.get(a.get("id"))
            if not el:
                continue
            try:
                res = await _act(page, a, el, images)
            except Exception as e:  # noqa: BLE001
                res = f"נכשל ({type(e).__name__})"
            if a.get("op") == "upload" and res == "ok":
                uploaded = True
            history.append(f"{a.get('op')} #{a.get('id')} '{el.get('text') or el.get('label')}' "
                           f"{a.get('value', '')!s:.40} -> {res}")
            if a.get("op") == "click" and res == "ok":
                break  # לחיצה עשויה להחליף שלב: קוראים את הדף מחדש
        status = out.get("status", "continue")
        if status in ("done", "stuck"):
            return status, notes
    return "max_steps", notes
