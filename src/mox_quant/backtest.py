from __future__ import annotations

import numpy as np
import pandas as pd


def simulate_directional_strategy(
    frame: pd.DataFrame,
    probability_up: pd.Series,
    entry_threshold: float = 0.60,
    exit_threshold: float = 0.45,
    fee_bps: float = 5.0,
    slippage_bps: float = 2.0,
    funding_rate: pd.Series | None = None,
) -> dict:
    """Next-bar execution simulation with hysteresis and explicit trading costs."""
    if not 0.5 < entry_threshold < 1:
        raise ValueError("entry_threshold must be between 0.5 and 1")
    if not 0 < exit_threshold < 0.5:
        raise ValueError("exit_threshold must be between 0 and 0.5")
    if len(frame) != len(probability_up):
        raise ValueError("frame and probability_up must have equal length")
    data = frame[["close"]].copy()
    probabilities = probability_up.to_numpy(dtype=float)
    desired = np.zeros(len(data), dtype=float)
    state = 0.0
    for i, p_up in enumerate(probabilities):
        if not np.isfinite(p_up):
            state = 0.0
        elif state == 0:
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
        funding = funding_rate.reindex(data.index).fillna(0) * position
    strategy_return = position * market_return - costs - funding
    equity = (1 + strategy_return).cumprod()
    drawdown = equity / equity.cummax() - 1
    std = strategy_return.std(ddof=1)
    annualizer = np.sqrt(365 * 24 * 12)
    return {
        "bars": int(len(data)),
        "total_return": float(equity.iloc[-1] - 1) if len(equity) else 0.0,
        "max_drawdown": float(drawdown.min()) if len(drawdown) else 0.0,
        "annualized_volatility": float(std * annualizer) if np.isfinite(std) else 0.0,
        "sharpe": float(strategy_return.mean() / std * annualizer) if std and np.isfinite(std) else 0.0,
        "trades": int((turnover > 0).sum()),
        "exposure": float((position != 0).mean()) if len(position) else 0.0,
        "equity_curve": equity,
    }
