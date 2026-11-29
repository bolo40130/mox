from __future__ import annotations

import numpy as np


def simulate_correlated_price_paths(
    log_returns,
    start_prices,
    steps: int = 30,
    n_paths: int = 10_000,
    seed: int = 42,
) -> np.ndarray:
    """Bootstrap paired historical log returns into correlated price paths.

    Parameters
    ----------
    log_returns:
        Array shaped (observations, assets). Each row is sampled as a unit,
        preserving contemporaneous cross-asset dependence and empirical tails.
    start_prices:
        Positive starting price for each asset, shape (assets,).
    Returns
    -------
    Array shaped (steps + 1, n_paths, assets), including initial prices.
    """
    returns = np.asarray(log_returns, dtype=float)
    prices = np.asarray(start_prices, dtype=float).reshape(-1)
    if returns.ndim == 1:
        returns = returns.reshape(-1, 1)
    if returns.ndim != 2 or returns.shape[0] < 30:
        raise ValueError("log_returns must have shape (at least 30 observations, assets)")
    if returns.shape[1] != prices.size:
        raise ValueError("start_prices must contain one price per return column")
    if not np.isfinite(returns).all():
        raise ValueError("log_returns must contain only finite values")
    if not np.isfinite(prices).all() or np.any(prices <= 0):
        raise ValueError("start_prices must be finite and strictly positive")
    if steps < 1 or n_paths < 1:
        raise ValueError("steps and n_paths must be >= 1")

    rng = np.random.default_rng(seed)
    # Sample whole rows, not each asset independently: BTC/ETH co-movement remains.
    sampled = rng.integers(0, returns.shape[0], size=(steps, n_paths))
    path_returns = returns[sampled, :]  # (steps, paths, assets)
    cumulative = np.cumsum(path_returns, axis=0)
    paths = prices[None, None, :] * np.exp(cumulative)
    initial = np.broadcast_to(prices, (1, n_paths, prices.size)).copy()
    return np.concatenate([initial, paths], axis=0)


def summarize_terminal_risk(paths, start_prices=None) -> dict:
    """Summarize terminal prices and loss frequencies for simulated paths."""
    values = np.asarray(paths, dtype=float)
    if values.ndim == 2:
        values = values[:, :, None]
    if values.ndim != 3 or values.shape[0] < 2:
        raise ValueError("paths must have shape (steps + 1, paths, assets)")
    if not np.isfinite(values).all() or np.any(values <= 0):
        raise ValueError("paths must contain finite positive prices")
    initial = values[0, 0, :] if start_prices is None else np.asarray(start_prices, dtype=float)
    if initial.shape != (values.shape[2],) or np.any(initial <= 0):
        raise ValueError("start_prices must match the number of assets and be positive")
    terminal = values[-1, :, :]
    output = {}
    for asset in range(values.shape[2]):
        column = terminal[:, asset]
        output[str(asset)] = {
            "p05": float(np.percentile(column, 5)),
            "p50": float(np.percentile(column, 50)),
            "p95": float(np.percentile(column, 95)),
            "probability_below_start": float(np.mean(column < initial[asset])),
            "expected_terminal_price": float(np.mean(column)),
        }
    return output
