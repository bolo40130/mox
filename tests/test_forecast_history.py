import pandas as pd

from mox_quant.forecast_history import (
    evaluate_pending_forecasts, forecast_performance, record_forecast,
)


def test_forecast_is_resolved_only_after_horizon_closes(tmp_path):
    db_path = tmp_path / "market.sqlite3"
    forecast = {
        "symbol": "BTCUSDT", "interval": "5m", "horizon_bars": 2,
        "as_of": "2024-01-01T00:04:59.999000+00:00",
        "last_close": 100.0, "probability_up": 0.7,
        "expected_return": 0.01, "expected_price": 101.0, "signal": "UP",
    }
    forecast_id = record_forecast(db_path, forecast)
    assert record_forecast(db_path, forecast) == forecast_id
    candles = pd.DataFrame({
        "open_time": pd.to_datetime([
            "2024-01-01T00:00:00Z", "2024-01-01T00:05:00Z",
            "2024-01-01T00:10:00Z",
        ]),
        "close_time": pd.to_datetime([
            "2024-01-01T00:04:59.999Z", "2024-01-01T00:09:59.999Z",
            "2024-01-01T00:14:59.999Z",
        ]),
        "close": [100.0, 101.0, 102.0],
    })
    assert evaluate_pending_forecasts(db_path, candles.iloc[:2], "BTCUSDT", "5m") == 0
    assert evaluate_pending_forecasts(db_path, candles, "BTCUSDT", "5m") == 1
    metrics = forecast_performance(db_path, "BTCUSDT", "5m", 2)
    assert metrics["resolved_forecasts"] == 1
    assert metrics["directional_accuracy"] == 1.0
    assert abs(metrics["expected_return_mae"] - 0.01) < 1e-9
