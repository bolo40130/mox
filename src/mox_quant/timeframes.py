from __future__ import annotations

import pandas as pd

from mox_quant.features import build_features
from mox_quant.providers.binance import INTERVAL_MS


def merge_timeframe_features(
    target: pd.DataFrame,
    higher_timeframes: dict[str, pd.DataFrame],
) -> pd.DataFrame:
    """Join only completed higher-timeframe candles to lower-timeframe observations."""
    result = target.copy().sort_values("open_time").reset_index(drop=True)
    if result.empty:
        return result
    result["open_time"] = pd.to_datetime(result["open_time"], utc=True)
    for interval, candles in higher_timeframes.items():
        if interval not in INTERVAL_MS:
            raise ValueError(f"Unsupported timeframe: {interval}")
        if candles is None or candles.empty:
            continue
        enriched = build_features(candles).sort_values("close_time")
        columns = [
            c for c in (
                "ret_1", "ret_3", "ema_gap_21", "ema_gap_50", "rsi_14",
                "macd_hist_norm", "atr_pct", "volatility_12", "volume_z_24",
            ) if c in enriched
        ]
        if not columns:
            continue
        right = enriched[["close_time", *columns]].copy()
        right["close_time"] = pd.to_datetime(right["close_time"], utc=True)
        right = right.rename(columns={c: f"tf_{interval}_{c}" for c in columns})
        result = pd.merge_asof(
            result.sort_values("open_time"),
            right.sort_values("close_time"),
            left_on="open_time",
            right_on="close_time",
            direction="backward",
            tolerance=pd.Timedelta(milliseconds=INTERVAL_MS[interval] * 2),
            allow_exact_matches=True,
        )
        result = result.drop(columns=["close_time_y"], errors="ignore")
        if "close_time_x" in result:
            result = result.rename(columns={"close_time_x": "close_time"})
    return result
