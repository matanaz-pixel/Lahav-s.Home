import json

from .config import prompt
from .llm import LLM

ACTIONS = {"reply", "handoff", "ignore", "escalate"}


def respond(llm: LLM, item: dict, history: list[dict], new_message: str) -> dict:
    """item: שורת פריט מה-DB. history: [{"direction": "in|out", "text": ...}]."""
    d = item["data"]
    payload = {
        "item": d.get("item"),
        "listing": {k: d.get("listing", {}).get(k) for k in ("title", "description")},
        "asking_price": item["price"],
        "floor_price": item["floor_price"],
        "history": [{"from": "buyer" if m["direction"] == "in" else "seller", "text": m["text"]} for m in history],
        "new_message": new_message,
    }
    out = llm.json_call(prompt("negotiator"), json.dumps(payload, ensure_ascii=False), max_tokens=800)
    if out.get("action") not in ACTIONS:
        out["action"] = "escalate"
    cp = out.get("counter_price")
    # רשת ביטחון: לעולם לא מתחת לרצפה, גם אם המודל טעה
    if isinstance(cp, (int, float)) and item["floor_price"] and cp < item["floor_price"]:
        out["counter_price"] = item["floor_price"]
        out["action"] = "escalate"
        out["reason"] = f"המודל הציע מתחת לרצפה ({cp}). עצרתי לבדיקה שלך. " + out.get("reason", "")
    return out
