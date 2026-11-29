import pandas as pd

from mox_quant.timeframes import merge_timeframe_features


def test_higher_timeframe_features_only_appear_after_bar_close():
    higher_times = pd.date_range("2025-01-01T00:00:00Z", periods=30, freq="15min")
    higher = pd.DataFrame({
        "open_time": higher_times,
        "close_time": higher_times + pd.Timedelta(minutes=15) - pd.Timedelta(milliseconds=1),
        "open": [100.0 + i for i in range(30)],
        "high": [102.0 + i for i in range(30)],
        "low": [99.0 + i for i in range(30)],
        "close": [101.0 + i for i in range(30)],
        "volume": [100.0] * 30,
        "taker_buy_base": [50.0] * 30,
        "taker_buy_quote": [5000.0] * 30,
    })
    target_times = pd.to_datetime([
        "2025-01-01T00:05:00Z", "2025-01-01T00:15:00Z",
        "2025-01-01T00:30:00Z",
    ])
    target = pd.DataFrame({
        "open_time": target_times,
        "close_time": target_times + pd.Timedelta(minutes=5) - pd.Timedelta(milliseconds=1),
        "open": [200.0] * 3, "high": [201.0] * 3, "low": [199.0] * 3,
        "close": [200.0, 201.0, 202.0], "volume": [20.0] * 3,
    })
    result = merge_timeframe_features(target, {"15m": higher})
    assert pd.isna(result.tf_15m_ret_1.iloc[0])
    assert pd.isna(result.tf_15m_ret_1.iloc[1])
    assert result.tf_15m_ret_1.iloc[2] > 0
