"""ממלאים טופס פרסום ועוצרים. מתן בודק ולוחץ "פרסם" בעצמו. לעולם לא לוחצים פרסום."""
import os
from dataclasses import dataclass, field


@dataclass
class FillResult:
    platform: str
    filled: list[str] = field(default_factory=list)
    missing: list[str] = field(default_factory=list)
    problem: str | None = None
    status: str = "done"  # done | stuck | max_steps
    notes: list[str] = field(default_factory=list)
    page: object = field(default=None, repr=False)  # הדף הפתוח, לפרסום מטלגרם

    @property
    def complete(self) -> bool:
        return not self.problem and self.status == "done"

    def summary(self) -> str:
        if self.problem:
            return f"{self.platform}: {self.problem}"
        lines = []
        if self.filled:
            lines.append(f"{self.platform}: מילאתי {', '.join(self.filled)}.")
        if self.notes:
            lines.append("מה עשיתי: " + " ← ".join(self.notes[-6:]))
        if self.missing:
            lines.append(f"תשלים ידנית: {', '.join(self.missing)}.")
        if self.status == "done":
            lines.append('הגעתי לשלב הפרסום ועצרתי. לחץ "🚀 פרסם" כאן כדי לפרסם, או בדוק קודם בחלון הדפדפן.')
        else:
            lines.append("נעצרתי באמצע הטופס. השלם בחלון הדפדפן מהמקום שעצרתי, ואז לחץ \"פרסם\".")
        return "\n".join(lines)


def goal_for(it: dict, platform: str) -> dict:
    d = it["data"]
    item, ad = d.get("item", {}), d.get("listing", {})
    return {
        "platform": platform,
        "title": ad.get("title"),
        "description": ad.get("description"),
        "price": it["price"],
        "item_name": item.get("name"),
        "brand_model": item.get("brand_model"),
        "category_hint": item.get("category"),
        "condition": item.get("condition"),
        "city": os.getenv("SELLER_CITY", ""),
        "owner_notes": d.get("notes", ""),
        "photos": len(d.get("images", [])),
    }
