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
    ema12, ema26 = close.ewm(span=12, adjust=False).mean(), close.ewm(span=26, adjust=False).mean()
    macd = ema12 - ema26
    signal = macd.ewm(span=9, adjust=False).mean()
    df["macd_norm"], df["macd_signal_norm"] = macd / close, signal / close
    df["macd_hist_norm"] = (macd - signal) / close
    mid, std = close.rolling(20).mean(), close.rolling(20).std()
    df["bb_width"] = 4 * std / mid
    df["bb_position"] = (close - (mid - 2 * std)) / (4 * std).replace(0, np.nan)
    prev = close.shift(1)
    tr = pd.concat([high - low, (high - prev).abs(), (low - prev).abs()], axis=1).max(axis=1)
    df["atr_pct"] = tr.rolling(14).mean() / close
    df["volatility_12"] = df["ret_1"].rolling(12).std()
    df["volatility_48"] = df["ret_1"].rolling(48).std()
    df["volume_z_24"] = (volume - volume.rolling(24).mean()) / volume.rolling(24).std().replace(0, np.nan)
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
