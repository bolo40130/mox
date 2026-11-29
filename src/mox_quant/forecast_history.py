from __future__ import annotations

import sqlite3
from contextlib import contextmanager
from datetime import datetime, timezone
from pathlib import Path
from typing import Iterator

import numpy as np
import pandas as pd

from mox_quant.providers.binance import INTERVAL_MS


@contextmanager
def _connect(path: Path) -> Iterator[sqlite3.Connection]:
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    db = sqlite3.connect(path, timeout=30)
    try:
        db.execute("PRAGMA journal_mode=WAL")
        yield db
        db.commit()
    except Exception:
        db.rollback()
        raise
    finally:
        db.close()


def initialize_forecast_history(path: Path) -> None:
    with _connect(path) as db:
        db.execute("""
            CREATE TABLE IF NOT EXISTS forecast_history (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                symbol TEXT NOT NULL,
                interval TEXT NOT NULL,
                horizon_bars INTEGER NOT NULL,
                source_open_time TEXT NOT NULL,
                as_of TEXT NOT NULL,
                source_close REAL NOT NULL,
                probability_up REAL NOT NULL,
                expected_return REAL NOT NULL,
                expected_price REAL NOT NULL,
                signal TEXT NOT NULL,
                created_at TEXT NOT NULL,
                actual_close REAL,
                actual_return REAL,
                actual_direction INTEGER,
                evaluated_at TEXT
            )
        """)
        db.execute(
            "CREATE INDEX IF NOT EXISTS idx_forecast_pending "
            "ON forecast_history(symbol, interval, evaluated_at)"
        )
        db.execute(
            "CREATE UNIQUE INDEX IF NOT EXISTS idx_forecast_unique "
            "ON forecast_history(symbol, interval, horizon_bars, source_open_time)"
        )


def record_forecast(path: Path, forecast: dict) -> int:
    initialize_forecast_history(path)
    created = datetime.now(timezone.utc).isoformat()
    source_open_time = forecast.get("source_open_time")
    if not source_open_time:
        duration_ms = INTERVAL_MS[forecast["interval"]]
        source_open_time = (
            pd.Timestamp(forecast["as_of"]) - pd.Timedelta(milliseconds=duration_ms - 1)
        ).isoformat()
    with _connect(path) as db:
        db.execute(
            """INSERT OR IGNORE INTO forecast_history(
                symbol,interval,horizon_bars,source_open_time,as_of,source_close,
                probability_up,expected_return,expected_price,signal,created_at
            ) VALUES(?,?,?,?,?,?,?,?,?,?,?)""",
            (
                forecast["symbol"], forecast["interval"], int(forecast["horizon_bars"]),
                source_open_time, forecast["as_of"], float(forecast["last_close"]),
                float(forecast["probability_up"]), float(forecast["expected_return"]),
                float(forecast["expected_price"]), forecast["signal"], created,
            ),
        )
        row = db.execute(
            """SELECT id FROM forecast_history
               WHERE symbol=? AND interval=? AND horizon_bars=? AND source_open_time=?""",
            (forecast["symbol"], forecast["interval"], int(forecast["horizon_bars"]), source_open_time),
        ).fetchone()
        return int(row[0])


def evaluate_pending_forecasts(
    path: Path,
    candles: pd.DataFrame,
    symbol: str,
    interval: str,
) -> int:
    initialize_forecast_history(path)
    if candles.empty:
        return 0
    if interval not in INTERVAL_MS:
        raise ValueError(f"Unsupported interval: {interval}")
    ordered = candles.sort_values("open_time").reset_index(drop=True).copy()
    ordered["open_time"] = pd.to_datetime(ordered["open_time"], utc=True)
    index_by_time = {stamp.isoformat(): index for index, stamp in enumerate(ordered["open_time"])}
    now = pd.Timestamp.now(tz="UTC")
    with _connect(path) as db:
        pending = db.execute(
            """SELECT id,horizon_bars,source_open_time,source_close
               FROM forecast_history
               WHERE symbol=? AND interval=? AND evaluated_at IS NULL""",
            (symbol, interval),
        ).fetchall()
        resolved = 0
        for forecast_id, horizon, source_time, source_close in pending:
            source_stamp = pd.Timestamp(source_time)
            source_index = index_by_time.get(source_stamp.isoformat())
            if source_index is None:
                continue
            target_index = source_index + int(horizon)
            if target_index >= len(ordered):
                continue
            target = ordered.iloc[target_index]
            expected_open = source_stamp + pd.Timedelta(
                milliseconds=INTERVAL_MS[interval] * int(horizon)
            )
            if target["open_time"] != expected_open or pd.Timestamp(target["close_time"]) > now:
                continue
            actual_close = float(target["close"])
            actual_return = actual_close / float(source_close) - 1
            actual_direction = int(actual_return > 0)
            db.execute(
                """UPDATE forecast_history
                   SET actual_close=?,actual_return=?,actual_direction=?,evaluated_at=?
                   WHERE id=? AND evaluated_at IS NULL""",
                (
                    actual_close, actual_return, actual_direction,
                    datetime.now(timezone.utc).isoformat(), forecast_id,
                ),
            )
            resolved += 1
        return resolved


def forecast_performance(path: Path, symbol: str, interval: str, horizon_bars: int) -> dict:
    initialize_forecast_history(path)
    with _connect(path) as db:
        rows = db.execute(
            """SELECT probability_up,actual_direction,actual_return,expected_return
               FROM forecast_history
               WHERE symbol=? AND interval=? AND horizon_bars=? AND actual_direction IS NOT NULL""",
            (symbol, interval, int(horizon_bars)),
        ).fetchall()
    if not rows:
        return {"resolved_forecasts": 0}
    probabilities = np.asarray([row[0] for row in rows], dtype=float)
    actual = np.asarray([row[1] for row in rows], dtype=int)
    returns = np.asarray([row[2] for row in rows], dtype=float)
    expected_returns = np.asarray([row[3] for row in rows], dtype=float)
    predicted = (probabilities >= 0.5).astype(int)
    edges = (probabilities >= 0.60) | (probabilities <= 0.40)
    return {
        "resolved_forecasts": int(len(rows)),
        "directional_accuracy": float((predicted == actual).mean()),
        "brier_score": float(np.mean((probabilities - actual) ** 2)),
        "edge_coverage": float(edges.mean()),
        "edge_accuracy": float((predicted[edges] == actual[edges]).mean()) if edges.any() else None,
        "expected_return_mae": float(np.mean(np.abs(returns - expected_returns))),
        "average_realized_return": float(returns.mean()),
    }
