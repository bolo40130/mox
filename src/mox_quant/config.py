from dataclasses import dataclass
from pathlib import Path
import os

from dotenv import load_dotenv

load_dotenv()


@dataclass(frozen=True)
class Settings:
    futures_url: str = os.getenv("MOX_BINANCE_FUTURES_URL", "https://fapi.binance.com").rstrip("/")
    data_dir: Path = Path(os.getenv("MOX_DATA_DIR", "./data"))
    model_dir: Path = Path(os.getenv("MOX_MODEL_DIR", "./models"))
    db_path: Path = Path(os.getenv("MOX_DB_PATH", "./data/mox.sqlite3"))
    http_timeout: float = float(os.getenv("MOX_HTTP_TIMEOUT", "20"))
    max_retries: int = int(os.getenv("MOX_MAX_RETRIES", "4"))
    taker_fee_bps: float = float(os.getenv("MOX_TAKER_FEE_BPS", "5"))
    slippage_bps: float = float(os.getenv("MOX_SLIPPAGE_BPS", "2"))
    news_feeds: tuple[str, ...] = tuple(
        x.strip() for x in os.getenv(
            "MOX_NEWS_FEEDS",
            "https://www.coindesk.com/arc/outboundfeeds/rss/,https://cointelegraph.com/rss",
        ).split(",") if x.strip()
    )


settings = Settings()
