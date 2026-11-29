from __future__ import annotations

import numpy as np
import pandas as pd

from mox_quant.providers.binance import INTERVAL_MS


def simulate_directional_strategy(
    frame: pd.DataFrame,
    probability_up: pd.Series,
    entry_threshold: float = 0.60,
    exit_threshold: float = 0.45,
    fee_bps: float = 5.0,
    slippage_bps: float = 2.0,
    funding_rate: pd.Series | None = None,
    interval: str = "5m",
) -> dict:
    """Next-bar execution simulation with hysteresis and explicit trading costs."""
    if interval not in INTERVAL_MS:
        raise ValueError(f"Unsupported interval: {interval}")
    if not 0.5 < entry_threshold < 1:
        raise ValueError("entry_threshold must be between 0.5 and 1")
    if not 0 < exit_threshold < 0.5:
        raise ValueError("exit_threshold must be between 0 and 0.5")
    if len(frame) != len(probability_up):
        raise ValueError("frame and probability_up must have equal length")
    if frame.empty:
        raise ValueError("Cannot backtest an empty frame.")
    if not np.isfinite([fee_bps, slippage_bps]).all() or fee_bps < 0 or slippage_bps < 0:
        raise ValueError("Fees and slippage must be finite, non-negative basis points.")

    close = pd.to_numeric(frame["close"], errors="coerce").to_numpy(dtype=float)
    if not np.isfinite(close).all() or (close <= 0).any():
        raise ValueError("Close prices must be finite and positive.")
    probabilities = probability_up.to_numpy(dtype=float)
    if not np.isfinite(probabilities).all() or ((probabilities < 0) | (probabilities > 1)).any():
        raise ValueError("Probabilities must be finite values between 0 and 1.")

    data = pd.DataFrame({"close": close}, index=frame.index)
    desired = np.zeros(len(data), dtype=float)
    state = 0.0
    for i, p_up in enumerate(probabilities):
        if state == 0:
            if p_up >= entry_threshold:
                state = 1.0
            elif p_up <= 1 - entry_threshold:
                state = -1.0
        elif state == 1:
            if p_up <= 1 - entry_threshold:
                state = -1.0
            elif p_up < exit_threshold:
                state = 0.0
        elif state == -1:
            if p_up >= entry_threshold:
                state = 1.0
            elif p_up > 1 - exit_threshold:
                state = 0.0
        desired[i] = state

    # Decisions from candle t are executed from candle t+1 onward.
    position = pd.Series(desired, index=data.index).shift(1).fillna(0)
    market_return = data.close.pct_change().fillna(0)
    turnover = position.diff().abs().fillna(position.abs())
    costs = turnover * ((fee_bps + slippage_bps) / 10_000)
    funding = pd.Series(0.0, index=data.index)
    if funding_rate is not None:
        funding_values = pd.to_numeric(funding_rate, errors="coerce")
        if not np.isfinite(funding_values.to_numpy(dtype=float)).all():
            raise ValueError("Funding rates must be finite; clean missing or invalid observations first.")
        funding = funding_values.reindex(data.index)
        if funding.isna().any():
            raise ValueError("Funding rates must align with the backtest index; missing rows are not assumed to be zero.")
        funding = funding * position
    strategy_return = position * market_return - costs - funding
    equity = (1 + strategy_return).cumprod()
    drawdown = equity / equity.cummax() - 1
    std = strategy_return.std(ddof=1)
    bars_per_year = 365.25 * 24 * 60 * 60 * 1000 / INTERVAL_MS[interval]
    annualizer = np.sqrt(bars_per_year)
    gains = strategy_return[strategy_return > 0].sum()
    losses = -strategy_return[strategy_return < 0].sum()
    return {
        "bars": int(len(data)),
        "total_return": float(equity.iloc[-1] - 1),
        "max_drawdown": float(drawdown.min()),
        "annualized_volatility": float(std * annualizer) if np.isfinite(std) else 0.0,
        "sharpe": float(strategy_return.mean() / std * annualizer) if std and np.isfinite(std) else 0.0,
        "profit_factor": float(gains / losses) if losses > 0 else None,
        "trades": int((turnover > 0).sum()),
        "exposure": float((position != 0).mean()),
        "equity_curve": equity,
    }
