from __future__ import annotations

import numpy as np
import pandas as pd

from mox_quant.providers.binance import INTERVAL_MS


def inspect_candles(frame: pd.DataFrame, interval: str, market_type: str = "crypto") -> dict:
    """Check OHLCV integrity; equity daily bars allow normal non-trading sessions."""
    if interval not in INTERVAL_MS:
        raise ValueError(f"Unsupported interval: {interval}")
    if market_type not in {"crypto", "equity"} or (market_type == "equity" and interval != "1d"):
        raise ValueError("Equity data quality mode supports daily bars only.")
    required = {"open_time", "close_time", "open", "high", "low", "close", "volume"}
    missing_columns = sorted(required - set(frame.columns))
    if missing_columns:
        return {"ok": False, "missing_columns": missing_columns, "rows": len(frame)}
    if frame.empty:
        return {"ok": False, "rows": 0, "reason": "empty_dataset"}

    ordered = frame.sort_values("open_time").reset_index(drop=True)
    times = pd.to_datetime(ordered.open_time, utc=True, errors="coerce")
    close_times = pd.to_datetime(ordered.close_time, utc=True, errors="coerce")
    invalid_timestamps = int((times.isna() | close_times.isna()).sum())
    expected = INTERVAL_MS[interval]
    timestamp_ms = times.astype("int64") // 1_000_000
    misaligned_open_times = int(
        (times.notna() & (timestamp_ms.mod(expected) != 0)).sum()
    )
    delta_ms = times.diff().dt.total_seconds() * 1000
    valid_deltas = delta_ms.dropna()
    if market_type == "equity":
        day_steps = valid_deltas / expected
        whole_days = np.isclose(day_steps, np.round(day_steps), atol=1e-8)
        gaps = int((day_steps > 4).sum())
        irregular_intervals = int((~whole_days | (day_steps < 1) | (day_steps > 4)).sum())
    else:
        gaps = int((valid_deltas > expected * 1.01).sum())
        irregular_intervals = int(
            (valid_deltas.sub(expected).abs() > expected * 0.01).sum()
        )
    duplicates = int(times.duplicated().sum())
    numeric = ordered[["open", "high", "low", "close", "volume"]].apply(
        pd.to_numeric, errors="coerce"
    )
    values = numeric.to_numpy(dtype=float)
    nonfinite_numeric = int((~np.isfinite(values)).any(axis=1).sum())
    null_numeric = int(numeric.isna().any(axis=1).sum())
    highest_required = numeric[["open", "close", "low"]].max(axis=1)
    lowest_allowed = numeric[["open", "close", "high"]].min(axis=1)
    invalid_ohlc = int(
        ((numeric.high < highest_required) | (numeric.low > lowest_allowed)).sum()
    )
    nonpositive = int(
        (numeric[["open", "high", "low", "close"]] <= 0).any(axis=1).sum()
    )
    negative_volume = int((numeric.volume < 0).sum())
    durations = (close_times - times).dt.total_seconds() * 1000
    wrong_duration = int(
        (durations.sub(expected - 1).abs() > expected * 0.02).sum()
    )
    return {
        "ok": not any((
            invalid_timestamps, misaligned_open_times, gaps, irregular_intervals, duplicates, invalid_ohlc,
            nonpositive, negative_volume, null_numeric, nonfinite_numeric, wrong_duration,
        )),
        "rows": int(len(ordered)),
        "invalid_timestamps": invalid_timestamps,
        "misaligned_open_times": misaligned_open_times,
        "gaps": gaps,
        "irregular_intervals": irregular_intervals,
        "duplicates": duplicates,
        "invalid_ohlc": invalid_ohlc,
        "nonpositive_prices": nonpositive,
        "negative_volume": negative_volume,
        "rows_with_null_numeric": null_numeric,
        "rows_with_nonfinite_numeric": nonfinite_numeric,
        "wrong_candle_duration": wrong_duration,
        "first_open": times.dropna().iloc[0].isoformat() if times.notna().any() else None,
        "last_open": times.dropna().iloc[-1].isoformat() if times.notna().any() else None,
    }
