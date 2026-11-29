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

    def fetch_klines(self, symbol: str, interval: str, start_ms: int, end_ms: int | None = None):
        symbol = symbol.upper()
        if symbol not in SUPPORTED_SYMBOLS:
            raise ValueError(f"Unsupported symbol {symbol}; supported: {sorted(SUPPORTED_SYMBOLS)}")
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
                break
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
        # Never train on an unfinished candle.
        return frame[frame["close_time"] < pd.Timestamp.now(tz="UTC")].reset_index(drop=True)

    def fetch_funding(self, symbol: str, start_ms: int, end_ms: int | None = None):
        rows = self._get("/fapi/v1/fundingRate", {
            "symbol": symbol.upper(), "startTime": start_ms,
            "endTime": end_ms or int(datetime.now(timezone.utc).timestamp() * 1000), "limit": 1000,
        })
        frame = pd.DataFrame(rows)
        if not frame.empty:
            frame["fundingTime"] = pd.to_datetime(frame["fundingTime"], unit="ms", utc=True)
            frame["fundingRate"] = pd.to_numeric(frame["fundingRate"], errors="coerce")
        return frame

    def fetch_open_interest(self, symbol: str):
        return self._get("/fapi/v1/openInterest", {"symbol": symbol.upper()})

    def fetch_mark_price(self, symbol: str):
        return self._get("/fapi/v1/premiumIndex", {"symbol": symbol.upper()})

    def collect(self, symbol: str, interval: str, days: int):
        start = datetime.now(timezone.utc) - timedelta(days=days)
        return self.fetch_klines(symbol, interval, int(start.timestamp() * 1000))
