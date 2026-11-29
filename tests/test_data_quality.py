import pandas as pd

from mox_quant.data_quality import inspect_candles


def test_clean_candles_pass_integrity_check():
    times = pd.date_range("2025-01-01", periods=4, freq="5min", tz="UTC")
    frame = pd.DataFrame({
        "open_time": times, "close_time": times + pd.Timedelta(minutes=5) - pd.Timedelta(milliseconds=1),
        "open": [100, 101, 102, 101], "high": [102, 103, 103, 102],
        "low": [99, 100, 101, 100], "close": [101, 102, 102, 101], "volume": [1, 2, 3, 4],
    })
    result = inspect_candles(frame, "5m")
    assert result["ok"] is True
    assert result["gaps"] == 0


def test_gap_is_reported():
    times = pd.to_datetime(["2025-01-01T00:00:00Z", "2025-01-01T00:05:00Z",
                            "2025-01-01T00:20:00Z"])
    frame = pd.DataFrame({
        "open_time": times, "close_time": times + pd.Timedelta(minutes=5) - pd.Timedelta(milliseconds=1),
        "open": [100, 101, 102], "high": [102, 103, 103],
        "low": [99, 100, 101], "close": [101, 102, 102], "volume": [1, 2, 3],
    })
    assert inspect_candles(frame, "5m")["gaps"] == 1
