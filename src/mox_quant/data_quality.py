from __future__ import annotations

import pandas as pd

from mox_quant.providers.binance import INTERVAL_MS


def inspect_candles(frame: pd.DataFrame, interval: str) -> dict:
    """Return deterministic integrity checks; never silently repair source market data."""
    if interval not in INTERVAL_MS:
        raise ValueError(f"Unsupported interval: {interval}")
    required = {"open_time", "close_time", "open", "high", "low", "close", "volume"}
    missing_columns = sorted(required - set(frame.columns))
    if missing_columns:
        return {"ok": False, "missing_columns": missing_columns, "rows": len(frame)}
    if frame.empty:
        return {"ok": False, "rows": 0, "reason": "empty_dataset"}

    ordered = frame.sort_values("open_time").reset_index(drop=True)
    times = pd.to_datetime(ordered.open_time, utc=True)
    delta_ms = times.diff().dropna().dt.total_seconds() * 1000
    expected = INTERVAL_MS[interval]
    gaps = int((delta_ms > expected * 1.01).sum())
    duplicates = int(times.duplicated().sum())
    numeric = ordered[["open", "high", "low", "close", "volume"]].apply(
        pd.to_numeric, errors="coerce"
    )
    highest_required = numeric[["open", "close", "low"]].max(axis=1)
    lowest_allowed = numeric[["open", "close", "high"]].min(axis=1)
    invalid_ohlc = int(((numeric.high < highest_required) | (numeric.low > lowest_allowed)).sum())
    nonpositive = int((numeric[["open", "high", "low", "close"]] <= 0).any(axis=1).sum())
    negative_volume = int((numeric.volume < 0).sum())
    null_numeric = int(numeric.isna().any(axis=1).sum())
    close_times = pd.to_datetime(ordered.close_time, utc=True)
    durations = (close_times - times).dt.total_seconds() * 1000
    wrong_duration = int((durations.sub(expected - 1).abs() > expected * 0.02).sum())
    return {
        "ok": not any((
            gaps, duplicates, invalid_ohlc, nonpositive, negative_volume,
            null_numeric, wrong_duration,
        )),
        "rows": int(len(ordered)),
        "gaps": gaps,
        "duplicates": duplicates,
        "invalid_ohlc": invalid_ohlc,
        "nonpositive_prices": nonpositive,
        "negative_volume": negative_volume,
        "rows_with_null_numeric": null_numeric,
        "wrong_candle_duration": wrong_duration,
        "first_open": times.iloc[0].isoformat(),
        "last_open": times.iloc[-1].isoformat(),
    }
