import numpy as np
import pandas as pd
import pytest

from mox_quant.modeling import predict_latest, train_model


def test_training_purges_horizon_overlap_and_saves_holdout_predictions(tmp_path):
    n = 900
    rng = np.random.default_rng(7)
    returns = rng.normal(0.0002, 0.01, n)
    close = 100 * np.exp(np.cumsum(returns))
    times = pd.date_range("2024-01-01", periods=n, freq="5min", tz="UTC")
    frame = pd.DataFrame({
        "open_time": times,
        "close_time": times + pd.Timedelta(minutes=5) - pd.Timedelta(milliseconds=1),
        "open": close * (1 - 0.001), "high": close * 1.01,
        "low": close * 0.99, "close": close,
        "volume": rng.uniform(10, 100, n),
        "quote_volume": rng.uniform(1000, 10000, n),
        "trades": rng.integers(10, 100, n),
        "taker_buy_base": rng.uniform(1, 10, n),
        "taker_buy_quote": rng.uniform(100, 1000, n),
        "ignore": 0,
    })
    result = train_model(frame, "BTCUSDT", "5m", 3, tmp_path)
    metrics = result["metrics"]
    assert metrics["samples_purged"] == 6
    assert metrics["validation_method"] == (
        "purged_expanding_walk_forward_plus_chronological_calibration_and_holdout"
    )
    assert metrics["walk_forward_folds"] >= 1
    assert metrics["probabilities_calibrated"] is True
    assert (tmp_path / "BTCUSDT_5m_3.joblib").exists()
    assert (tmp_path / "BTCUSDT_5m_3.predictions.parquet").exists()

    forecast = predict_latest(frame, "BTCUSDT", "5m", 3, tmp_path)
    assert 0 <= forecast["probability_up"] <= 1
    assert "expected_price" in forecast
    assert forecast["probabilities_calibrated"] is True

    invalid = frame.copy()
    invalid.loc[invalid.index[-1], "close"] = np.nan
    with pytest.raises(ValueError, match="invalid candle history"):
        predict_latest(invalid, "BTCUSDT", "5m", 3, tmp_path)

    feature_gap = frame.copy()
    feature_gap["synthetic_context"] = 0.1
    feature_gap.loc[feature_gap.index[400], "synthetic_context"] = np.nan
    with pytest.raises(ValueError, match="Feature-complete training rows contain candle gaps"):
        train_model(feature_gap, "BTCUSDT", "5m", 3, tmp_path / "feature-gap")


def test_daily_equity_model_accepts_trading_sessions_and_binds_market_type(tmp_path):
    n = 900
    rng = np.random.default_rng(42)
    returns = rng.normal(0.0003, 0.012, n)
    close = 80 * np.exp(np.cumsum(returns))
    times = pd.bdate_range("2021-01-04", periods=n, tz="UTC")
    frame = pd.DataFrame({
        "open_time": times,
        "close_time": times + pd.Timedelta(days=1) - pd.Timedelta(milliseconds=1),
        "open": close * 0.999, "high": close * 1.01,
        "low": close * 0.99, "close": close,
        "volume": rng.uniform(100_000, 1_000_000, n),
        "quote_volume": rng.uniform(1_000_000, 10_000_000, n),
        "trades": rng.integers(10_000, 100_000, n),
        "taker_buy_base": rng.uniform(10_000, 100_000, n),
        "taker_buy_quote": rng.uniform(1_000_000, 10_000_000, n),
        "ignore": 0.0,
    })
    result = train_model(frame, "AAPL.US", "1d", 5, tmp_path, market_type="equity")
    assert result["model_path"].endswith("AAPL.US_1d_5.joblib")
    import joblib
    artifact = joblib.load(result["model_path"])
    assert artifact["schema_version"] == 5
    assert artifact["market_type"] == "equity"

    with pytest.raises(ValueError, match="metadata"):
        predict_latest(frame, "AAPL.US", "1d", 5, tmp_path)
