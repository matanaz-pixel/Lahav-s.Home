import asyncio
import logging
import os
import random
import tempfile
import time
from pathlib import Path

from telegram import InlineKeyboardButton as Btn
from telegram import InlineKeyboardMarkup, Update
from telegram.ext import Application, CallbackQueryHandler, CommandHandler, ContextTypes, MessageHandler, filters

from . import market, messenger, negotiator, yad2_chat
from .browser import Browser, BrowserError
from .config import Config
from .db import DB
from .llm import LLM
from .pipeline import process_photos
from .publishers import facebook, publish, yad2

log = logging.getLogger(__name__)
ALBUM_WAIT_SECONDS = 4  # המתנה לאיסוף כל תמונות האלבום
MARKET_SEARCH = os.getenv("MARKET_SEARCH", "1") != "0"
POLL_MINUTES = float(os.getenv("FB_POLL_MINUTES", "4"))
QUIET_HOURS = (23, 7)  # לא עונים בלילה: נראה אנושי יותר, עונים בבוקר

HELP = """מה אני יודע לעשות:
📸 שלח תמונה או כמה תמונות (אפשר עם כיתוב: מצב, למה נמכר, עיר) ואחזיר מודעה מוכנה עם מחיר מבוסס שוק.
📝 בכרטיס המודעה: "מלא בפייסבוק" / "מלא ביד2" ממלאים את הטופס בדפדפן, ואתה לוחץ "פרסם".
🤖 פייסבוק ויד2: אני קורא את הודעות הקונים כל כמה דקות, מתמקח ועונה לבד. אתה מקבל עדכון על כל הודעה, ואני קורא לך רק כשצריך אותך או כשקונה מוכן לקנות.
💬 קונה מוואטסאפ או מטלפון: "קונה חדש" בכרטיס, הדבק את ההודעה ואחזיר תשובה להעתקה.

פקודות:
/login פותח את פייסבוק ויד2 בדפדפן של הבוט להתחברות חד-פעמית
/items פריטים פעילים
/chats שיחות עם קונים
/price מספר_פריט מחיר [רצפה] לשינוי מחיר
/autosend on|off שליחה אוטומטית לקונים (off = אני מציע ואתה מאשר בכפתור)
/fb on|off קריאת הודעות בפייסבוק
/yad2 on|off קריאת הודעות ביד2
/yad2inbox כתובת, אם עמוד ההודעות ביד2 לא נמצא
/sold מספר_פריט סימון כנמכר"""


def item_keyboard(item_id: int) -> InlineKeyboardMarkup:
    return InlineKeyboardMarkup([
        [Btn("📝 מלא בפייסבוק", callback_data=f"fb:{item_id}"), Btn("📝 מלא ביד2", callback_data=f"y2:{item_id}")],
        [Btn("✅ פרסמתי", callback_data=f"pub:{item_id}"), Btn("💬 קונה חדש", callback_data=f"buy:{item_id}")],
        [Btn("🗑 דחה", callback_data=f"no:{item_id}")],
    ])


def item_text(it: dict) -> str:
    ad, pr = it["data"]["listing"], it["data"]["pricing"]
    parts = [
        f"#{it['id']} {ad['title']}",
        f"מחיר מוצע: {it['price']} ₪ | רצפה פנימית: {it['floor_price']} ₪",
        f"טווח שוק: {pr.get('market_low', '?')}-{pr.get('market_high', '?')} ₪ | ביטחון: {pr.get('confidence')} "
        f"({pr.get('comparables_used', 0)} מקבילות)",
        pr.get("reasoning", ""),
    ]
    if pr.get("comparable_links"):
        parts.append("מקבילות: " + " ".join(pr["comparable_links"][:3]))
    if pr.get("search_problems"):
        parts.append("⚠️ " + " | ".join(pr["search_problems"]))
    q = it["data"]["item"].get("needs_clarification") or []
    if q:
        parts.append("❓ כדאי לברר: " + "; ".join(q))
    parts += ["", ad["description"]]
    return "\n".join(p for p in parts if p is not None)


