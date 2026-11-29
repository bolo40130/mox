from __future__ import annotations

from datetime import datetime, timedelta, timezone

from mox_quant.providers.binance import BinanceFuturesClient
from mox_quant.providers.news import fetch_news
from mox_quant.storage import MarketStore


def refresh_context(symbol: str, store: MarketStore) -> dict:
    """Best-effort refresh of recent funding, OI and news; cached data remains usable offline."""
    client = BinanceFuturesClient()
    now = datetime.now(timezone.utc)
    funding_start = int((now - timedelta(days=3)).timestamp() * 1000)
    oi_start = int((now - timedelta(days=1)).timestamp() * 1000)
    result = {"funding_rows": 0, "open_interest_rows": 0, "news_rows": 0, "warnings": []}
    try:
        funding = client.fetch_funding(symbol, funding_start)
        result["funding_rows"] = store.upsert_funding(symbol, funding)
    except Exception as exc:
        result["warnings"].append(f"funding refresh failed: {exc}")
    try:
        oi = client.fetch_open_interest_history(symbol, "5m", oi_start)
        result["open_interest_rows"] = store.upsert_open_interest(symbol, "5m", oi)
    except Exception as exc:
        result["warnings"].append(f"open-interest refresh failed: {exc}")
    try:
        news = fetch_news()
        result["news_rows"] = store.upsert_news(news)
    except Exception as exc:
        result["warnings"].append(f"news refresh failed: {exc}")
    return result
