from __future__ import annotations

import numpy as np
import pandas as pd

from mox_quant.providers.binance import INTERVAL_MS


def align_funding_events(
    open_times: pd.Series,
    funding: pd.DataFrame,
    max_event_gap: str = "12h",
) -> pd.Series:
    """Assign each settlement to its containing candle and reject incomplete coverage."""
    required = {"fundingTime", "fundingRate"}
    if funding is None or funding.empty or not required.issubset(funding.columns):
        raise ValueError("Funding history is required for a cost-aware backtest.")
    times = pd.to_datetime(funding["fundingTime"], utc=True, errors="coerce")
    rates = pd.to_numeric(funding["fundingRate"], errors="coerce")
    if times.isna().any() or not np.isfinite(rates.to_numpy(dtype=float)).all():
        raise ValueError("Funding history contains invalid timestamps or rates.")
    if times.duplicated().any():
        raise ValueError("Funding history contains duplicate settlement timestamps.")
    events = pd.DataFrame({"time": times, "rate": rates}).sort_values("time")
    candles = pd.to_datetime(open_times, utc=True, errors="coerce")
    if candles.isna().any() or candles.empty:
        raise ValueError("Backtest candle timestamps must be valid and non-empty.")
    if not candles.is_monotonic_increasing or candles.duplicated().any():
        raise ValueError("Backtest candle timestamps must be strictly increasing.")

    deltas = candles.diff().dropna()
    if deltas.empty:
        raise ValueError("At least two candle timestamps are required to infer the interval.")
    interval = deltas.mode().iloc[0]
    if interval <= pd.Timedelta(0) or not deltas.eq(interval).all():
        raise ValueError("Backtest candles must form a contiguous, regular interval.")
    gap_limit = pd.Timedelta(max_event_gap)
    if gap_limit <= pd.Timedelta(0):
        raise ValueError("Maximum funding event gap must be positive.")

    start = candles.iloc[0]
    end_exclusive = candles.iloc[-1] + interval
    prior = events.loc[events["time"] <= start, "time"]
    if prior.empty or start - prior.iloc[-1] > gap_limit:
        raise ValueError("Funding history does not cover the beginning of the holdout window.")
    covered = events.loc[
        (events["time"] > prior.iloc[-1]) & (events["time"] < end_exclusive), "time"
    ]
    event_times = pd.DatetimeIndex([prior.iloc[-1], *covered.tolist()])
    if len(event_times) > 1 and (event_times[1:] - event_times[:-1]).max() > gap_limit:
        raise ValueError("Funding history has a settlement gap inside the holdout window.")
    if end_exclusive - event_times[-1] > gap_limit:
        raise ValueError("Funding history does not cover the end of the holdout window.")

    candle_ns = candles.astype("int64").to_numpy()
    interval_ns = interval.value
    aligned = np.zeros(len(candles), dtype=float)
    event_ns = events["time"].astype("int64").to_numpy()
    event_rates = events["rate"].to_numpy(dtype=float)
    for timestamp, rate in zip(event_ns, event_rates, strict=True):
        if timestamp < candle_ns[0] or timestamp >= candle_ns[-1] + interval_ns:
            continue
        candle_index = int(np.searchsorted(candle_ns, timestamp, side="right") - 1)
        if candle_index >= 0 and timestamp < candle_ns[candle_index] + interval_ns:
            aligned[candle_index] += rate
    return pd.Series(aligned, index=open_times.index, dtype=float)


def simulate_directional_strategy(
    frame: pd.DataFrame,
    probability_up: pd.Series,
    entry_threshold: float = 0.60,
    exit_threshold: float = 0.45,
    fee_bps: float = 5.0,
    slippage_bps: float = 2.0,
    funding_rate: pd.Series | None = None,
    interval: str = "5m",
    target_annual_volatility: float | None = None,
    volatility_lookback: int = 48,
    max_exposure: float = 1.0,
) -> dict:
    """Next-bar execution with costs and forced liquidation of the terminal position."""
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
    if not np.isfinite(max_exposure) or not 0 < max_exposure <= 1:
        raise ValueError("max_exposure must be finite and in (0, 1].")
    if target_annual_volatility is not None and (
        not np.isfinite(target_annual_volatility) or target_annual_volatility <= 0
    ):
        raise ValueError("target_annual_volatility must be finite and positive.")
    if volatility_lookback < 2:
        raise ValueError("volatility_lookback must be >= 2.")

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
    base_position = pd.Series(desired, index=data.index).shift(1).fillna(0)
    market_return = data.close.pct_change().fillna(0)
    bars_per_year = 365.25 * 24 * 60 * 60 * 1000 / INTERVAL_MS[interval]
    if target_annual_volatility is None:
        risk_scale = pd.Series(1.0, index=data.index)
    else:
        # Volatility available at bar t uses returns only through bar t-1.
        realized_volatility = market_return.rolling(
            volatility_lookback, min_periods=volatility_lookback
        ).std(ddof=1).shift(1)
        annualized_volatility = realized_volatility * np.sqrt(bars_per_year)
        risk_scale = (target_annual_volatility / annualized_volatility.replace(0, np.nan))
        risk_scale = risk_scale.replace([np.inf, -np.inf], np.nan).fillna(0.0)
        risk_scale = risk_scale.clip(lower=0.0, upper=max_exposure)
    position = base_position * risk_scale
    turnover = position.diff().abs().fillna(position.abs())
    # The reported equity curve is a closed-trade result, not an open mark-to-market
    # snapshot. Charge the final exit at the last available close so terminal exposure
    # cannot avoid its closing fee and slippage.
    turnover.iloc[-1] += abs(float(position.iloc[-1]))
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
        "average_abs_position": float(position.abs().mean()),
        "max_abs_position": float(position.abs().max()),
        "risk_sizing_enabled": target_annual_volatility is not None,
        "equity_curve": equity,
    }
