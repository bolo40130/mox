import numpy as np
import pytest

from mox_quant.garch import fit_garch11


def test_garch_fit_returns_valid_stationary_parameters_and_forecasts():
    rng = np.random.default_rng(7)
    n = 1200
    omega, alpha, beta = 0.000002, 0.08, 0.88
    variance = np.empty(n)
    returns = np.empty(n)
    variance[0] = omega / (1 - alpha - beta)
    returns[0] = np.sqrt(variance[0]) * rng.normal()
    for i in range(1, n):
        variance[i] = omega + alpha * returns[i - 1] ** 2 + beta * variance[i - 1]
        returns[i] = np.sqrt(variance[i]) * rng.normal()

    result = fit_garch11(returns, forecast_horizon=5)
    assert result.observations == n
    assert result.omega > 0
    assert result.alpha >= 0
    assert result.beta >= 0
    assert result.alpha + result.beta < 1
    assert len(result.forecast_variances) == 5
    assert all(np.isfinite(result.forecast_variances))
    assert all(value > 0 for value in result.forecast_variances)


def test_garch_rejects_insufficient_or_invalid_data():
    with pytest.raises(ValueError):
        fit_garch11(np.ones(50))
    values = np.ones(120)
    values[4] = np.nan
    with pytest.raises(ValueError):
        fit_garch11(values)
