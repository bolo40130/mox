import pandas as pd

from mox_quant.storage import MarketStore


def test_candles_upsert_and_roundtrip(tmp_path):
    store = MarketStore(tmp_path / "market.sqlite3")
    frame = pd.DataFrame({
        "open_time": pd.to_datetime(["2025-01-01T00:00:00Z"]),
        "close_time": pd.to_datetime(["2025-01-01T00:04:59.999Z"]),
        "open": [100.0], "high": [102.0], "low": [99.0], "close": [101.0], "volume": [12.0],
    })
    assert store.upsert_candles("BTCUSDT", "5m", frame) == 1
    assert store.upsert_candles("BTCUSDT", "5m", frame) == 1
    loaded = store.load_candles("BTCUSDT", "5m")
    assert len(loaded) == 1
    assert loaded.close.iloc[0] == 101.0


def test_news_is_deduplicated_and_insert_count_is_accurate(tmp_path):
    store = MarketStore(tmp_path / "market.sqlite3")
    item = {
        "id": "unique-id", "source_feed": "rss://test",
        "published_at": "2025-01-01T00:00:00+00:00",
        "title": "BTC headline", "url": "https://example.test", "assets": ["BTC"],
        "sentiment_score": 0.5, "sentiment_method": "test",
    }
    assert store.upsert_news([item]) == 1
    assert store.upsert_news([item]) == 0
    assert len(store.load_news()) == 1


def test_derivative_storage_rejects_nonfinite_observations(tmp_path):
    store = MarketStore(tmp_path / "market.sqlite3")
    funding = pd.DataFrame({
        "fundingTime": pd.to_datetime(["2025-01-01T00:00:00Z"]),
        "fundingRate": [float("inf")],
        "markPrice": [100.0],
    })
    import pytest
    with pytest.raises(ValueError, match="finite rates"):
        store.upsert_funding("BTCUSDT", funding)

    open_interest = pd.DataFrame({
        "timestamp": pd.to_datetime(["2025-01-01T00:00:00Z"]),
        "sumOpenInterest": [0.0],
        "sumOpenInterestValue": [100.0],
    })
    with pytest.raises(ValueError, match="positive finite values"):
        store.upsert_open_interest("BTCUSDT", "5m", open_interest)
