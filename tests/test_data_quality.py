import numpy as np
import pandas as pd

from mox_quant.data_quality import inspect_candles


def _candles(times):
    return pd.DataFrame({
        "open_time": times,
        "close_time": times + pd.Timedelta(minutes=5) - pd.Timedelta(milliseconds=1),
        "open": [100.0] * len(times), "high": [102.0] * len(times),
        "low": [99.0] * len(times), "close": [101.0] * len(times),
        "volume": [1.0] * len(times),
    })


def test_clean_candles_pass_integrity_check():
    times = pd.date_range("2025-01-01", periods=4, freq="5min", tz="UTC")
    result = inspect_candles(_candles(times), "5m")
    assert result["ok"] is True
    assert result["gaps"] == 0
    assert result["irregular_intervals"] == 0


def test_gap_and_short_interval_are_reported():
    times = pd.to_datetime([
        "2025-01-01T00:00:00Z", "2025-01-01T00:05:00Z",
        "2025-01-01T00:09:00Z", "2025-01-01T00:24:00Z",
    ])
    result = inspect_candles(_candles(times), "5m")
    assert result["gaps"] == 1
    assert result["irregular_intervals"] == 2
    assert result["ok"] is False


def test_nonfinite_market_values_are_rejected():
    times = pd.date_range("2025-01-01", periods=3, freq="5min", tz="UTC")
    frame = _candles(times)
    frame.loc[1, "close"] = np.inf
    result = inspect_candles(frame, "5m")
    assert result["rows_with_nonfinite_numeric"] == 1
    assert result["ok"] is False


def test_invalid_timestamps_are_reported():
    times = pd.date_range("2025-01-01", periods=3, freq="5min", tz="UTC")
    frame = _candles(times)
    frame.loc[1, "open_time"] = pd.NaT
    result = inspect_candles(frame, "5m")
    assert result["invalid_timestamps"] == 1
    assert result["ok"] is False



def test_open_times_must_align_to_exchange_interval():
    times = pd.to_datetime([
        "2025-01-01T00:00:00Z", "2025-01-01T00:05:00Z",
        "2025-01-01T00:11:00Z",
    ])
    result = inspect_candles(_candles(times), "5m")
    assert result["misaligned_open_times"] == 1
    assert result["ok"] is False


def test_daily_equity_allows_weekends_but_rejects_long_missing_sessions():
    opens = pd.to_datetime([
        "2025-01-02T00:00:00Z", "2025-01-03T00:00:00Z",
        "2025-01-06T00:00:00Z", "2025-01-07T00:00:00Z",
    ])
    frame = pd.DataFrame({
        "open_time": opens,
        "close_time": opens + pd.Timedelta(days=1) - pd.Timedelta(milliseconds=1),
        "open": [100.0] * 4, "high": [102.0] * 4, "low": [99.0] * 4,
        "close": [101.0] * 4, "volume": [1000.0] * 4,
    })
    result = inspect_candles(frame, "1d", market_type="equity")
    assert result["ok"] is True
    assert result["gaps"] == 0
    assert result["irregular_intervals"] == 0

    frame.loc[3, "open_time"] = pd.Timestamp("2025-01-13T00:00:00Z")
    frame.loc[3, "close_time"] = frame.loc[3, "open_time"] + pd.Timedelta(days=1) - pd.Timedelta(milliseconds=1)
    result = inspect_candles(frame, "1d", market_type="equity")
    assert result["ok"] is False
    assert result["gaps"] == 1
