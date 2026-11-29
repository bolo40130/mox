from __future__ import annotations

import pandas as pd
import pytest

from mox_quant.providers.stooq import StooqDataError, StooqEquityClient


def test_stooq_normalizes_us_ticker_and_preserves_explicit_exchange():
    assert StooqEquityClient.normalize_symbol("AAPL") == "aapl.us"
    assert StooqEquityClient.normalize_symbol("ENI.IT") == "eni.it"
    with pytest.raises(ValueError):
        StooqEquityClient.normalize_symbol("../bad")


def test_stooq_csv_parser_returns_valid_daily_ohlcv():
    payload = """Date,Open,High,Low,Close,Volume
2025-01-02,100,105,99,104,1000
2025-01-03,104,108,103,107,1200
"""
    frame = StooqEquityClient.parse_csv(payload)
    assert len(frame) == 2
    assert frame["open_time"].dt.tz is not None
    assert frame.iloc[0]["close"] == 104
    assert frame.iloc[0]["close_time"] - frame.iloc[0]["open_time"] == pd.Timedelta(days=1) - pd.Timedelta(milliseconds=1)


def test_stooq_parser_discards_invalid_ohlc_rows():
    payload = """Date,Open,High,Low,Close,Volume
2025-01-02,100,99,98,104,1000
2025-01-03,104,108,103,107,1200
"""
    frame = StooqEquityClient.parse_csv(payload)
    assert len(frame) == 1
    assert frame.iloc[0]["open"] == 104


def test_stooq_parser_rejects_missing_columns():
    with pytest.raises(StooqDataError, match="missing required"):
        StooqEquityClient.parse_csv("Date,Close\n2025-01-02,100\n")
