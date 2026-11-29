from __future__ import annotations

import json
import math
import sqlite3
from contextlib import contextmanager
from pathlib import Path
from typing import Iterator

import pandas as pd


class MarketStore:
    """Local SQLite store for source records, deduplication and collection history."""

    def __init__(self, path: Path):
        self.path = Path(path)
        self.path.parent.mkdir(parents=True, exist_ok=True)
        self._initialize()

    @contextmanager
    def _connect(self) -> Iterator[sqlite3.Connection]:
        connection = sqlite3.connect(self.path, timeout=30)
        try:
            connection.execute("PRAGMA journal_mode=WAL")
            connection.execute("PRAGMA foreign_keys=ON")
            yield connection
            connection.commit()
        except Exception:
            connection.rollback()
            raise
        finally:
            connection.close()

    def _initialize(self):
        with self._connect() as db:
            db.executescript("""
                CREATE TABLE IF NOT EXISTS candles (
                    symbol TEXT NOT NULL, interval TEXT NOT NULL, open_time TEXT NOT NULL,
                    payload TEXT NOT NULL, PRIMARY KEY(symbol, interval, open_time)
                );
                CREATE TABLE IF NOT EXISTS funding (
                    symbol TEXT NOT NULL, funding_time TEXT NOT NULL, rate REAL NOT NULL,
                    mark_price REAL, PRIMARY KEY(symbol, funding_time)
                );
                CREATE TABLE IF NOT EXISTS open_interest (
                    symbol TEXT NOT NULL, period TEXT NOT NULL, timestamp TEXT NOT NULL,
                    amount REAL, value REAL, PRIMARY KEY(symbol, period, timestamp)
                );
                CREATE TABLE IF NOT EXISTS news (
                    id TEXT PRIMARY KEY, source_feed TEXT NOT NULL, published_at TEXT,
                    fetched_at TEXT NOT NULL, title TEXT NOT NULL, url TEXT,
                    assets_json TEXT NOT NULL, sentiment_score REAL NOT NULL,
                    sentiment_method TEXT NOT NULL
                );
                CREATE TABLE IF NOT EXISTS collection_runs (
                    id INTEGER PRIMARY KEY AUTOINCREMENT, dataset TEXT NOT NULL,
                    started_at TEXT NOT NULL, finished_at TEXT NOT NULL,
                    rows_written INTEGER NOT NULL, status TEXT NOT NULL, details TEXT
                );
                CREATE INDEX IF NOT EXISTS idx_news_published ON news(published_at);
                CREATE INDEX IF NOT EXISTS idx_candles_time ON candles(symbol, interval, open_time);
            """)

    def upsert_candles(self, symbol: str, interval: str, frame: pd.DataFrame) -> int:
        if frame.empty:
            return 0
        records = []
        for row in frame.to_dict(orient="records"):
            stamp = pd.Timestamp(row["open_time"]).isoformat()
            payload = {
                key: (value.isoformat() if isinstance(value, pd.Timestamp) else
                      None if pd.isna(value) else
                      value.item() if hasattr(value, "item") else value)
                for key, value in row.items()
            }
            records.append((symbol, interval, stamp, json.dumps(payload, allow_nan=False)))
        with self._connect() as db:
            db.executemany(
                "INSERT INTO candles(symbol, interval, open_time, payload) VALUES(?,?,?,?) "
                "ON CONFLICT(symbol, interval, open_time) DO UPDATE SET payload=excluded.payload",
                records,
            )
        return len(records)

    def load_candles(self, symbol: str, interval: str) -> pd.DataFrame:
        with self._connect() as db:
            rows = db.execute(
                "SELECT payload FROM candles WHERE symbol=? AND interval=? ORDER BY open_time",
                (symbol, interval),
            ).fetchall()
        if not rows:
            return pd.DataFrame()
        frame = pd.DataFrame([json.loads(row[0]) for row in rows])
        for column in ("open_time", "close_time"):
            if column in frame:
                frame[column] = pd.to_datetime(frame[column], utc=True)
        return frame

    def upsert_funding(self, symbol: str, frame: pd.DataFrame) -> int:
        if frame.empty:
            return 0
        rows = []
        for item in frame.to_dict(orient="records"):
            funding_time = pd.Timestamp(item["fundingTime"])
            rate = float(item["fundingRate"])
            mark = item.get("markPrice")
            mark_missing = mark is None or (isinstance(mark, str) and not mark.strip()) or pd.isna(mark)
            mark_price = None if mark_missing else float(mark)
            if pd.isna(funding_time) or not math.isfinite(rate):
                raise ValueError("Funding observations require valid timestamps and finite rates.")
            if mark_price is not None and (not math.isfinite(mark_price) or mark_price < 0):
                raise ValueError("Funding mark prices must be finite and non-negative when present.")
            rows.append((symbol, funding_time.isoformat(), rate, mark_price))
        with self._connect() as db:
            db.executemany(
                "INSERT INTO funding VALUES(?,?,?,?) "
                "ON CONFLICT(symbol,funding_time) DO UPDATE SET "
                "rate=excluded.rate,mark_price=excluded.mark_price",
                rows,
            )
        return len(rows)

    def load_funding(self, symbol: str) -> pd.DataFrame:
        with self._connect() as db:
            frame = pd.read_sql_query(
                "SELECT funding_time AS fundingTime, rate AS fundingRate, mark_price AS markPrice "
                "FROM funding WHERE symbol=? ORDER BY funding_time", db, params=(symbol,),
            )
        if not frame.empty:
            frame["fundingTime"] = pd.to_datetime(frame["fundingTime"], utc=True)
        return frame

    def upsert_open_interest(self, symbol: str, period: str, frame: pd.DataFrame) -> int:
        if frame.empty:
            return 0
        rows = []
        for item in frame.to_dict(orient="records"):
            timestamp = pd.Timestamp(item["timestamp"])
            amount = float(item["sumOpenInterest"])
            value = float(item["sumOpenInterestValue"])
            if pd.isna(timestamp) or not math.isfinite(amount) or not math.isfinite(value) or amount <= 0 or value <= 0:
                raise ValueError("Open-interest observations require valid timestamps and positive finite values.")
            rows.append((symbol, period, timestamp.isoformat(), amount, value))
        with self._connect() as db:
            db.executemany(
                "INSERT INTO open_interest VALUES(?,?,?,?,?) "
                "ON CONFLICT(symbol,period,timestamp) DO UPDATE SET "
                "amount=excluded.amount,value=excluded.value",
                rows,
            )
        return len(rows)

    def load_open_interest(self, symbol: str, period: str) -> pd.DataFrame:
        with self._connect() as db:
            frame = pd.read_sql_query(
                "SELECT timestamp,amount AS sumOpenInterest,value AS sumOpenInterestValue "
                "FROM open_interest WHERE symbol=? AND period=? ORDER BY timestamp",
                db, params=(symbol, period),
            )
        if not frame.empty:
            frame["timestamp"] = pd.to_datetime(frame["timestamp"], utc=True)
        return frame

    def upsert_news(self, items: list[dict]) -> int:
        from datetime import datetime, timezone
        fetched = datetime.now(timezone.utc).isoformat()
        rows = []
        for item in items:
            score = float(item.get("sentiment_score", 0))
            if not math.isfinite(score) or not -1.0 <= score <= 1.0:
                raise ValueError("News sentiment scores must be finite values in [-1, 1].")
            rows.append((
                item["id"], item["source_feed"], item.get("published_at"), fetched,
                item["title"], item.get("url"), json.dumps(item.get("assets", [])),
                score, item.get("sentiment_method", "unknown"),
            ))
        if not rows:
            return 0
        with self._connect() as db:
            cursor = db.executemany("INSERT OR IGNORE INTO news VALUES(?,?,?,?,?,?,?,?,?)", rows)
            return max(cursor.rowcount, 0)

    def load_news(self, since: str | None = None) -> pd.DataFrame:
        query, params = "SELECT * FROM news", ()
        if since:
            query += " WHERE published_at >= ?"
            params = (since,)
        query += " ORDER BY published_at DESC"
        with self._connect() as db:
            return pd.read_sql_query(query, db, params=params)

    def record_run(self, dataset: str, started_at: str, finished_at: str,
                   rows_written: int, status: str, details: str = "") -> None:
        with self._connect() as db:
            db.execute(
                "INSERT INTO collection_runs(dataset,started_at,finished_at,rows_written,status,details) "
                "VALUES(?,?,?,?,?,?)",
                (dataset, started_at, finished_at, rows_written, status, details),
            )
