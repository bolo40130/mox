from __future__ import annotations

import numpy as np
import pandas as pd


def _rsi(close: pd.Series, period: int = 14) -> pd.Series:
    delta = close.diff()
    gain = delta.clip(lower=0).ewm(alpha=1 / period, adjust=False, min_periods=period).mean()
    loss = (-delta.clip(upper=0)).ewm(alpha=1 / period, adjust=False, min_periods=period).mean()
    rs = gain / loss.replace(0, np.nan)
    return 100 - 100 / (1 + rs)


def build_features(frame: pd.DataFrame) -> pd.DataFrame:
    """Causal features only: every row uses its timestamp and earlier observations."""
    if frame.empty:
        return frame.copy()
    df = frame.copy().sort_values("open_time").reset_index(drop=True)
    close, high, low, volume = (df[c].astype(float) for c in ("close", "high", "low", "volume"))
    log_close = np.log(close.replace(0, np.nan))
    for n in (1, 2, 3, 6, 12, 24, 48):
        df[f"ret_{n}"] = log_close.diff(n)
    for n in (9, 21, 50, 100, 200):
        ema = close.ewm(span=n, adjust=False, min_periods=n).mean()
        df[f"ema_gap_{n}"] = close / ema - 1
    df["rsi_14"] = _rsi(close)

    ema12 = close.ewm(span=12, adjust=False).mean()
    ema26 = close.ewm(span=26, adjust=False).mean()
    macd = ema12 - ema26
    signal = macd.ewm(span=9, adjust=False).mean()
    df["macd_norm"], df["macd_signal_norm"] = macd / close, signal / close
    df["macd_hist_norm"] = (macd - signal) / close

    mid, std = close.rolling(20).mean(), close.rolling(20).std()
    df["bb_width"] = 4 * std / mid
    df["bb_position"] = (close - (mid - 2 * std)) / (4 * std).replace(0, np.nan)

    previous_close = close.shift(1)
    true_range = pd.concat([
        high - low, (high - previous_close).abs(), (low - previous_close).abs(),
    ], axis=1).max(axis=1)
    atr = true_range.ewm(alpha=1/14, adjust=False, min_periods=14).mean()
    df["atr_pct"] = atr / close

    up_move = high.diff()
    down_move = -low.diff()
    plus_dm = up_move.where((up_move > down_move) & (up_move > 0), 0.0)
    minus_dm = down_move.where((down_move > up_move) & (down_move > 0), 0.0)
    plus_di = 100 * plus_dm.ewm(alpha=1/14, adjust=False, min_periods=14).mean() / atr
    minus_di = 100 * minus_dm.ewm(alpha=1/14, adjust=False, min_periods=14).mean() / atr
    dx = 100 * (plus_di - minus_di).abs() / (plus_di + minus_di).replace(0, np.nan)
    df["adx_14"] = dx.ewm(alpha=1/14, adjust=False, min_periods=14).mean()
    df["plus_di_14"] = plus_di
    df["minus_di_14"] = minus_di

    lowest_14, highest_14 = low.rolling(14).min(), high.rolling(14).max()
    stoch_range = (highest_14 - lowest_14).replace(0, np.nan)
    df["stoch_k_14"] = 100 * (close - lowest_14) / stoch_range
    df["stoch_d_3"] = df["stoch_k_14"].rolling(3).mean()

    typical_price = (high + low + close) / 3
    rolling_volume = volume.rolling(24).sum()
    rolling_vwap = (typical_price * volume).rolling(24).sum() / rolling_volume.replace(0, np.nan)
    df["vwap_gap_24"] = close / rolling_vwap - 1
    obv = (np.sign(close.diff()).fillna(0) * volume).cumsum()
    df["obv_change_24"] = obv.diff(24) / rolling_volume.replace(0, np.nan)

    donchian_low, donchian_high = low.rolling(20).min(), high.rolling(20).max()
    df["donchian_position_20"] = (
        (close - donchian_low) / (donchian_high - donchian_low).replace(0, np.nan)
    )
    money_flow_multiplier = (
        ((close - low) - (high - close)) / (high - low).replace(0, np.nan)
    )
    df["cmf_20"] = (
        (money_flow_multiplier * volume).rolling(20).sum()
        / volume.rolling(20).sum().replace(0, np.nan)
    )

    df["volatility_12"] = df["ret_1"].rolling(12).std()
    df["volatility_48"] = df["ret_1"].rolling(48).std()
    df["volume_z_24"] = (
        (volume - volume.rolling(24).mean()) / volume.rolling(24).std().replace(0, np.nan)
    )
    df["taker_buy_ratio"] = df["taker_buy_base"] / volume.replace(0, np.nan)
    hour = df["open_time"].dt.hour
    dow = df["open_time"].dt.dayofweek
    df["hour_sin"], df["hour_cos"] = np.sin(2*np.pi*hour/24), np.cos(2*np.pi*hour/24)
    df["day_sin"], df["day_cos"] = np.sin(2*np.pi*dow/7), np.cos(2*np.pi*dow/7)
    return df.replace([np.inf, -np.inf], np.nan)


def add_direction_target(frame: pd.DataFrame, horizon_bars: int) -> pd.DataFrame:
    if horizon_bars < 1:
        raise ValueError("horizon_bars must be >= 1")
    df = frame.copy()
    future_return = df["close"].shift(-horizon_bars) / df["close"] - 1
    df["future_return"] = future_return
    df["target"] = (future_return > 0).astype(float)
    df.loc[future_return.isna(), "target"] = np.nan
    return df
