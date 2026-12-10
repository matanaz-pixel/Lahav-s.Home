"""ממלאים טופס פרסום ועוצרים. מתן בודק ולוחץ "פרסם" בעצמו. לעולם לא לוחצים פרסום."""
from dataclasses import dataclass, field


@dataclass
class FillResult:
    platform: str
    filled: list[str] = field(default_factory=list)
    missing: list[str] = field(default_factory=list)
    problem: str | None = None

    def summary(self) -> str:
        if self.problem:
            return f"{self.platform}: {self.problem}"
        lines = [f"{self.platform}: מילאתי {', '.join(self.filled) or 'כלום'}."]
        if self.missing:
            lines.append(f"תשלים ידנית: {', '.join(self.missing)}.")
        lines.append('בדוק את הטופס בחלון הדפדפן ולחץ "פרסם" בעצמך, ואז "✅ פרסמתי" כאן.')
        return "\n".join(lines)
