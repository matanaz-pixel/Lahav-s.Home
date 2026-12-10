import json

from .config import prompt
from .llm import LLM


def suggest_price(llm: LLM, item: dict, comparables: list[dict] | None = None, owner_floor: int | None = None) -> dict:
    payload = {"item": item, "comparables": comparables or [], "owner_floor": owner_floor}
    result = llm.json_call(prompt("pricing"), json.dumps(payload, ensure_ascii=False))
    known = {c["url"] for c in comparables or []}
    result["comparable_links"] = [u for u in result.get("comparable_links", []) if u in known][:5]
    if owner_floor:
        result["floor_price"] = owner_floor
    return result
