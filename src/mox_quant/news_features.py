from __future__ import annotations

import json

import numpy as np
import pandas as pd


def merge_news_features(candles: pd.DataFrame, news: pd.DataFrame, symbol: str) -> pd.DataFrame:
    """Attach rolling news aggregates using only headlines published by each candle time."""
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
        result[columns] = 0.0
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
        result[columns] = 0.0
        return result

    if "sentiment_score" not in events:
        events["sentiment_score"] = 0.0
    events["sentiment_score"] = pd.to_numeric(
        events["sentiment_score"], errors="coerce"
    ).fillna(0)
    dedupe_columns = ["published_at", "title"] if "title" in events else ["published_at"]
    events = events.sort_values("published_at").drop_duplicates(dedupe_columns)
    event_ns = events["published_at"].astype("int64").to_numpy()
    scores = events["sentiment_score"].to_numpy(dtype=float)
    prefix_sum = np.concatenate(([0.0], np.cumsum(scores)))
    candle_ns = result["open_time"].astype("int64").to_numpy()

    right = np.searchsorted(event_ns, candle_ns, side="right")
    left_1h = np.searchsorted(event_ns, candle_ns - pd.Timedelta("1h").value, side="left")
    left_24h = np.searchsorted(event_ns, candle_ns - pd.Timedelta("24h").value, side="left")
    count_1h = right - left_1h
    count_24h = right - left_24h
    sum_1h = prefix_sum[right] - prefix_sum[left_1h]
    sum_24h = prefix_sum[right] - prefix_sum[left_24h]

    result[columns[0]] = count_1h.astype(float)
    result[columns[1]] = count_24h.astype(float)
    result[columns[2]] = np.divide(sum_1h, count_1h, out=np.zeros(len(result)), where=count_1h > 0)
    result[columns[3]] = np.divide(sum_24h, count_24h, out=np.zeros(len(result)), where=count_24h > 0)
    return result
