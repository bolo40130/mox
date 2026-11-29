from __future__ import annotations

import numpy as np

from mox_quant.garch import fit_garch11


def compare_volatility_forecasts(
    log_returns,
    min_train: int = 250,
    rolling_window: int = 48,
) -> dict:
    """Chronological one-step comparison: fixed-parameter GARCH vs rolling variance.

    GARCH parameters are fitted only on the initial training prefix. Both forecasts
    are updated using information available strictly before each evaluated return.
    This is a transparent first benchmark, not a full repeated-refit walk-forward.
    """
    values = np.asarray(log_returns, dtype=float).reshape(-1)
    if not np.isfinite(values).all():
        raise ValueError("log_returns must contain only finite values")
    if min_train < 100 or rolling_window < 2:
        raise ValueError("min_train must be >= 100 and rolling_window must be >= 2")
    if values.size <= max(min_train, rolling_window) + 10:
        raise ValueError("not enough observations for a chronological test window")

    train = values[:min_train]
    test = values[min_train:]
    fitted = fit_garch11(train, forecast_horizon=1)
    mean_return = float(np.mean(train))
    residuals = values - mean_return
    omega, alpha, beta = fitted.omega, fitted.alpha, fitted.beta

    garch_forecasts = np.empty(test.size)
    baseline_forecasts = np.empty(test.size)
    previous_residual = float(residuals[min_train - 1])
    previous_variance = fitted.last_conditional_variance

    for offset, actual in enumerate(test):
        index = min_train + offset
        garch_variance = max(
            omega + alpha * previous_residual**2 + beta * previous_variance,
            1e-14,
        )
        history = values[max(0, index - rolling_window):index]
        baseline_variance = max(float(np.var(history, ddof=1)), 1e-14)
        garch_forecasts[offset] = garch_variance
        baseline_forecasts[offset] = baseline_variance
        previous_residual = float(actual - mean_return)
        previous_variance = garch_variance

    realized = (test - mean_return) ** 2

    def metrics(forecast):
        qlike = np.log(forecast) + realized / forecast
        return {
            "qlike": float(np.mean(qlike)),
            "variance_mse": float(np.mean((forecast - realized) ** 2)),
        }

    garch_metrics = metrics(garch_forecasts)
    baseline_metrics = metrics(baseline_forecasts)
    return {
        "train_observations": int(train.size),
        "test_observations": int(test.size),
        "garch": garch_metrics,
        "rolling_variance_baseline": baseline_metrics,
        "garch_qlike_improvement": float(
            baseline_metrics["qlike"] - garch_metrics["qlike"]
        ),
        "garch_variance_mse_improvement": float(
            baseline_metrics["variance_mse"] - garch_metrics["variance_mse"]
        ),
        "garch_beats_baseline_qlike": bool(
            garch_metrics["qlike"] < baseline_metrics["qlike"]
        ),
        "method": "chronological single-fit GARCH with one-step recursive updates vs lagged rolling variance",
        "caveat": (
            "Initial research benchmark only; repeat with expanding/rolling refits, "
            "multiple market regimes and untouched out-of-sample periods before adoption."
        ),
    }
