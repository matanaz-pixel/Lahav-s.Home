from secondhand_agent import market, messenger, negotiator
from secondhand_agent.db import DB


def test_parse_price():
    assert market.parse_price("כיסא עץ ₪350 חולון") == 350
    assert market.parse_price("1,200 ₪ · תל אביב") == 1200
    assert market.parse_price("בלי מחיר") is None


def test_clean_cards_dedup_and_price():
    raw = [
        {"text": "שולחן ₪300", "href": "https://x/item/1?ref=a"},
        {"text": "שולחן ₪300", "href": "https://x/item/1?ref=b"},
        {"text": "ללא מחיר", "href": "https://x/item/2"},
    ]
    out = market.clean_cards(raw, "yad2")
    assert len(out) == 1 and out[0]["url"] == "https://x/item/1" and out[0]["price"] == 300


def test_new_incoming():
    msgs = [{"text": "היי", "mine": False}, {"text": "שלום", "mine": True},
            {"text": "עדיין זמין?", "mine": False}, {"text": "250?", "mine": False}]
    assert messenger.new_incoming(msgs) == "עדיין זמין?\n250?"
    assert messenger.new_incoming(msgs + [{"text": "כן", "mine": True}]) is None


def test_match_item():
    items = [{"id": 1, "data": {"listing": {"title": "כיסא משרדי ארגונומי"}}},
             {"id": 2, "data": {"listing": {"title": "אופניים לילדים 16 אינץ'"}}}]
    assert messenger.match_item("דני · אופניים לילדים 16 · עדיין רלוונטי?", items) == 2
    assert messenger.match_item("שלום", items) is None
    assert messenger.thread_id("https://www.facebook.com/messages/t/123456/?x=1") == "123456"


class FakeLLM:
    def __init__(self, out):
        self.out = out

    def json_call(self, *a, **k):
        return dict(self.out)


def _item():
    return {"id": 1, "price": 400, "floor_price": 320, "status": "published",
            "data": {"item": {"name": "כיסא"}, "listing": {"title": "כיסא", "description": "..."}}}


def test_negotiator_never_below_floor():
    out = negotiator.respond(FakeLLM({"reply": "יאללה 250", "action": "reply", "counter_price": 250}), _item(), [], "250?")
    assert out["action"] == "escalate" and out["counter_price"] == 320


def test_negotiator_bad_action_escalates():
    out = negotiator.respond(FakeLLM({"reply": "x", "action": "sell_now"}), _item(), [], "hi")
    assert out["action"] == "escalate"


def test_db_threads_and_messages(tmp_path):
    db = DB(tmp_path / "t.db")
    i = db.add_item({"listing": {"title": "t"}}, 100, 80)
    db.add_message(i, "fb:1", "in", "היי")
    db.add_message(i, "fb:1", "out", "שלום")
    assert [m["direction"] for m in db.history(i, "fb:1")] == ["in", "out"]
    db.upsert_thread("1", href="h", last_in="היי")
    db.upsert_thread("1", paused=1)
    assert db.get_thread("1") == {"id": "1", "href": "h", "item_id": None, "last_in": "היי", "paused": 1}
    assert db.setting("autosend", "off") == "off"
    db.set_setting("autosend", "on")
    assert db.setting("autosend") == "on"
    db.update_item(i, status="published", price=90)
    assert db.get_item(i)["price"] == 90 and len(db.open_items()) == 1


def test_payment_link_appended(monkeypatch):
    monkeypatch.setenv("PAYMENT_BIT", "https://bit.example/pay")
    monkeypatch.delenv("PAYMENT_PAYBOX", raising=False)
    out = negotiator.respond(FakeLLM({"reply": "מעולה, שולח קישור", "action": "handoff",
                                      "payment_method": "bit", "counter_price": 380}), _item(), [], "ביט")
    assert out["reply"].endswith("לתשלום בביט: https://bit.example/pay")
    out = negotiator.respond(FakeLLM({"reply": "מעולה", "action": "handoff", "payment_method": "paybox"}), _item(), [], "פייבוקס")
    assert "http" not in out["reply"]  # פייבוקס לא הוגדר: לא ממציאים קישור
