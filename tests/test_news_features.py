import json

import pandas as pd

from mox_quant.news_features import merge_news_features


def test_future_news_does_not_appear_in_earlier_candles():
    candles = pd.DataFrame({
        "open_time": pd.to_datetime([
            "2025-01-01T00:00:00Z", "2025-01-01T00:05:00Z",
            "2025-01-01T00:10:00Z",
        ]),
        "close": [100.0, 101.0, 102.0],
    })
    news = pd.DataFrame({
        "published_at": ["2025-01-01T00:07:00+00:00"],
        "assets_json": [json.dumps(["BTC"])],
        "sentiment_score": [0.8],
    })
    result = merge_news_features(candles, news, "BTCUSDT")
    assert result.news_count_1h_btc.iloc[0] == 0
    assert result.news_count_1h_btc.iloc[1] == 0
    assert result.news_count_1h_btc.iloc[2] == 1
    assert result.news_sentiment_1h_btc.iloc[2] == 0.8


def test_news_aggregates_expire_after_rolling_window():
    candles = pd.DataFrame({
        "open_time": pd.to_datetime([
            "2025-01-01T00:10:00Z", "2025-01-02T00:10:00Z",
        ]),
        "close": [100.0, 101.0],
    })
    news = pd.DataFrame({
        "published_at": ["2025-01-01T00:07:00+00:00"],
        "assets_json": [json.dumps(["BTC"])],
        "sentiment_score": [0.8],
    })
    result = merge_news_features(candles, news, "BTCUSDT")
    assert result.news_count_24h_btc.iloc[0] == 1
    assert result.news_count_24h_btc.iloc[1] == 0
    assert result.news_sentiment_24h_btc.iloc[1] == 0


def test_empty_news_has_neutral_zero_features():
    candles = pd.DataFrame({
        "open_time": pd.to_datetime(["2025-01-01T00:00:00Z"]),
        "close": [100.0],
    })
    result = merge_news_features(candles, pd.DataFrame(), "ETHUSDT")
    assert result.news_count_24h_eth.iloc[0] == 0
