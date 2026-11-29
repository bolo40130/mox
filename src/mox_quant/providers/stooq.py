from __future__ import annotations

from datetime import datetime, timedelta, timezone
from io import StringIO

import httpx
import numpy as np
import pandas as pd


class StooqDataError(RuntimeError):
    pass


class StooqEquityClient:
    """Read-only daily equity candles from Stooq's public CSV endpoint."""

    base_url = "https://stooq.com/q/d/l/"

    @staticmethod
    def normalize_symbol(symbol: str) -> str:
        value = symbol.strip().lower()
        if not value:
            raise ValueError("A stock ticker is required.")
        if "." not in value:
            value = f"{value}.us"
        if not all(part.isalnum() for part in value.split(".")) or len(value) > 24:
            raise ValueError("Invalid Stooq ticker format.")
        return value

    @staticmethod
    def parse_csv(payload: str) -> pd.DataFrame:
        if not payload.strip() or payload.lstrip().startswith("No data"):
            return pd.DataFrame()
        try:
            frame = pd.read_csv(StringIO(payload))
        except (ValueError, pd.errors.ParserError) as exc:
            raise StooqDataError("Stooq returned malformed CSV data.") from exc
        required = {"Date", "Open", "High", "Low", "Close", "Volume"}
        if not required.issubset(frame.columns):
            raise StooqDataError("Stooq CSV is missing required OHLCV columns.")
        frame = frame.rename(columns={
            "Date": "open_time", "Open": "open", "High": "high", "Low": "low",
            "Close": "close", "Volume": "volume",
        })
        frame["open_time"] = pd.to_datetime(frame["open_time"], utc=True, errors="coerce")
        numeric = ["open", "high", "low", "close", "volume"]
        frame[numeric] = frame[numeric].apply(pd.to_numeric, errors="coerce")
        frame = frame.dropna(subset=["open_time", *numeric]).sort_values("open_time")
        frame = frame.drop_duplicates("open_time").reset_index(drop=True)
        if frame.empty:
            return frame
        values = frame[numeric].to_numpy(dtype=float)
        valid = (
            np.isfinite(values).all(axis=1)
            & (frame[["open", "high", "low", "close"]].to_numpy(dtype=float) > 0).all(axis=1)
            & (frame["volume"].to_numpy(dtype=float) >= 0)
            & (frame["high"].to_numpy(dtype=float) >= frame[["open", "close", "low"]].max(axis=1).to_numpy())
            & (frame["low"].to_numpy(dtype=float) <= frame[["open", "close", "high"]].min(axis=1).to_numpy())
        )
        frame = frame.loc[valid].copy()
        frame["close_time"] = frame["open_time"] + pd.Timedelta(days=1) - pd.Timedelta(milliseconds=1)
        frame["quote_volume"] = frame["close"] * frame["volume"]
        frame["trades"] = 0
        frame["taker_buy_base"] = 0.0
        frame["taker_buy_quote"] = 0.0
        frame["ignore"] = 0.0
        return frame[[
            "open_time", "open", "high", "low", "close", "volume", "close_time",
            "quote_volume", "trades", "taker_buy_base", "taker_buy_quote", "ignore",
        ]]

    def fetch_daily(self, symbol: str, days: int = 730) -> pd.DataFrame:
        if not 30 <= days <= 5_000:
            raise ValueError("Stock history days must be between 30 and 5000.")
        ticker = self.normalize_symbol(symbol)
        response = httpx.get(
            self.base_url, params={"s": ticker, "i": "d"},
            timeout=20.0, headers={"User-Agent": "mox-quant/0.1"},
        )
        try:
            response.raise_for_status()
        except httpx.HTTPError as exc:
            raise StooqDataError(f"Stooq request failed: {exc}") from exc
        frame = self.parse_csv(response.text)
        if frame.empty:
            raise StooqDataError(f"No daily stock history returned for {ticker}.")
        cutoff = pd.Timestamp(datetime.now(timezone.utc) - timedelta(days=days))
        now = pd.Timestamp.now(tz="UTC")
        # Stooq daily bars can include the current trading day; keep only completed UTC days.
        frame = frame.loc[(frame["open_time"] >= cutoff) & (frame["close_time"] < now)].reset_index(drop=True)
        if len(frame) < 30:
            raise StooqDataError(f"Only {len(frame)} completed daily bars available for {ticker}.")
        return frame
