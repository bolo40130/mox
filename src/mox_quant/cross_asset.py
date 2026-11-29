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
    other = build_features(companion).sort_values("open_time")
    prefix = companion_symbol.replace("USDT", "").lower()
    candidates = (
        "ret_1", "ret_6", "ret_12", "ret_48", "volatility_12",
        "ema_gap_21", "volume_z_24",
    )
    available = [column for column in candidates if column in other]
    other = other[["open_time", *available]].rename(
        columns={column: f"{prefix}_{column}" for column in available}
    )
    result["open_time"] = pd.to_datetime(result["open_time"], utc=True)
    other["open_time"] = pd.to_datetime(other["open_time"], utc=True)
    result = pd.merge_asof(
        result.sort_values("open_time"),
        other.sort_values("open_time"),
        on="open_time",
        direction="backward",
        tolerance=pd.Timedelta("2h"),
        allow_exact_matches=True,
    )
    other_return = f"{prefix}_ret_1"
    if other_return in result:
        result[f"{prefix}_rolling_corr_48"] = (
            result["ret_1"].rolling(48, min_periods=24).corr(result[other_return])
        )
    return result
