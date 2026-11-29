import numpy as np
import pandas as pd

from mox_quant.market_regime import apply_market_context_gate, classify_market_regime


def _candles(close):
    close = np.asarray(close, dtype=float)
    times = pd.date_range("2025-01-01", periods=len(close), freq="5min", tz="UTC")
    return pd.DataFrame({
        "open_time": times,
        "close_time": times + pd.Timedelta(minutes=5) - pd.Timedelta(milliseconds=1),
        "open": close * 0.999,
        "high": close * 1.002,
        "low": close * 0.998,
        "close": close,
        "volume": np.full(len(close), 100.0),
        "taker_buy_base": np.full(len(close), 50.0),
        "taker_buy_quote": np.full(len(close), 5000.0),
    })


def test_regime_is_unknown_when_history_is_insufficient():
    report = classify_market_regime(_candles(np.linspace(100, 110, 30)))
    assert report["available"] is False
    assert report["regime"] == "UNKNOWN"


def test_regime_returns_finite_risk_context():
    report = classify_market_regime(_candles(np.linspace(100, 160, 180)))
    assert report["available"] is True
    assert report["regime"] in {"TREND_UP", "RANGE", "HIGH_VOLATILITY"}
    assert report["risk_level"] in {"NORMAL", "ELEVATED", "HIGH"}
    assert np.isfinite(report["atr_percent"])
    assert report["atr_percent"] >= 0
    assert 0.0 <= report["atr_percentile_rank"] <= 100.0
    assert report["atr_90th_percentile_threshold"] >= 0

def test_regime_reports_higher_timeframe_alignment_and_cross_asset_coupling():
    frame = _candles(np.linspace(100, 160, 180))
    frame["tf_1h_ema_gap_21"] = 0.02
    frame["tf_4h_ema_gap_21"] = 0.01
    frame["eth_rolling_corr_48"] = 0.86
    report = classify_market_regime(frame)
    assert report["higher_timeframe_consensus"] == "UP"
    assert report["higher_timeframes_aligned"] is True
    assert report["cross_asset_coupling"] == "HIGH"

def test_support_resistance_excludes_current_candle_and_reports_atr_distance():
    frame = _candles(100.0 + np.sin(np.arange(180) * 0.3) * 0.5)
    frame.loc[frame.index[-1], "high"] = 200.0
    frame.loc[frame.index[-1], "low"] = 50.0
    report = classify_market_regime(frame)
    levels = report["price_levels"]
    assert levels["resistance"] < 110.0
    assert levels["support"] > 90.0
    assert levels["support_distance_atr"] >= 0
    assert levels["resistance_distance_atr"] >= 0
    assert levels["method"].endswith("current candle excluded")


def test_context_gate_suppresses_high_volatility_and_conflicting_levels():
    report = {
        "available": True,
        "risk_level": "HIGH",
        "higher_timeframe_consensus": "DOWN",
        "price_levels": {"near_resistance": True, "near_support": False},
    }
    result = apply_market_context_gate("UP", report)
    assert result["signal"] == "NO_EDGE"
    assert result["approved"] is False
    assert "high_volatility" in result["reasons"]
    assert "higher_timeframe_conflict" in result["reasons"]


def test_context_gate_keeps_aligned_signal_without_risk_flags():
    report = {
        "available": True,
        "risk_level": "NORMAL",
        "higher_timeframe_consensus": "UP",
        "price_levels": {"near_resistance": False, "near_support": False},
    }
    result = apply_market_context_gate("UP", report)
    assert result["signal"] == "UP"
    assert result["approved"] is True
    assert result["reasons"] == []


def test_context_gate_suppresses_signal_when_regime_is_unavailable():
    result = apply_market_context_gate("DOWN", {"available": False, "risk_level": "UNKNOWN"})
    assert result["signal"] == "NO_EDGE"
    assert result["reasons"] == ["market_regime_unavailable"]


def test_tied_atr_distribution_is_not_mislabeled_as_extreme_volatility():
    frame = _candles(np.full(180, 100.0))
    frame["high"] = np.where(np.arange(len(frame)) % 2 == 0, 101.0, 100.5)
    frame["low"] = np.where(np.arange(len(frame)) % 2 == 0, 99.0, 99.5)
    report = classify_market_regime(frame)
    assert report["available"] is True
    assert report["risk_level"] != "HIGH"
