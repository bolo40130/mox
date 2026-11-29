from __future__ import annotations

import numpy as np
import pandas as pd

from mox_quant.features import build_features


def classify_market_regime(frame: pd.DataFrame, volatility_window: int = 96) -> dict:
    """Classify the latest closed candle using causal trend and volatility context."""
    if volatility_window < 24:
        raise ValueError("volatility_window must be at least 24")
    if frame.empty:
        return {"available": False, "regime": "UNKNOWN", "risk_level": "UNKNOWN"}

    features = build_features(frame)
    required = {"adx_14", "atr_pct", "ema_gap_21", "plus_di_14", "minus_di_14"}
    if not required.issubset(features.columns):
        return {"available": False, "regime": "UNKNOWN", "risk_level": "UNKNOWN"}
    row = features.iloc[-1]
    if not all(pd.notna(row[name]) and np.isfinite(float(row[name])) for name in required):
        return {"available": False, "regime": "UNKNOWN", "risk_level": "UNKNOWN"}

    atr = float(row["atr_pct"])
    trailing_atr = features["atr_pct"].iloc[-volatility_window:].dropna()
    if len(trailing_atr) < 24:
        return {"available": False, "regime": "UNKNOWN", "risk_level": "UNKNOWN"}
    reference = float(trailing_atr.median())
    high_volatility = reference > 0 and atr >= reference * 1.8
    adx = float(row["adx_14"])
    ema_gap = float(row["ema_gap_21"])
    plus_di = float(row["plus_di_14"])
    minus_di = float(row["minus_di_14"])

    if high_volatility:
        regime = "HIGH_VOLATILITY"
    elif adx >= 25 and ema_gap > 0 and plus_di > minus_di:
        regime = "TREND_UP"
    elif adx >= 25 and ema_gap < 0 and minus_di > plus_di:
        regime = "TREND_DOWN"
    else:
        regime = "RANGE"

    report = {
        "available": True,
        "regime": regime,
        "risk_level": "HIGH" if high_volatility else ("ELEVATED" if adx >= 25 else "NORMAL"),
        "adx_14": adx,
        "atr_percent": atr * 100.0,
        "atr_median_percent": reference * 100.0,
        "volatility_multiple": atr / reference if reference > 0 else None,
        "trend_strength": "STRONG" if adx >= 25 else ("MODERATE" if adx >= 18 else "WEAK"),
        "description": (
            "Volatility is unusually elevated; reduce confidence and review exposure."
            if high_volatility else
            "Directional trend conditions are present." if regime.startswith("TREND_") else
            "No strong directional trend is detected."
        ),
        "method": "ADX(14), EMA(21) direction, DI direction and trailing ATR median",
    }

    timeframe_signals = {}
    for column in features.columns:
        if column.startswith("tf_") and column.endswith("_ema_gap_21"):
            value = row.get(column)
            if pd.notna(value) and np.isfinite(float(value)):
                timeframe = column[len("tf_"):-len("_ema_gap_21")]
                timeframe_signals[timeframe] = "UP" if float(value) > 0 else ("DOWN" if float(value) < 0 else "FLAT")
    if timeframe_signals:
        directions = list(timeframe_signals.values())
        report["higher_timeframe_signals"] = timeframe_signals
        report["higher_timeframe_consensus"] = (
            "UP" if all(value == "UP" for value in directions) else
            "DOWN" if all(value == "DOWN" for value in directions) else
            "MIXED"
        )
        report["higher_timeframes_aligned"] = len(set(directions)) == 1

    correlation_columns = [
        name for name in features.columns
        if name.endswith("_rolling_corr_48") or name.endswith("_rolling_corr_20")
    ]
    correlations = {
        name: float(row[name]) for name in correlation_columns
        if pd.notna(row[name]) and np.isfinite(float(row[name]))
    }
    if correlations:
        report["cross_asset_correlations"] = correlations
        maximum_correlation = max(abs(value) for value in correlations.values())
        report["cross_asset_coupling"] = (
            "HIGH" if maximum_correlation >= 0.80 else
            "MODERATE" if maximum_correlation >= 0.50 else "LOW"
        )
    return report
