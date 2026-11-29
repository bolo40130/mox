from __future__ import annotations

from dataclasses import asdict, dataclass

import numpy as np
from scipy.optimize import minimize


@dataclass(frozen=True)
class Garch11Result:
    """Gaussian quasi-maximum-likelihood GARCH(1,1) fit.

    Returns are decimal log returns (for example 0.01 means 1%).
    """

    omega: float
    alpha: float
    beta: float
    persistence: float
    last_conditional_variance: float
    forecast_variances: tuple[float, ...]
    converged: bool
    observations: int
    log_likelihood: float

    def to_dict(self) -> dict:
        return asdict(self)


def fit_garch11(log_returns, forecast_horizon: int = 1) -> Garch11Result:
    """Fit GARCH(1,1) by Gaussian QMLE and forecast conditional variance.

    The implementation deliberately has no ARCH-package dependency. It is a
    research estimator, not a guarantee that returns are Gaussian.
    """
    values = np.asarray(log_returns, dtype=float).reshape(-1)
    if forecast_horizon < 1:
        raise ValueError("forecast_horizon must be >= 1")
    if values.size < 100:
        raise ValueError("GARCH(1,1) requires at least 100 observations")
    if not np.isfinite(values).all():
        raise ValueError("log_returns must contain only finite values")
    if float(np.var(values)) <= 1e-14:
        raise ValueError("log_returns must have non-zero variance")

    # Center returns; conditional variance is fitted to mean-adjusted residuals.
    residuals = values - float(np.mean(values))
    sample_var = max(float(np.var(residuals)), 1e-12)

    def unpack(theta):
        omega = float(np.exp(np.clip(theta[0], -30.0, 5.0))) * sample_var
        # Softmax-like mapping guarantees alpha >= 0, beta >= 0 and alpha+beta < 1.
        ea = float(np.exp(np.clip(theta[1], -30.0, 30.0)))
        eb = float(np.exp(np.clip(theta[2], -30.0, 30.0)))
        denominator = 1.0 + ea + eb
        alpha = 0.999 * ea / denominator
        beta = 0.999 * eb / denominator
        return omega, alpha, beta

    def variance_path(params):
        omega, alpha, beta = params
        variances = np.empty(values.size, dtype=float)
        variances[0] = sample_var
        for index in range(1, values.size):
            variances[index] = (
                omega + alpha * residuals[index - 1] ** 2 + beta * variances[index - 1]
            )
        return np.maximum(variances, 1e-14)

    def objective(theta):
        params = unpack(theta)
        variances = variance_path(params)
        # Omit first observation because its variance is initialized from sample variance.
        return float(0.5 * np.sum(
            np.log(2.0 * np.pi) + np.log(variances[1:]) + residuals[1:] ** 2 / variances[1:]
        ))

    initial = np.array([
        np.log(0.05),
        np.log(0.08 / 0.82),
        np.log(0.82 / 0.08),
    ])
    result = minimize(objective, initial, method="L-BFGS-B", options={"maxiter": 2000})
    if not np.isfinite(result.fun):
        raise RuntimeError("GARCH optimization produced a non-finite objective")

    omega, alpha, beta = unpack(result.x)
    variances = variance_path((omega, alpha, beta))
    next_variance = omega + alpha * residuals[-1] ** 2 + beta * variances[-1]
    forecasts = []
    for _ in range(forecast_horizon):
        next_variance = max(float(next_variance), 1e-14)
        forecasts.append(next_variance)
        next_variance = omega + (alpha + beta) * next_variance

    return Garch11Result(
        omega=omega,
        alpha=alpha,
        beta=beta,
        persistence=alpha + beta,
        last_conditional_variance=float(variances[-1]),
        forecast_variances=tuple(forecasts),
        converged=bool(result.success),
        observations=int(values.size),
        log_likelihood=float(-result.fun),
    )
