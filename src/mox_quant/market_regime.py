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
    volatility_threshold = float(trailing_atr.quantile(0.90))
    atr_percentile = float((trailing_atr <= atr).mean())
    high_volatility = volatility_threshold > 0 and atr >= volatility_threshold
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
        "atr_90th_percentile_threshold": volatility_threshold * 100.0,
        "atr_percentile_rank": atr_percentile * 100.0,
        "volatility_multiple": atr / reference if reference > 0 else None,
        "trend_strength": "STRONG" if adx >= 25 else ("MODERATE" if adx >= 18 else "WEAK"),
        "description": (
            "Volatility is unusually elevated; reduce confidence and review exposure."
            if high_volatility else
            "Directional trend conditions are present." if regime.startswith("TREND_") else
            "No strong directional trend is detected."
        ),
        "method": "ADX(14), EMA(21) direction, DI direction and trailing ATR 90th percentile",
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
    if {"high", "low", "close"}.issubset(frame.columns):
        market = frame.sort_values("open_time").copy()
        close_price = float(market["close"].iloc[-1])
        high_series = pd.to_numeric(market["high"], errors="coerce")
        low_series = pd.to_numeric(market["low"], errors="coerce")
        prior_highs = [float(high_series.shift(1).rolling(window, min_periods=window).max().iloc[-1])
                       for window in (20, 50) if len(market) > window]
        prior_lows = [float(low_series.shift(1).rolling(window, min_periods=window).min().iloc[-1])
                      for window in (20, 50) if len(market) > window]
        prior_highs = [value for value in prior_highs if np.isfinite(value) and value >= close_price]
        prior_lows = [value for value in prior_lows if np.isfinite(value) and value <= close_price]
        nearest_resistance = min(prior_highs) if prior_highs else None
        nearest_support = max(prior_lows) if prior_lows else None
        atr_price = atr * close_price
        report["price_levels"] = {
            "support": nearest_support,
            "resistance": nearest_resistance,
            "support_distance_percent": (
                (close_price - nearest_support) / close_price * 100.0
                if nearest_support is not None and close_price > 0 else None
            ),
            "resistance_distance_percent": (
                (nearest_resistance - close_price) / close_price * 100.0
                if nearest_resistance is not None and close_price > 0 else None
            ),
            "support_distance_atr": (
                (close_price - nearest_support) / atr_price
                if nearest_support is not None and atr_price > 0 else None
            ),
            "resistance_distance_atr": (
                (nearest_resistance - close_price) / atr_price
                if nearest_resistance is not None and atr_price > 0 else None
            ),
            "near_support": (
                nearest_support is not None and atr_price > 0
                and (close_price - nearest_support) <= 0.5 * atr_price
            ),
            "near_resistance": (
                nearest_resistance is not None and atr_price > 0
                and (nearest_resistance - close_price) <= 0.5 * atr_price
            ),
            "method": "nearest prior 20/50-bar swing levels; current candle excluded",
        }
    return report


def apply_market_context_gate(candidate_signal: str, report: dict) -> dict:
    """Conservatively suppress signals exposed to conflicting or extreme context."""
    if candidate_signal not in {"UP", "DOWN", "NO_EDGE"}:
        raise ValueError("candidate_signal must be UP, DOWN or NO_EDGE")
    reasons = []
    if candidate_signal != "NO_EDGE":
        if report.get("available") is not True:
            reasons.append("market_regime_unavailable")
        if report.get("risk_level") == "HIGH":
            reasons.append("high_volatility")
        consensus = report.get("higher_timeframe_consensus")
        if consensus == "MIXED":
            reasons.append("mixed_higher_timeframes")
        elif consensus in {"UP", "DOWN"} and consensus != candidate_signal:
            reasons.append("higher_timeframe_conflict")
        levels = report.get("price_levels", {})
        if candidate_signal == "UP" and levels.get("near_resistance") is True:
            reasons.append("near_prior_resistance")
        if candidate_signal == "DOWN" and levels.get("near_support") is True:
            reasons.append("near_prior_support")
    approved = candidate_signal != "NO_EDGE" and not reasons
    return {
        "signal": candidate_signal if approved else "NO_EDGE",
        "approved": approved,
        "reasons": reasons,
        "method": "model edge plus volatility, higher-timeframe and prior swing-level context",
    }
