from __future__ import annotations

import pandas as pd

from mox_quant.features import build_features


def merge_cross_asset_features(
    target: pd.DataFrame,
    companion: pd.DataFrame | None,
    companion_symbol: str,
) -> pd.DataFrame:
    """Add lag-safe BTC/ETH market context from the other perpetual market."""
    if target.empty:
        return target.copy()
    result = build_features(target).sort_values("open_time").reset_index(drop=True)
    if companion is None or companion.empty:
        return result
    if "close_time" not in companion:
        raise ValueError("Paired-market candles must include close_time for leak-safe alignment.")
    other = build_features(companion).sort_values("close_time")
    prefix = companion_symbol.replace("USDT", "").lower()
    candidates = (
        "ret_1", "ret_6", "ret_12", "ret_48", "volatility_12",
        "ema_gap_21", "volume_z_24",
    )
    available = [column for column in candidates if column in other]
    other = other[["close_time", *available]].rename(
        columns={"close_time": "companion_close_time", **{
            column: f"{prefix}_{column}" for column in available
        }}
    )
    result["open_time"] = pd.to_datetime(result["open_time"], utc=True)
    other["companion_close_time"] = pd.to_datetime(other["companion_close_time"], utc=True)
    deltas = result["open_time"].diff().dropna()
    interval = deltas.mode().iloc[0] if not deltas.empty else pd.Timedelta("1h")
    if interval <= pd.Timedelta(0):
        raise ValueError("Target candle intervals must be positive.")
    result = pd.merge_asof(
        result.sort_values("open_time"),
        other.sort_values("companion_close_time"),
        left_on="open_time",
        right_on="companion_close_time",
        direction="backward",
        tolerance=interval * 2,
        allow_exact_matches=True,
    ).drop(columns=["companion_close_time"], errors="ignore")
    other_return = f"{prefix}_ret_1"
    if other_return in result:
        result[f"{prefix}_rolling_corr_48"] = (
            result["ret_1"].rolling(48, min_periods=24).corr(result[other_return])
        )
    return result
