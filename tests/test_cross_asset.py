import pandas as pd

from mox_quant.cross_asset import merge_cross_asset_features


def test_cross_asset_join_uses_only_completed_companion_candles():
    times = pd.date_range("2025-01-01", periods=60, freq="5min", tz="UTC")
    target = pd.DataFrame({
        "open_time": times, "open": 100.0, "high": 101.0, "low": 99.0,
        "close": [100.0 + i * 0.1 for i in range(60)], "volume": 10.0,
        "taker_buy_base": 5.0, "taker_buy_quote": 500.0,
    })
    companion = pd.DataFrame({
        "open_time": times, "close_time": times + pd.Timedelta(minutes=5) - pd.Timedelta(milliseconds=1),
        "open": 200.0, "high": 202.0, "low": 198.0,
        "close": [200.0 + i * 0.2 for i in range(60)], "volume": 20.0,
        "taker_buy_base": 10.0, "taker_buy_quote": 2000.0,
    })
    result = merge_cross_asset_features(target, companion, "ETHUSDT")
    assert "eth_ret_1" in result
    assert "eth_rolling_corr_48" in result
    assert pd.isna(result.eth_ret_1.iloc[0])
    assert pd.isna(result.eth_ret_1.iloc[1])
    assert result.eth_ret_1.iloc[2] > 0
    assert result.eth_ret_1.iloc[-1] > 0