def handoff_text(buyer: str, item_id: int, out: dict) -> str:
    price = f" ב-{out['counter_price']} ₪" if out.get("counter_price") else ""
    method = {"bit": "ביט", "paybox": "פייבוקס", "cash": "מזומן באיסוף"}.get(out.get("payment_method") or "", "")
    pay = f" תשלום: {method}." if method else ""
    return (f"🔔 {buyer} מוכן לקנות את #{item_id}{price}.{pay} מכאן אתה: תיאום איסוף.\n"
            "כסף נחשב רק כשאתה רואה אותו באפליקציה שלך, לא צילום מסך. כשהגיע לחץ \"שולם\".")


def paid_kb(item_id: int) -> InlineKeyboardMarkup:
    return InlineKeyboardMarkup([[Btn("💰 שולם", callback_data=f"paid:{item_id}"),
                                  Btn("🎉 נמסר ונמכר", callback_data=f"sold:{item_id}")]])


def build_app(cfg: Config) -> Application:
    llm, db = LLM(cfg.anthropic_key, cfg.model), DB(cfg.data_dir / "agent.db")
    browser = Browser(cfg.data_dir / "browser_profile")
    def yad2_inbox() -> str:
        return db.setting("yad2_inbox", yad2_chat.DEFAULT_INBOX)

    filled_pages: dict[str, object] = {}  # "fb:3" -> דף טופס מלא שממתין לאישור פרסום
    pending_sends: dict[str, dict] = {}  # thread id -> תשובה שממתינה לאישור

    async def notify(text: str, kb: InlineKeyboardMarkup | None = None):
        await app.bot.send_message(cfg.owner_id, text[:4000], reply_markup=kb)

    async def do_send(tid: str) -> str:
        p = pending_sends.pop(tid, None)
        if not p:
            return "אין תשובה ממתינה לשיחה הזו."
        async with browser.lock:
            if tid.startswith("y2:"):
                err = await yad2_chat.send(browser, yad2_inbox(), p["href"], p.get("buyer_name", ""), p["reply"])
            else:
                err = await messenger.send(browser, p["href"], p["reply"])
        if err:
            pending_sends[tid] = p
            return f"השליחה ל{p['label']} נכשלה: {err}"
        db.add_message(p["item_id"], p["buyer"], "out", p["reply"], channel="yad2" if tid.startswith("y2:") else "facebook")
        return f"✅ נשלח ל{p['label']}: {p['reply']}"

    async def handle_thread(t: dict):
        incoming = messenger.new_incoming(t.get("messages") or [])
        row = db.get_thread(t["id"])
        if not incoming or (row and row["last_in"] == incoming):
            return
        db.upsert_thread(t["id"], href=t["href"], last_in=incoming)
        row = db.get_thread(t["id"])
        label = t["preview"][:30] or "קונה"
        if row["paused"]:
            await notify(f"📩 הודעה חדשה מ{label} (השיחה בטיפולך):\n{incoming}",
                         InlineKeyboardMarkup([[Btn("▶️ החזר לטיפול הבוט", callback_data=f"resume:{t['id']}")]]))
            return
        open_items = [i for i in db.open_items() if i["status"] != "handoff"]
        item_id = row["item_id"] or messenger.match_item(t["header"], open_items)
        if not item_id:
            kb = [[Btn(f"#{i['id']} {i['data']['listing']['title'][:30]}", callback_data=f"map:{t['id']}:{i['id']}")]
                  for i in open_items[:8]]
            await notify(f"📩 {label} כתב: {incoming}\nלאיזה פריט זה שייך?", InlineKeyboardMarkup(kb) if kb else None)
            return
        db.upsert_thread(t["id"], item_id=item_id)
        it = db.get_item(item_id)
        buyer = t["id"] if t["id"].startswith("y2:") else f"fb:{t['id']}"
        out = await asyncio.to_thread(negotiator.respond, llm, it, db.history(item_id, buyer), incoming)
        db.add_message(item_id, buyer, "in", incoming, channel="yad2" if buyer.startswith("y2:") else "facebook")
        if it["status"] in ("draft", "ready", "published"):
            db.update_item(item_id, status="negotiating")
        action, reply = out["action"], (out.get("reply") or "").strip()
        head = f"💬 {label} (#{item_id}): {incoming}"
        if action == "ignore":
            await notify(f"{head}\nלא עניתי: {out.get('reason', '')}")
            return
        if reply:
            pending_sends[t["id"]] = {"href": t["href"], "reply": reply, "item_id": item_id, "buyer": buyer, "label": label,
                                      "buyer_name": t.get("buyer_name", "")}
        if action == "escalate":
            db.upsert_thread(t["id"], paused=1)
            kb = [[Btn("▶️ החזר לטיפול הבוט", callback_data=f"resume:{t['id']}")]]
            if reply:
                kb.insert(0, [Btn("📤 שלח את ההצעה", callback_data=f"send:{t['id']}")])
            await notify(f"{head}\n⚠️ עצרתי, צריך אותך: {out.get('reason', '')}" + (f"\nהצעה: {reply}" if reply else ""),
                         InlineKeyboardMarkup(kb))
            return
        if reply and db.setting("autosend", "on") == "on":
            await notify(f"{head}\n" + await do_send(t["id"]))
        elif reply:
            await notify(f"{head}\nתשובה מוצעת: {reply}",
                         InlineKeyboardMarkup([[Btn("📤 שלח", callback_data=f"send:{t['id']}")]]))
        if action == "handoff":
            db.upsert_thread(t["id"], paused=1)
            db.update_item(item_id, status="handoff")
            await notify(handoff_text(label, item_id, out), paid_kb(item_id))

    async def messenger_loop():
        await asyncio.sleep(30)
        last_problem = None
        while True:
            try:
                hour = time.localtime().tm_hour
                quiet = hour >= QUIET_HOURS[0] or hour < QUIET_HOURS[1]
                active = any(i["status"] in ("published", "negotiating") for i in db.open_items())
                if active and not quiet:
                    threads, problems = [], []
                    if db.setting("fb", "on") == "on":
                        async with browser.lock:
                            fb_threads, problem = await messenger.read_threads(browser)
                        threads += fb_threads
                        if problem:
                            problems.append(f"פייסבוק: {problem}")
                    if db.setting("yad2", "on") == "on":
                        async with browser.lock:
                            y2_threads, problem = await yad2_chat.read_threads(browser, llm, yad2_inbox())
                        threads += y2_threads
                        if problem:
                            problems.append(problem)
                    problem = " | ".join(problems) or None
                    if problem and problem != last_problem:
                        await notify(f"⚠️ {problem}")
                    last_problem = problem
                    for t in threads:
                        try:
                            await handle_thread(t)
                        except Exception:  # noqa: BLE001
                            log.exception("thread handling failed")
            except Exception:  # noqa: BLE001
                log.exception("messenger loop failed")
            await asyncio.sleep(random.uniform(0.75, 1.25) * POLL_MINUTES * 60)

    tasks: list[asyncio.Task] = []

    async def on_startup(_):
        tasks.append(asyncio.get_running_loop().create_task(messenger_loop()))

    async def on_shutdown(_):
        for t in tasks:
            t.cancel()
        await browser.close()

    app = Application.builder().token(cfg.telegram_token).post_init(on_startup).post_shutdown(on_shutdown).build()
    owner = filters.User(user_id=cfg.owner_id)
    pending: dict[int, dict] = {}  # chat_id -> {photos, notes, task}
    state: dict = {"await_buyer_for": None, "active": None}  # active = (item_id, buyer)

    async def start(update: Update, _):
        await update.message.reply_text(HELP)

    async def login(update: Update, _):
        try:
            for url in ("https://www.facebook.com/", "https://www.yad2.co.il/"):
                page = await browser.new_page()
                await page.goto(url, wait_until="domcontentloaded")
        except BrowserError as e:
            await update.message.reply_text(str(e))
            return
        await update.message.reply_text(
            "פתחתי חלון דפדפן עם פייסבוק ויד2. התחבר לשניהם פעם אחת (בפייסבוק סמן 'זכור אותי'). "
            "החיבור נשמר בפרופיל של הבוט. אני לא רואה ולא שומר את הסיסמה."
        )

    async def flush(chat_id: int, ctx: ContextTypes.DEFAULT_TYPE):
        await asyncio.sleep(ALBUM_WAIT_SECONDS)
        batch = pending.pop(chat_id, None)
        if not batch:
            return
        n = len(batch["photos"])
        await ctx.bot.send_message(chat_id, f"קיבלתי {n} תמונות. מזהה פריטים, בודק מחירי שוק ומעצב (2-4 דקות)...")
        loop = asyncio.get_running_loop()

        def comparables(item: dict) -> dict:
            q = market.search_query(item)
            if not (MARKET_SEARCH and q):
                return {"comparables": [], "problems": ["חיפוש מחירי שוק כבוי"]}
            fut = asyncio.run_coroutine_threadsafe(market.find_comparables(browser, q), loop)
            try:
                return fut.result(timeout=300)
            except Exception as e:  # noqa: BLE001
                return {"comparables": [], "problems": [f"חיפוש מחירים נכשל: {e}"]}

        out_dir = cfg.data_dir / "images" / time.strftime("%Y%m%d-%H%M%S")
        try:
            ids = await asyncio.to_thread(
                process_photos, llm, db, batch["photos"], out_dir, batch["notes"], comparables
            )
        except Exception as e:  # noqa: BLE001
            log.exception("processing failed")
            await ctx.bot.send_message(chat_id, f"נכשלתי בעיבוד: {e}")
            return
        if not ids:
            await ctx.bot.send_message(chat_id, "לא זיהיתי פריט למכירה בתמונות. נסה צילום ברור יותר.")
        for item_id in ids:
            it = db.get_item(item_id)
            imgs = it["data"]["images"]
            if imgs:
                await ctx.bot.send_photo(chat_id, Path(imgs[0]).read_bytes())
            await ctx.bot.send_message(chat_id, item_text(it)[:4000], reply_markup=item_keyboard(item_id))

    async def on_photo(update: Update, ctx: ContextTypes.DEFAULT_TYPE):
        chat_id = update.effective_chat.id
        tmp = Path(tempfile.mkdtemp(prefix="sh_"))
        tg_file = await update.message.photo[-1].get_file()
        path = tmp / f"{update.message.message_id}.jpg"
        await tg_file.download_to_drive(path)
        batch = pending.setdefault(chat_id, {"photos": [], "notes": "", "task": None})
        batch["photos"].append(path)
        if update.message.caption:
            batch["notes"] += update.message.caption + "\n"
        if batch["task"]:
            batch["task"].cancel()
        batch["task"] = asyncio.create_task(flush(chat_id, ctx))

    async def fill_platform(q, it: dict, module):
        await q.message.reply_text("פותח את הדפדפן וממלא את הטופס שלב אחרי שלב (1-3 דקות). אל תיגע בחלון עד שאסיים...")
        imgs = [str(Path(p).resolve()) for p in it["data"]["images"]][:10]
        try:
            async with browser.lock:
                res = await module.fill(browser, llm, it, imgs)
        except BrowserError as e:
            await q.message.reply_text(str(e))
            return
        except Exception as e:  # noqa: BLE001
            log.exception("fill failed")
            await q.message.reply_text(f"המילוי נכשל ({type(e).__name__}). אפשר להעתיק את הטקסט מהכרטיס ולפרסם ידנית.")
            return
        db.update_item(it["id"], status="ready")
        key = f"{'fb' if module is facebook else 'y2'}:{it['id']}"
        kb = None
        if res.complete and res.page is not None:
            filled_pages[key] = res.page
            kb = InlineKeyboardMarkup([[Btn("🚀 פרסם", callback_data=f"go:{key}")]])
        await q.message.reply_text(res.summary()[:4000], reply_markup=kb)
        if not res.complete:  # נתקע: הטקסט מוכן להעתקה
            ad = it["data"]["listing"]
            await q.message.reply_text(ad["title"])
            await q.message.reply_text(ad["description"])

    async def on_button(update: Update, _):
        q = update.callback_query
        if q.from_user.id != cfg.owner_id:
            await q.answer()
            return
        await q.answer()
        action, _, rest = q.data.partition(":")
        if action == "go":
            page = filled_pages.get(rest)
            await q.edit_message_reply_markup(None)
            async with browser.lock:
                err = await publish.click_publish(page)
            if err:
                await q.message.reply_text(f"לא פרסמתי: {err}")
                return
            filled_pages.pop(rest, None)
            item_id = int(rest.split(":")[1])
            db.update_item(item_id, status="published")
            where = "בפייסבוק" if rest.startswith("fb") else "ביד2"
            await q.message.reply_text(f"🚀 #{item_id} פורסם {where}. מעכשיו אני עונה לקונים לבד ומעדכן אותך.")
            return
        if action in ("send", "resume", "map"):
            tid, _, extra = rest.partition(":")
            if action == "send":
                await q.message.reply_text(await do_send(tid))
            elif action == "resume":
                db.upsert_thread(tid, paused=0, last_in=None)
                await q.message.reply_text("הבוט חוזר לטפל בשיחה. ההודעה האחרונה תיענה בסבב הבא.")
            else:
                db.upsert_thread(tid, item_id=int(extra), last_in=None)
                await q.message.reply_text(f"שייכתי לפריט #{extra}. אענה בסבב הבא (עד כמה דקות).")
            return
        if action == "chat":
            item_id, _, buyer = rest.partition(":")
            state["active"] = (int(item_id), buyer)
            await q.message.reply_text(f"שיחה פעילה: {buyer} על פריט #{item_id}. הדבק את ההודעה שלו.")
            return
        item_id = int(rest)
        it = db.get_item(item_id)
        if not it:
            await q.message.reply_text("לא מצאתי את הפריט.")
            return
        if action == "fb":
            await fill_platform(q, it, facebook)
        elif action == "y2":
            await fill_platform(q, it, yad2)
        elif action == "pub":
            db.update_item(item_id, status="published")
            await q.message.reply_text(f"מעולה, #{item_id} מסומן כמפורסם. כשקונה פונה, לחץ '💬 קונה חדש'.")
        elif action == "buy":
            state["await_buyer_for"] = item_id
            await q.message.reply_text("איך לקרוא לקונה? (שם או כינוי קצר, למשל 'דני פייסבוק')")
        elif action == "paid":
            db.update_item(item_id, status="paid")
            await q.message.reply_text(f"💰 #{item_id} סומן כשולם. אחרי האיסוף לחץ \"נמסר ונמכר\".")
        elif action == "sold":
            db.update_item(item_id, status="sold")
            if state["active"] and state["active"][0] == item_id:
                state["active"] = None
            await q.message.reply_text(f"🎉 #{item_id} נמכר! סגרתי את הפריט.")
        elif action == "no":
            db.update_item(item_id, status="archived")
            await q.edit_message_reply_markup(None)
            await q.message.reply_text("נדחה והועבר לארכיון.")

    async def on_text(update: Update, _):
        text = update.message.text.strip()
        if state["await_buyer_for"] is not None:
            buyer = text[:20].replace(":", " ")
            state["active"] = (state["await_buyer_for"], buyer)
            state["await_buyer_for"] = None
            await update.message.reply_text(f"שיחה חדשה עם {buyer}. הדבק כאן את ההודעה שלו (אפשר כמה ביחד).")
            return
        if not state["active"]:
            await update.message.reply_text("אין שיחה פעילה. שלח תמונות למודעה חדשה, או /chats לבחירת קונה.\n\n" + HELP)
            return
        item_id, buyer = state["active"]
        it = db.get_item(item_id)
        history = db.history(item_id, buyer)
        try:
            out = await asyncio.to_thread(negotiator.respond, llm, it, history, text)
        except Exception as e:  # noqa: BLE001
            log.exception("negotiation failed")
            await update.message.reply_text(f"נכשלתי בניסוח תשובה: {e}")
            return
        db.add_message(item_id, buyer, "in", text)
        action, reply = out["action"], (out.get("reply") or "").strip()
        if it["status"] in ("draft", "ready", "published"):
            db.update_item(item_id, status="negotiating")
        if action == "ignore":
            await update.message.reply_text(f"לא הייתי עונה. {out.get('reason', '')}")
            return
        if action == "escalate":
            await update.message.reply_text(f"⚠️ צריך החלטה שלך: {out.get('reason', '')}")
        if reply:
            db.add_message(item_id, buyer, "out", reply)
            await update.message.reply_text(f"תשובה ל{buyer} (העתק ושלח):")
            await update.message.reply_text(reply)
        if action == "handoff":
            db.update_item(item_id, status="handoff")
            await update.message.reply_text(handoff_text(buyer, item_id, out), reply_markup=paid_kb(item_id))

    async def items_cmd(update: Update, _):
        its = db.open_items()
        if not its:
            await update.message.reply_text("אין פריטים פעילים.")
            return
        lines = [f"#{i['id']} {i['data']['listing']['title']} | {i['price']} ₪ | {i['status']}" for i in its]
        await update.message.reply_text("\n".join(lines))

    async def chats_cmd(update: Update, _):
        rows = db.conn.execute(
            "SELECT DISTINCT m.item_id, m.buyer FROM messages m JOIN items i ON i.id=m.item_id "
            "WHERE i.status IN ('negotiating','handoff','published') ORDER BY m.id DESC LIMIT 20"
        ).fetchall()
        if not rows:
            await update.message.reply_text("אין שיחות פתוחות.")
            return
        kb = [[Btn(f"#{r[0]} {r[1]}", callback_data=f"chat:{r[0]}:{r[1]}")] for r in rows]
        await update.message.reply_text("בחר שיחה:", reply_markup=InlineKeyboardMarkup(kb))

    async def price_cmd(update: Update, ctx: ContextTypes.DEFAULT_TYPE):
        try:
            item_id, price, *floor = (int(a) for a in ctx.args)
        except ValueError:
            await update.message.reply_text("שימוש: /price מספר_פריט מחיר [רצפה]")
            return
        db.update_item(item_id, price=price, **({"floor_price": floor[0]} if floor else {}))
        await update.message.reply_text(f"עודכן: #{item_id} {price} ₪" + (f", רצפה {floor[0]} ₪" if floor else ""))

    async def sold_cmd(update: Update, ctx: ContextTypes.DEFAULT_TYPE):
        if not ctx.args or not ctx.args[0].isdigit():
            await update.message.reply_text("שימוש: /sold מספר_פריט")
            return
        db.update_item(int(ctx.args[0]), status="sold")
        if state["active"] and state["active"][0] == int(ctx.args[0]):
            state["active"] = None
        await update.message.reply_text("🎉 נמכר! סגרתי את הפריט.")

    async def toggle_cmd(update: Update, ctx: ContextTypes.DEFAULT_TYPE):
        key = update.message.text.split()[0].lstrip("/").split("@")[0]
        if not ctx.args or ctx.args[0] not in ("on", "off"):
            await update.message.reply_text(f"מצב נוכחי: {db.setting(key, 'on')}. שימוש: /{key} on|off")
            return
        db.set_setting(key, ctx.args[0])
        await update.message.reply_text(f"{key} = {ctx.args[0]}")

    async def yad2inbox_cmd(update: Update, ctx: ContextTypes.DEFAULT_TYPE):
        if not ctx.args or not ctx.args[0].startswith("https://www.yad2.co.il/"):
            await update.message.reply_text(f"כתובת נוכחית: {yad2_inbox()}\nשימוש: /yad2inbox https://www.yad2.co.il/...")
            return
        db.set_setting("yad2_inbox", ctx.args[0])
        await update.message.reply_text("שמרתי. אקרא משם בסבב הבא.")

    app.add_handler(CommandHandler("yad2inbox", yad2inbox_cmd, filters=owner))
    app.add_handler(CommandHandler(["autosend", "fb", "yad2"], toggle_cmd, filters=owner))
    app.add_handler(CommandHandler(["start", "help"], start, filters=owner))
    app.add_handler(CommandHandler("login", login, filters=owner))
    app.add_handler(CommandHandler("items", items_cmd, filters=owner))
    app.add_handler(CommandHandler("chats", chats_cmd, filters=owner))
    app.add_handler(CommandHandler("price", price_cmd, filters=owner))
    app.add_handler(CommandHandler("sold", sold_cmd, filters=owner))
    app.add_handler(MessageHandler(owner & filters.PHOTO, on_photo))
    app.add_handler(MessageHandler(owner & filters.TEXT & ~filters.COMMAND, on_text))
    app.add_handler(CallbackQueryHandler(on_button))
    return app
