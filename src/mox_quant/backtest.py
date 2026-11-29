from __future__ import annotations

import numpy as np
import pandas as pd


def simulate_directional_strategy(
    frame: pd.DataFrame,
    probability_up: pd.Series,
    entry_threshold: float = 0.60,
    exit_threshold: float = 0.50,
    fee_bps: float = 5.0,
    slippage_bps: float = 2.0,
    funding_rate: pd.Series | None = None,
) -> dict:
    """Simple next-bar execution simulation; signals are shifted to prevent same-bar fills."""
    if not 0.5 < entry_threshold < 1:
        raise ValueError("entry_threshold must be between 0.5 and 1")
    if not 0 <= exit_threshold <= 0.5:
        raise ValueError("exit_threshold must be between 0 and 0.5")
    if len(frame) != len(probability_up):
        raise ValueError("frame and probability_up must have equal length")
    data = frame[["close"]].copy()
    data["p_up"] = probability_up.to_numpy()
    desired = np.where(data.p_up >= entry_threshold, 1,
              np.where(data.p_up <= 1-entry_threshold, -1, 0))
    # A weak edge closes an existing position; execution starts on the next bar.
    desired = np.where((data.p_up > exit_threshold) & (data.p_up < 1-exit_threshold), 0, desired)
    position = pd.Series(desired, index=data.index).shift(1).fillna(0)
    market_return = data.close.pct_change().fillna(0)
    turnover = position.diff().abs().fillna(position.abs())
    cost_rate = (fee_bps + slippage_bps) / 10_000
    costs = turnover * cost_rate
    funding = pd.Series(0.0, index=data.index)
    if funding_rate is not None:
        funding = funding_rate.reindex(data.index).fillna(0) * position
    strategy_return = position * market_return - costs - funding
    equity = (1 + strategy_return).cumprod()
    drawdown = equity / equity.cummax() - 1
    total_return = float(equity.iloc[-1] - 1) if len(equity) else 0.0
    volatility = float(strategy_return.std(ddof=1) * np.sqrt(365*24*12)) if len(strategy_return) > 1 else 0.0
    sharpe = float(strategy_return.mean() / strategy_return.std(ddof=1) * np.sqrt(365*24*12)) if strategy_return.std(ddof=1) > 0 else 0.0
    return {
        "bars": int(len(data)), "total_return": total_return, "max_drawdown": float(drawdown.min()),
        "annualized_volatility": volatility, "sharpe": sharpe,
        "trades": int((turnover > 0).sum()), "exposure": float((position != 0).mean()),
        "equity_curve": equity,
    }
