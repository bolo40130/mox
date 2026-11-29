from __future__ import annotations

import numpy as np
import pandas as pd


def merge_derivatives_features(
    candles: pd.DataFrame,
    funding: pd.DataFrame | None = None,
    open_interest: pd.DataFrame | None = None,
    oi_period: str = "5m",
) -> pd.DataFrame:
    """Backward as-of joins with staleness limits; no future observations are joined."""
    if candles.empty:
        return candles.copy()
    result = candles.copy().sort_values("open_time").reset_index(drop=True)
    result["open_time"] = pd.to_datetime(result["open_time"], utc=True)

    if funding is not None and not funding.empty:
        rates = funding.copy()
        rates["fundingTime"] = pd.to_datetime(rates["fundingTime"], utc=True)
        rates = rates.sort_values("fundingTime").drop_duplicates("fundingTime")
        keep = ["fundingTime", "fundingRate"]
        if "markPrice" in rates:
            keep.append("markPrice")
        result = pd.merge_asof(
            result, rates[keep], left_on="open_time", right_on="fundingTime",
            direction="backward", tolerance=pd.Timedelta("12h"), allow_exact_matches=True,
        )
        result = result.rename(columns={"fundingRate": "funding_rate"})
        if "markPrice" in result:
            result = result.rename(columns={"markPrice": "funding_mark_price"})
            result["funding_mark_basis"] = result["funding_mark_price"] / result["close"] - 1
        result = result.drop(columns=["fundingTime"], errors="ignore")
        for column in ("funding_rate", "funding_mark_basis"):
            if column in result:
                result[column] = result[column].fillna(0.0)

    if open_interest is not None and not open_interest.empty:
        oi = open_interest.copy()
        oi["timestamp"] = pd.to_datetime(oi["timestamp"], utc=True)
        oi = oi.sort_values("timestamp").drop_duplicates("timestamp")
        tolerance = pd.Timedelta(oi_period) * 3
        result = pd.merge_asof(
            result, oi, left_on="open_time", right_on="timestamp",
            direction="backward", tolerance=tolerance, allow_exact_matches=False,
        )
        result = result.drop(columns=["timestamp"], errors="ignore")
        for source, target in (
            ("sumOpenInterest", "oi_amount_change_1"),
            ("sumOpenInterestValue", "oi_value_change_1"),
        ):
            if source in result:
                result[target] = result[source].pct_change().replace([np.inf, -np.inf], np.nan)
                mean = result[source].rolling(24, min_periods=8).mean()
                std = result[source].rolling(24, min_periods=8).std()
                result[f"{target}_z24"] = (result[source] - mean) / std.replace(0, np.nan)
                result[target] = result[target].fillna(0.0)
                result[f"{target}_z24"] = result[f"{target}_z24"].fillna(0.0)
    return result
