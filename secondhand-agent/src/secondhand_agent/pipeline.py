from collections.abc import Callable
from pathlib import Path

import logging

from . import images, pricing, listing, studio, vision
from .db import DB
from .llm import LLM

log = logging.getLogger(__name__)


def process_photos(
    llm: LLM, db: DB, photos: list[Path], out_dir: Path, notes: str = "",
    comparables_fn: Callable[[dict], dict] | None = None,
) -> list[int]:
    """תמונות → פריטים → תמונות משופרות → מחיר → מודעה → נשמר ממתין לאישור."""
    detected = vision.detect_items(llm, photos)
    ids = []
    for n, item in enumerate(detected):
        idxs = [i for i in item.get("image_indexes", []) if 0 <= i < len(photos)]
        enhanced = [str(images.enhance(photos[i], out_dir / f"item{n}_{i}.jpg")) for i in idxs]
        market = comparables_fn(item) if comparables_fn else {"comparables": [], "problems": []}
        price_info = pricing.suggest_price(llm, item, market["comparables"])
        price_info["search_problems"] = market["problems"]
        price = int(price_info["recommended_price"])
        ad = listing.write_listing(llm, item, price, notes)
        best = item.get("best_image_index")
        best = best if best in idxs else (idxs[0] if idxs else None)
        if best is not None:
            try:
                hl = (ad.get("highlights") or [])[:3]
                hero = studio.make_studio_image(photos[best], out_dir / f"item{n}_studio.jpg", ad["title"], hl)
                enhanced.insert(0, str(hero))
            except Exception:  # noqa: BLE001 - אם הסטודיו נכשל ממשיכים עם תמונות משופרות
                log.exception("studio image failed for item %s", n)
        data = {"item": item, "images": enhanced, "pricing": price_info, "listing": ad, "notes": notes}
        ids.append(db.add_item(data, price, int(price_info["floor_price"])))
    return ids
