from __future__ import annotations

import time
from datetime import datetime, timedelta, timezone

import httpx
import pandas as pd

from mox_quant.config import settings

SUPPORTED_SYMBOLS = {"BTCUSDT", "ETHUSDT"}
INTERVAL_MS = {
    "1m": 60_000, "3m": 180_000, "5m": 300_000, "15m": 900_000,
    "30m": 1_800_000, "1h": 3_600_000, "2h": 7_200_000,
    "4h": 14_400_000, "1d": 86_400_000,
}
COLUMNS = [
    "open_time", "open", "high", "low", "close", "volume", "close_time",
    "quote_volume", "trades", "taker_buy_base", "taker_buy_quote", "ignore",
]


class BinanceDataError(RuntimeError):
    pass


class BinanceFuturesClient:
    """Read-only public market-data adapter; no exchange order methods."""

    def _get(self, path: str, params: dict | None = None):
        error = None
        for attempt in range(settings.max_retries):
            try:
                response = httpx.get(
                    f"{settings.futures_url}{path}", params=params,
                    timeout=settings.http_timeout, headers={"User-Agent": "mox-quant/0.1"},
                )
                response.raise_for_status()
                return response.json()
            except (httpx.HTTPError, ValueError) as exc:
                error = exc
                if attempt + 1 < settings.max_retries:
                    time.sleep(min(2 ** attempt, 8))
        raise BinanceDataError(f"Request failed for {path}: {error}") from error

    @staticmethod
    def _validate_symbol(symbol: str) -> str:
        symbol = symbol.upper()
        if symbol not in SUPPORTED_SYMBOLS:
            raise ValueError(f"Unsupported symbol {symbol}; supported: {sorted(SUPPORTED_SYMBOLS)}")
        return symbol

    def fetch_klines(self, symbol: str, interval: str, start_ms: int, end_ms: int | None = None):
        symbol = self._validate_symbol(symbol)
        if interval not in INTERVAL_MS:
            raise ValueError(f"Unsupported interval: {interval}")
        now_ms = int(datetime.now(timezone.utc).timestamp() * 1000)
        end_ms = min(end_ms or now_ms, now_ms)
        cursor, rows, step = start_ms, [], INTERVAL_MS[interval]
        while cursor < end_ms:
            batch = self._get("/fapi/v1/klines", {
                "symbol": symbol, "interval": interval, "startTime": cursor,
                "endTime": end_ms, "limit": 1500,
            })
            if not batch:
                break
            rows.extend(batch)
            next_cursor = int(batch[-1][0]) + step
            if next_cursor <= cursor:
                raise BinanceDataError("Kline pagination did not advance; stopping to avoid a loop.")
            cursor = next_cursor
            if len(batch) < 1500:
                break
        frame = pd.DataFrame(rows, columns=COLUMNS)
        if frame.empty:
            return frame
        frame["open_time"] = pd.to_datetime(frame["open_time"], unit="ms", utc=True)
        frame["close_time"] = pd.to_datetime(frame["close_time"], unit="ms", utc=True)
        numeric = [c for c in COLUMNS if c not in {"open_time", "close_time"}]
        frame[numeric] = frame[numeric].apply(pd.to_numeric, errors="coerce")
        frame = frame.drop_duplicates("open_time").sort_values("open_time")
        return frame[frame["close_time"] < pd.Timestamp.now(tz="UTC")].reset_index(drop=True)

    def fetch_funding(self, symbol: str, start_ms: int, end_ms: int | None = None):
        symbol = self._validate_symbol(symbol)
        end_ms = end_ms or int(datetime.now(timezone.utc).timestamp() * 1000)
        cursor, rows = start_ms, []
        while cursor < end_ms:
            batch = self._get("/fapi/v1/fundingRate", {
                "symbol": symbol, "startTime": cursor, "endTime": end_ms, "limit": 1000,
            })
            if not batch:
                break
            rows.extend(batch)
            next_cursor = int(batch[-1]["fundingTime"]) + 1
            if next_cursor <= cursor:
                raise BinanceDataError("Funding pagination did not advance.")
            cursor = next_cursor
            if len(batch) < 1000:
                break
        frame = pd.DataFrame(rows)
        if not frame.empty:
            frame["fundingTime"] = pd.to_datetime(frame["fundingTime"], unit="ms", utc=True)
            frame["fundingRate"] = pd.to_numeric(frame["fundingRate"], errors="coerce")
            if "markPrice" in frame:
                frame["markPrice"] = pd.to_numeric(frame["markPrice"], errors="coerce")
            frame = frame.drop_duplicates("fundingTime").sort_values("fundingTime").reset_index(drop=True)
        return frame

    def fetch_open_interest(self, symbol: str):
        return self._get("/fapi/v1/openInterest", {"symbol": self._validate_symbol(symbol)})

    def fetch_open_interest_history(self, symbol: str, period: str, start_ms: int, end_ms: int | None = None):
        symbol = self._validate_symbol(symbol)
        if period not in {"5m", "15m", "30m", "1h", "2h", "4h", "6h", "12h", "1d"}:
            raise ValueError(f"Unsupported open-interest period: {period}")
        end_ms = end_ms or int(datetime.now(timezone.utc).timestamp() * 1000)
        cursor, rows = start_ms, []
        while cursor < end_ms:
            batch = self._get("/futures/data/openInterestHist", {
                "symbol": symbol, "period": period, "startTime": cursor,
                "endTime": end_ms, "limit": 500,
            })
            if not batch:
                break
            rows.extend(batch)
            next_cursor = int(batch[-1]["timestamp"]) + 1
            if next_cursor <= cursor:
                raise BinanceDataError("Open-interest pagination did not advance.")
            cursor = next_cursor
            if len(batch) < 500:
                break
        frame = pd.DataFrame(rows)
        if not frame.empty:
            frame["timestamp"] = pd.to_datetime(frame["timestamp"], unit="ms", utc=True)
            for column in ("sumOpenInterest", "sumOpenInterestValue"):
                frame[column] = pd.to_numeric(frame[column], errors="coerce")
            frame = frame.drop_duplicates("timestamp").sort_values("timestamp").reset_index(drop=True)
        return frame

    def fetch_24h_ticker(self, symbol: str):
        """Return the public 24-hour rolling ticker statistics for one perpetual symbol."""
        return self._get("/fapi/v1/ticker/24hr", {"symbol": self._validate_symbol(symbol)})

    def fetch_mark_price(self, symbol: str):
        return self._get("/fapi/v1/premiumIndex", {"symbol": self._validate_symbol(symbol)})

    def fetch_order_book(self, symbol: str, limit: int = 100):
        if limit not in {5, 10, 20, 50, 100, 500, 1000}:
            raise ValueError("Unsupported order-book depth limit.")
        return self._get("/fapi/v1/depth", {"symbol": self._validate_symbol(symbol), "limit": limit})

    def collect(self, symbol: str, interval: str, days: int):
        if days < 1:
            raise ValueError("days must be >= 1")
        start = datetime.now(timezone.utc) - timedelta(days=days)
        return self.fetch_klines(symbol, interval, int(start.timestamp() * 1000))
