import numpy as np
import pytest

from mox_quant.volatility_evaluation import compare_volatility_forecasts


def test_volatility_comparison_uses_chronological_test_window():
    rng = np.random.default_rng(21)
    n = 900
    returns = np.zeros(n)
    variance = np.full(n, 0.0002)
    for i in range(1, n):
        variance[i] = 0.000002 + 0.08 * returns[i - 1] ** 2 + 0.88 * variance[i - 1]
        returns[i] = np.sqrt(variance[i]) * rng.normal()
    report = compare_volatility_forecasts(returns, min_train=500, rolling_window=48)
    assert report["train_observations"] == 500
    assert report["test_observations"] == 400
    assert np.isfinite(report["garch"]["qlike"])
    assert np.isfinite(report["rolling_variance_baseline"]["qlike"])
    assert isinstance(report["garch_beats_baseline_qlike"], bool)


def test_volatility_comparison_rejects_short_or_nonfinite_series():
    with pytest.raises(ValueError):
        compare_volatility_forecasts(np.ones(100))
    values = np.ones(400)
    values[2] = np.nan
    with pytest.raises(ValueError):
        compare_volatility_forecasts(values)
