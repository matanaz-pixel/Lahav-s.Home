import logging

from ..browser import human_pause

log = logging.getLogger(__name__)


async def _first_visible(page, locators):
    for loc in locators:
        try:
            loc = loc.first
            if await loc.count() and await loc.is_visible():
                return loc
        except Exception:  # noqa: BLE001
            continue
    return None


async def fill_field(page, names: list[str], value: str) -> bool:
    """ממלא שדה לפי תווית, placeholder או aria-label (עברית ואנגלית)."""
    locators = []
    for n in names:
        locators += [
            page.get_by_label(n, exact=False),
            page.get_by_placeholder(n, exact=False),
            page.locator(f'[aria-label*="{n}"]'),
        ]
    loc = await _first_visible(page, locators)
    if loc is None:
        return False
    await loc.click()
    await human_pause(0.3, 0.8)
    try:
        await loc.fill("")
    except Exception:  # noqa: BLE001 - contenteditable
        pass
    await loc.type(value, delay=35)
    await human_pause()
    return True


async def upload_photos(page, paths: list[str]) -> bool:
    inp = page.locator('input[type="file"]')
    if not await inp.count():
        return False
    try:
        await inp.first.set_input_files(paths)
        await human_pause(2, 4)
        return True
    except Exception:  # noqa: BLE001
        log.exception("photo upload failed")
        return False
