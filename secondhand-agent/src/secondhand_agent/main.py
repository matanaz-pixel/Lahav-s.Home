import logging

from .bot import build_app
from .config import load_config


def main():
    logging.basicConfig(format="%(asctime)s %(levelname)s %(name)s: %(message)s", level=logging.INFO)
    logging.getLogger("httpx").setLevel(logging.WARNING)
    cfg = load_config()
    logging.getLogger(__name__).info("Bot starting (owner id %s)", cfg.owner_id)
    build_app(cfg).run_polling()


if __name__ == "__main__":
    main()
