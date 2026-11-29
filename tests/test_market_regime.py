import numpy as np
import pandas as pd

from mox_quant.market_regime import classify_market_regime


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
