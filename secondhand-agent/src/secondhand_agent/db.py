import json
import sqlite3
from pathlib import Path

STATUSES = ("draft", "ready", "awaiting_approval", "published", "negotiating", "handoff", "paid", "sold", "archived")

SCHEMA = """
CREATE TABLE IF NOT EXISTS items(
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  status TEXT NOT NULL DEFAULT 'draft',
  data TEXT NOT NULL,           -- JSON: פרטי פריט, תמונות, מודעה, תמחור
  price INTEGER, floor_price INTEGER,
  created_at TEXT DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE IF NOT EXISTS messages(
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  item_id INTEGER NOT NULL REFERENCES items(id),
  channel TEXT, buyer TEXT, direction TEXT, text TEXT,
  created_at TEXT DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE IF NOT EXISTS fb_threads(
  id TEXT PRIMARY KEY, href TEXT, item_id INTEGER, last_in TEXT, paused INTEGER DEFAULT 0
);
CREATE TABLE IF NOT EXISTS settings(key TEXT PRIMARY KEY, value TEXT);
"""


class DB:
    def __init__(self, path: Path):
        self.conn = sqlite3.connect(path, check_same_thread=False)
        self.conn.executescript(SCHEMA)

    def add_item(self, data: dict, price: int | None, floor: int | None) -> int:
        cur = self.conn.execute(
            "INSERT INTO items(status,data,price,floor_price) VALUES('awaiting_approval',?,?,?)",
            (json.dumps(data, ensure_ascii=False), price, floor),
        )
        self.conn.commit()
        return cur.lastrowid

    def set_status(self, item_id: int, status: str) -> None:
        if status not in STATUSES:
            raise ValueError(status)
        self.conn.execute("UPDATE items SET status=? WHERE id=?", (status, item_id))
        self.conn.commit()

    def get_item(self, item_id: int) -> dict | None:
        r = self.conn.execute("SELECT id,status,data,price,floor_price FROM items WHERE id=?", (item_id,)).fetchone()
        if not r:
            return None
        return {"id": r[0], "status": r[1], "data": json.loads(r[2]), "price": r[3], "floor_price": r[4]}

    def update_item(self, item_id: int, **fields) -> None:
        allowed = {"price", "floor_price", "status"}
        sets = {k: v for k, v in fields.items() if k in allowed}
        if "status" in sets and sets["status"] not in STATUSES:
            raise ValueError(sets["status"])
        if sets:
            cols = ", ".join(f"{k}=?" for k in sets)
            self.conn.execute(f"UPDATE items SET {cols} WHERE id=?", (*sets.values(), item_id))
            self.conn.commit()

    def add_message(self, item_id: int, buyer: str, direction: str, text: str, channel: str = "manual") -> None:
        self.conn.execute(
            "INSERT INTO messages(item_id,channel,buyer,direction,text) VALUES(?,?,?,?,?)",
            (item_id, channel, buyer, direction, text),
        )
        self.conn.commit()

    def history(self, item_id: int, buyer: str) -> list[dict]:
        rows = self.conn.execute(
            "SELECT direction,text FROM messages WHERE item_id=? AND buyer=? ORDER BY id", (item_id, buyer)
        ).fetchall()
        return [{"direction": r[0], "text": r[1]} for r in rows]

    def open_items(self) -> list[dict]:
        rows = self.conn.execute(
            "SELECT id FROM items WHERE status IN ('ready','published','negotiating','handoff','paid') ORDER BY id DESC"
        ).fetchall()
        return [self.get_item(r[0]) for r in rows]

    def get_thread(self, tid: str) -> dict | None:
        r = self.conn.execute("SELECT id,href,item_id,last_in,paused FROM fb_threads WHERE id=?", (tid,)).fetchone()
        return dict(zip(("id", "href", "item_id", "last_in", "paused"), r)) if r else None

    def upsert_thread(self, tid: str, **f) -> None:
        cur = self.get_thread(tid) or {"id": tid, "href": None, "item_id": None, "last_in": None, "paused": 0}
        cur.update({k: v for k, v in f.items() if k in cur})
        self.conn.execute(
            "INSERT OR REPLACE INTO fb_threads(id,href,item_id,last_in,paused) VALUES(?,?,?,?,?)",
            (cur["id"], cur["href"], cur["item_id"], cur["last_in"], cur["paused"]),
        )
        self.conn.commit()

    def setting(self, key: str, default: str = "") -> str:
        r = self.conn.execute("SELECT value FROM settings WHERE key=?", (key,)).fetchone()
        return r[0] if r else default

    def set_setting(self, key: str, value: str) -> None:
        self.conn.execute("INSERT OR REPLACE INTO settings(key,value) VALUES(?,?)", (key, value))
        self.conn.commit()
