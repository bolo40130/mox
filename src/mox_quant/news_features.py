from __future__ import annotations

import json

import pandas as pd


def merge_news_features(candles: pd.DataFrame, news: pd.DataFrame, symbol: str) -> pd.DataFrame:
    """Attach only published news available by each candle timestamp."""
    result = candles.copy().sort_values("open_time").reset_index(drop=True)
    if result.empty:
        return result
    result["open_time"] = pd.to_datetime(result["open_time"], utc=True)
    prefix = symbol.replace("USDT", "").lower()
    columns = [
        f"news_count_1h_{prefix}", f"news_count_24h_{prefix}",
        f"news_sentiment_1h_{prefix}", f"news_sentiment_24h_{prefix}",
    ]
    if news.empty or "published_at" not in news:
        for column in columns:
            result[column] = 0.0
        return result

    events = news.copy()
    events["published_at"] = pd.to_datetime(events["published_at"], utc=True, errors="coerce")
    events = events.dropna(subset=["published_at"])
    if "assets_json" in events:
        def relevant(raw):
            try:
                assets = json.loads(raw) if isinstance(raw, str) else []
            except (TypeError, ValueError):
                assets = []
            return not assets or prefix.upper() in assets
        events = events[events["assets_json"].map(relevant)]
    elif "assets" in events:
        events = events[events["assets"].map(
            lambda assets: not assets or prefix.upper() in assets
        )]
    if events.empty:
        for column in columns:
            result[column] = 0.0
        return result

    events["sentiment_score"] = pd.to_numeric(events["sentiment_score"], errors="coerce").fillna(0)
    events = events.sort_values("published_at").set_index("published_at")
    # Time-based rolling windows count only items published at or before each candle.
    count_1h = events["sentiment_score"].rolling("1h").count()
    count_24h = events["sentiment_score"].rolling("24h").count()
    mean_1h = events["sentiment_score"].rolling("1h").mean()
    mean_24h = events["sentiment_score"].rolling("24h").mean()
    aggregates = pd.DataFrame({
        "published_at": events.index,
        columns[0]: count_1h.to_numpy(),
        columns[1]: count_24h.to_numpy(),
        columns[2]: mean_1h.to_numpy(),
        columns[3]: mean_24h.to_numpy(),
    }).sort_values("published_at")
    result = pd.merge_asof(
        result, aggregates, left_on="open_time", right_on="published_at",
        direction="backward", allow_exact_matches=True,
    ).drop(columns=["published_at"], errors="ignore")
    result[columns] = result[columns].fillna(0.0)
    return result
