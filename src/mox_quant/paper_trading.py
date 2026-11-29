from __future__ import annotations

import hashlib
import math
import sqlite3
import pandas as pd
import uuid
from contextlib import contextmanager
from dataclasses import dataclass
from datetime import datetime, timezone
from pathlib import Path
from typing import Literal

Market = Literal["equity", "perpetual"]
Side = Literal["buy", "sell"]


def _now() -> str:
    return datetime.now(timezone.utc).isoformat()


@dataclass(frozen=True)
class PaperAccount:
    account_id: str
    initial_cash: float
    cash: float
    quote_currency: str


@dataclass(frozen=True)
class PaperPosition:
    symbol: str
    market: Market
    quantity: float
    average_entry: float
    leverage: float


class PaperTradingLedger:
    """A deterministic, local-only paper account. It never submits exchange orders."""

    def __init__(self, path: Path):
        self.path = Path(path)
        self.path.parent.mkdir(parents=True, exist_ok=True)
        self._initialize()

    @contextmanager
    def _connect(self):
        db = sqlite3.connect(self.path, timeout=30)
        db.row_factory = sqlite3.Row
        try:
            db.execute("PRAGMA journal_mode=WAL")
            db.execute("PRAGMA foreign_keys=ON")
            yield db
            db.commit()
        except Exception:
            db.rollback()
            raise
        finally:
            db.close()

    def _initialize(self) -> None:
        with self._connect() as db:
            db.executescript("""
                CREATE TABLE IF NOT EXISTS paper_accounts (
                    account_id TEXT PRIMARY KEY,
                    initial_cash REAL NOT NULL CHECK(initial_cash > 0),
                    cash REAL NOT NULL,
                    quote_currency TEXT NOT NULL,
                    created_at TEXT NOT NULL,
                    enabled INTEGER NOT NULL DEFAULT 1
                );
                CREATE TABLE IF NOT EXISTS paper_positions (
                    account_id TEXT NOT NULL REFERENCES paper_accounts(account_id),
                    symbol TEXT NOT NULL,
                    market TEXT NOT NULL CHECK(market IN ('equity','perpetual')),
                    quantity REAL NOT NULL,
                    average_entry REAL NOT NULL,
                    leverage REAL NOT NULL,
                    updated_at TEXT NOT NULL,
                    PRIMARY KEY(account_id, symbol, market)
                );
                CREATE TABLE IF NOT EXISTS paper_decisions (
                    decision_id TEXT PRIMARY KEY,
                    account_id TEXT NOT NULL REFERENCES paper_accounts(account_id),
                    symbol TEXT NOT NULL,
                    market TEXT NOT NULL,
                    action TEXT NOT NULL,
                    confidence REAL NOT NULL,
                    rationale TEXT NOT NULL,
                    source TEXT NOT NULL,
                    created_at TEXT NOT NULL,
                    order_id INTEGER
                );
                CREATE TABLE IF NOT EXISTS paper_orders (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    account_id TEXT NOT NULL REFERENCES paper_accounts(account_id),
                    decision_id TEXT,
                    client_order_id TEXT NOT NULL,
                    symbol TEXT NOT NULL,
                    market TEXT NOT NULL,
                    side TEXT NOT NULL,
                    quantity REAL NOT NULL,
                    price REAL NOT NULL,
                    notional REAL NOT NULL,
                    fee REAL NOT NULL,
                    realized_pnl REAL NOT NULL,
                    leverage REAL NOT NULL,
                    reason TEXT NOT NULL,
                    created_at TEXT NOT NULL,
                    UNIQUE(account_id, client_order_id)
                );
                CREATE TABLE IF NOT EXISTS paper_funding_cursors (
                    account_id TEXT NOT NULL REFERENCES paper_accounts(account_id),
                    symbol TEXT NOT NULL,
                    last_funding_time TEXT NOT NULL,
                    PRIMARY KEY(account_id, symbol)
                );
                CREATE TABLE IF NOT EXISTS paper_funding_payments (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    account_id TEXT NOT NULL REFERENCES paper_accounts(account_id),
                    symbol TEXT NOT NULL,
                    funding_time TEXT NOT NULL,
                    position_quantity REAL NOT NULL,
                    mark_price REAL NOT NULL,
                    funding_rate REAL NOT NULL,
                    payment REAL NOT NULL,
                    created_at TEXT NOT NULL,
                    UNIQUE(account_id, symbol, funding_time)
                );
                CREATE TABLE IF NOT EXISTS paper_equity_snapshots (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    account_id TEXT NOT NULL REFERENCES paper_accounts(account_id),
                    timestamp TEXT NOT NULL,
                    cash REAL NOT NULL,
                    position_value REAL NOT NULL,
                    unrealized_pnl REAL NOT NULL,
                    equity REAL NOT NULL,
                    gross_exposure REAL NOT NULL,
                    roi REAL NOT NULL
                );
                CREATE INDEX IF NOT EXISTS idx_paper_orders_account_time
                    ON paper_orders(account_id, created_at);
                CREATE INDEX IF NOT EXISTS idx_paper_decisions_account_time
                    ON paper_decisions(account_id, created_at);
                CREATE INDEX IF NOT EXISTS idx_paper_snapshots_account_time
                    ON paper_equity_snapshots(account_id, timestamp);
            """)

    def create_account(
        self, account_id: str = "default", initial_cash: float = 10_000.0,
        quote_currency: str = "USD",
    ) -> PaperAccount:
        if not account_id.strip() or not math.isfinite(initial_cash) or initial_cash <= 0:
            raise ValueError("Account ID and a positive finite initial balance are required.")
        currency = quote_currency.upper()
        if len(currency) != 3 or not currency.isalpha():
            raise ValueError("Quote currency must be a three-letter code.")
        with self._connect() as db:
            try:
                db.execute(
                    "INSERT INTO paper_accounts VALUES(?,?,?,?,?,1)",
                    (account_id, initial_cash, initial_cash, currency, _now()),
                )
            except sqlite3.IntegrityError as exc:
                raise ValueError(f"Paper account already exists: {account_id}") from exc
            db.execute(
                "INSERT INTO paper_equity_snapshots(account_id,timestamp,cash,position_value,"
                "unrealized_pnl,equity,gross_exposure,roi) VALUES(?,?,?,?,?,?,?,?)",
                (account_id, _now(), initial_cash, 0.0, 0.0, initial_cash, 0.0, 0.0),
            )
        return PaperAccount(account_id, initial_cash, initial_cash, currency)

    def account(self, account_id: str = "default") -> PaperAccount:
        with self._connect() as db:
            row = db.execute(
                "SELECT account_id,initial_cash,cash,quote_currency FROM paper_accounts WHERE account_id=?",
                (account_id,),
            ).fetchone()
        if row is None:
            raise ValueError(f"Unknown paper account: {account_id}")
        return PaperAccount(row["account_id"], row["initial_cash"], row["cash"], row["quote_currency"])

    def positions(self, account_id: str = "default") -> list[PaperPosition]:
        with self._connect() as db:
            rows = db.execute(
                "SELECT symbol,market,quantity,average_entry,leverage FROM paper_positions "
                "WHERE account_id=? AND abs(quantity)>1e-12 ORDER BY symbol,market",
                (account_id,),
            ).fetchall()
        return [PaperPosition(r["symbol"], r["market"], r["quantity"], r["average_entry"], r["leverage"])
                for r in rows]

    def decision(self, decision_id: str) -> dict | None:
        with self._connect() as db:
            row = db.execute(
                "SELECT * FROM paper_decisions WHERE decision_id=?", (decision_id,)
            ).fetchone()
        return dict(row) if row else None

    def record_decision(
        self, account_id: str, symbol: str, market: Market, action: str,
        confidence: float, rationale: str, source: str = "model",
        decision_id: str | None = None,
    ) -> str:
        if market not in ("equity", "perpetual"):
            raise ValueError("Unsupported paper market.")
        if not math.isfinite(confidence) or not 0.0 <= confidence <= 1.0:
            raise ValueError("Decision confidence must be finite and in [0, 1].")
        decision_id = decision_id or str(uuid.uuid4())
        with self._connect() as db:
            existing = db.execute(
                "SELECT decision_id FROM paper_decisions WHERE decision_id=?", (decision_id,)
            ).fetchone()
            if existing:
                return decision_id
            db.execute(
                "INSERT INTO paper_decisions VALUES(?,?,?,?,?,?,?,?,?,NULL)",
                (decision_id, account_id, symbol.upper(), market, action.upper(),
                 confidence, rationale[:2000], source[:80], _now()),
            )
        return decision_id

    def execute_order(
        self, account_id: str, symbol: str, market: Market, side: Side,
        quantity: float, price: float, *, leverage: float = 1.0,
        fee_bps: float = 5.0, reason: str = "", decision_id: str | None = None,
        client_order_id: str | None = None, max_symbol_fraction: float = 0.35,
        max_gross_leverage: float = 1.5,
    ) -> int:
        """Fill a simulated order at the supplied mark; no broker or exchange is contacted."""
        symbol = symbol.upper()
        if market not in ("equity", "perpetual") or side not in ("buy", "sell"):
            raise ValueError("Unsupported market or order side.")
        values = (quantity, price, leverage, fee_bps, max_symbol_fraction, max_gross_leverage)
        if not all(math.isfinite(v) for v in values):
            raise ValueError("Order parameters must be finite.")
        if quantity <= 0 or price <= 0 or leverage < 1 or fee_bps < 0:
            raise ValueError("Quantity and price must be positive; leverage >= 1 and fees >= 0.")
        if market == "equity" and leverage != 1:
            raise ValueError("Equity paper positions are cash-only; leverage is disabled.")
        if market == "perpetual" and leverage > 3:
            raise ValueError("Paper perpetual leverage is capped at 3x.")
        if not 0 < max_symbol_fraction <= 1 or not 0 < max_gross_leverage <= 2:
            raise ValueError("Risk limits are outside their supported bounds.")
        client_order_id = client_order_id or str(uuid.uuid4())
        notional = quantity * price
        fee = notional * fee_bps / 10_000.0
        stamp = _now()

        with self._connect() as db:
            account = db.execute(
                "SELECT * FROM paper_accounts WHERE account_id=? AND enabled=1", (account_id,)
            ).fetchone()
            if account is None:
                raise ValueError(f"Paper account is missing or disabled: {account_id}")
            duplicate = db.execute(
                "SELECT id FROM paper_orders WHERE account_id=? AND client_order_id=?",
                (account_id, client_order_id),
            ).fetchone()
            if duplicate:
                return int(duplicate["id"])

            existing = db.execute(
                "SELECT * FROM paper_positions WHERE account_id=? AND symbol=? AND market=?",
                (account_id, symbol, market),
            ).fetchone()
            old_qty = float(existing["quantity"]) if existing else 0.0
            old_entry = float(existing["average_entry"]) if existing else 0.0
            signed_delta = quantity if side == "buy" else -quantity
            new_qty = old_qty + signed_delta
            realized = 0.0

            if market == "equity":
                if side == "sell" and quantity > old_qty + 1e-10:
                    raise ValueError("Cash equity orders cannot create short positions.")
                if side == "sell":
                    realized = quantity * (price - old_entry)
                cash_delta = -notional - fee if side == "buy" else notional - fee
                if account["cash"] + cash_delta < -1e-8:
                    raise ValueError("Insufficient paper cash for this equity order.")
                new_entry = ((old_qty * old_entry + quantity * price) / new_qty
                             if new_qty > 1e-12 and side == "buy" else old_entry)
                if new_qty <= 1e-12:
                    new_entry = 0.0
            else:
                closing_qty = min(abs(old_qty), quantity) if old_qty * signed_delta < 0 else 0.0
                realized = closing_qty * (price - old_entry) * (1.0 if old_qty > 0 else -1.0)
                if abs(new_qty) <= 1e-12:
                    new_qty, new_entry = 0.0, 0.0
                elif old_qty == 0 or old_qty * signed_delta >= 0:
                    new_entry = ((abs(old_qty) * old_entry + quantity * price) / abs(new_qty))
                elif old_qty * new_qty < 0:
                    new_entry = price
                else:
                    new_entry = old_entry
                cash_delta = realized - fee

            new_cash = float(account["cash"]) + cash_delta
            if market == "perpetual":
                other_rows = db.execute(
                    "SELECT symbol,market,quantity,average_entry,leverage FROM paper_positions "
                    "WHERE account_id=? AND abs(quantity)>1e-12 AND NOT(symbol=? AND market=?)",
                    (account_id, symbol, market),
                ).fetchall()
                gross = abs(new_qty * price) + sum(
                    abs(float(row["quantity"]) * float(row["average_entry"])) for row in other_rows
                )
                unrealized = sum(
                    float(row["quantity"]) * (float(row["average_entry"]) - float(row["average_entry"]))
                    for row in other_rows
                )
                new_unrealized = new_qty * (price - new_entry) if new_qty else 0.0
                equity = new_cash + unrealized + new_unrealized
                if equity <= 0 or abs(new_qty * price) > equity * max_symbol_fraction * leverage + 1e-8:
                    raise ValueError("Order exceeds the paper account's per-symbol risk limit.")
                if gross > equity * max_gross_leverage + 1e-8:
                    raise ValueError("Order exceeds the paper account's gross exposure limit.")
                margin = abs(new_qty * price) / leverage
                if margin > equity + 1e-8:
                    raise ValueError("Insufficient paper margin for this perpetual order.")
            else:
                stock_value = sum(
                    float(row["quantity"]) * float(row["average_entry"])
                    for row in db.execute(
                        "SELECT quantity,average_entry FROM paper_positions WHERE account_id=? AND market='equity' AND symbol<>?",
                        (account_id, symbol),
                    ).fetchall()
                ) + max(new_qty, 0.0) * price
                equity = new_cash + stock_value
                if equity <= 0 or new_qty * price > equity * max_symbol_fraction:
                    raise ValueError("Order exceeds the paper account's per-symbol equity limit.")

            db.execute("UPDATE paper_accounts SET cash=? WHERE account_id=?", (new_cash, account_id))
            if abs(new_qty) <= 1e-12:
                db.execute(
                    "DELETE FROM paper_positions WHERE account_id=? AND symbol=? AND market=?",
                    (account_id, symbol, market),
                )
            else:
                db.execute(
                    "INSERT INTO paper_positions VALUES(?,?,?,?,?,?,?) "
                    "ON CONFLICT(account_id,symbol,market) DO UPDATE SET "
                    "quantity=excluded.quantity,average_entry=excluded.average_entry,"
                    "leverage=excluded.leverage,updated_at=excluded.updated_at",
                    (account_id, symbol, market, new_qty, new_entry,
                     leverage if market == "perpetual" else 1.0, stamp),
                )
            cursor = db.execute(
                "INSERT INTO paper_orders(account_id,decision_id,client_order_id,symbol,market,side,"
                "quantity,price,notional,fee,realized_pnl,leverage,reason,created_at) "
                "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                (account_id, decision_id, client_order_id, symbol, market, side, quantity,
                 price, notional, fee, realized, leverage, reason[:2000], stamp),
            )
            order_id = int(cursor.lastrowid)
            if decision_id:
                db.execute(
                    "UPDATE paper_decisions SET order_id=? WHERE decision_id=? AND account_id=?",
                    (order_id, decision_id, account_id),
                )
            return order_id

    def summary(self, prices: dict[str, float], account_id: str = "default") -> dict:
        account = self.account(account_id)
        positions = self.positions(account_id)
        market_value = unrealized = gross = margin = 0.0
        for position in positions:
            price = prices.get(position.symbol, position.average_entry)
            if not math.isfinite(price) or price <= 0:
                raise ValueError(f"Invalid mark price for {position.symbol}.")
            notional = abs(position.quantity * price)
            gross += notional
            if position.market == "equity":
                market_value += position.quantity * price
                unrealized += position.quantity * (price - position.average_entry)
            else:
                unrealized += position.quantity * (price - position.average_entry)
                margin += notional / position.leverage
        equity = account.cash + market_value + (
            unrealized if not any(p.market == "equity" for p in positions) else
            sum(p.quantity * (prices.get(p.symbol, p.average_entry) - p.average_entry)
                for p in positions if p.market == "perpetual")
        )
        return {
            "account_id": account.account_id, "quote_currency": account.quote_currency,
            "initial_cash": account.initial_cash, "cash": account.cash,
            "market_value": market_value, "unrealized_pnl": unrealized,
            "equity": equity, "available_margin": equity - margin,
            "gross_exposure": gross, "roi": equity / account.initial_cash - 1.0,
            "positions": positions,
        }

    def orders(self, account_id: str = "default", limit: int = 100) -> list[dict]:
        if not 1 <= limit <= 10_000:
            raise ValueError("Order history limit must be between 1 and 10000.")
        with self._connect() as db:
            rows = db.execute(
                "SELECT * FROM paper_orders WHERE account_id=? ORDER BY id DESC LIMIT ?",
                (account_id, limit),
            ).fetchall()
        return [dict(row) for row in rows]

    def decisions(self, account_id: str = "default", limit: int = 100) -> list[dict]:
        with self._connect() as db:
            rows = db.execute(
                "SELECT * FROM paper_decisions WHERE account_id=? ORDER BY created_at DESC LIMIT ?",
                (account_id, limit),
            ).fetchall()
        return [dict(row) for row in rows]

    def apply_funding(
        self, account_id: str, symbol: str, events: list[dict], mark_price: float | None = None
    ) -> float:
        """Apply each newly settled perpetual funding event once to the virtual wallet."""
        symbol = symbol.upper()
        if mark_price is not None and (not math.isfinite(mark_price) or mark_price <= 0):
            raise ValueError("Funding fallback mark price must be positive and finite.")
        normalized = []
        for event in events:
            stamp = pd.Timestamp(event["fundingTime"])
            stamp = stamp.tz_localize("UTC") if stamp.tzinfo is None else stamp.tz_convert("UTC")
            rate = float(event["fundingRate"])
            raw_mark = event.get("markPrice")
            event_mark = None if raw_mark is None or pd.isna(raw_mark) or raw_mark == "" else float(raw_mark)
            if pd.isna(stamp) or not math.isfinite(rate):
                raise ValueError("Funding events require valid timestamps and finite rates.")
            if event_mark is not None and (not math.isfinite(event_mark) or event_mark <= 0):
                raise ValueError("Funding event mark prices must be positive and finite.")
            normalized.append((stamp.isoformat(), rate, event_mark))
        normalized.sort(key=lambda item: item[0])
        total_payment = 0.0
        with self._connect() as db:
            position = db.execute(
                "SELECT quantity,updated_at FROM paper_positions "
                "WHERE account_id=? AND symbol=? AND market='perpetual'",
                (account_id, symbol),
            ).fetchone()
            cursor = db.execute(
                "SELECT last_funding_time FROM paper_funding_cursors WHERE account_id=? AND symbol=?",
                (account_id, symbol),
            ).fetchone()
            last_time = cursor["last_funding_time"] if cursor else (
                position["updated_at"] if position else ""
            )
            quantity = float(position["quantity"]) if position else 0.0
            latest = last_time
            for stamp, rate, event_mark in normalized:
                if stamp <= last_time:
                    continue
                effective_mark = event_mark if event_mark is not None else mark_price
                if quantity != 0.0 and effective_mark is None:
                    raise ValueError("An open perpetual position requires a mark price for funding.")
                payment = -quantity * float(effective_mark or 0.0) * rate
                db.execute(
                    "INSERT OR IGNORE INTO paper_funding_payments(account_id,symbol,funding_time,"
                    "position_quantity,mark_price,funding_rate,payment,created_at) VALUES(?,?,?,?,?,?,?,?)",
                    (account_id, symbol, stamp, quantity, float(effective_mark or 0.0),
                     rate, payment, _now()),
                )
                total_payment += payment
                latest = max(latest, stamp)
            if latest:
                db.execute(
                    "INSERT INTO paper_funding_cursors(account_id,symbol,last_funding_time) VALUES(?,?,?) "
                    "ON CONFLICT(account_id,symbol) DO UPDATE SET last_funding_time=excluded.last_funding_time",
                    (account_id, symbol, latest),
                )
            if total_payment:
                db.execute(
                    "UPDATE paper_accounts SET cash=cash+? WHERE account_id=?",
                    (total_payment, account_id),
                )
        return total_payment

    def snapshot(self, prices: dict[str, float], account_id: str = "default") -> int:
        summary = self.summary(prices, account_id)
        stamp = _now()
        with self._connect() as db:
            cursor = db.execute(
                "INSERT INTO paper_equity_snapshots(account_id,timestamp,cash,position_value,"
                "unrealized_pnl,equity,gross_exposure,roi) VALUES(?,?,?,?,?,?,?,?)",
                (account_id, stamp, summary["cash"], summary["market_value"],
                 summary["unrealized_pnl"], summary["equity"], summary["gross_exposure"],
                 summary["roi"]),
            )
            return int(cursor.lastrowid)

    def performance(self, account_id: str = "default") -> dict:
        account = self.account(account_id)
        with self._connect() as db:
            orders = db.execute(
                "SELECT COUNT(*) AS trades,COALESCE(SUM(fee),0) AS fees,"
                "COALESCE(SUM(realized_pnl),0) AS realized_pnl "
                "FROM paper_orders WHERE account_id=?", (account_id,),
            ).fetchone()
            latest = db.execute(
                "SELECT equity,roi,gross_exposure FROM paper_equity_snapshots "
                "WHERE account_id=? ORDER BY id DESC LIMIT 1", (account_id,),
            ).fetchone()
            history = db.execute(
                "SELECT equity FROM paper_equity_snapshots WHERE account_id=? ORDER BY id",
                (account_id,),
            ).fetchall()
            funding = db.execute(
                "SELECT COALESCE(SUM(payment),0) AS funding_pnl FROM paper_funding_payments WHERE account_id=?",
                (account_id,),
            ).fetchone()
        equity = float(latest["equity"]) if latest else account.cash
        high_watermark = 0.0
        max_drawdown = 0.0
        for row in history:
            value = float(row["equity"])
            high_watermark = max(high_watermark, value)
            if high_watermark > 0:
                max_drawdown = min(max_drawdown, value / high_watermark - 1.0)
        realized = float(orders["realized_pnl"])
        fees = float(orders["fees"])
        funding_pnl = float(funding["funding_pnl"])
        return {
            "initial_cash": account.initial_cash, "cash": account.cash,
            "equity": equity, "roi": equity / account.initial_cash - 1.0,
            "trades": int(orders["trades"]), "fees_paid": fees,
            "realized_pnl": realized, "net_realized_pnl": realized - fees + funding_pnl,
            "funding_pnl": funding_pnl,
            "max_drawdown": max_drawdown,
            "gross_exposure": float(latest["gross_exposure"]) if latest else 0.0,
        }


def apply_model_forecast(
    ledger: PaperTradingLedger,
    *,
    account_id: str,
    symbol: str,
    market: Market,
    forecast: dict,
    price: float,
    confidence_threshold: float = 0.62,
    target_equity_fraction: float = 0.20,
    leverage: float = 1.0,
    fee_bps: float = 5.0,
    source: str = "mox-model",
) -> dict:
    """Translate an approved model direction into a bounded paper target position."""
    if not math.isfinite(price) or price <= 0:
        raise ValueError("A positive finite execution mark is required.")
    if not 0.5 < confidence_threshold < 1:
        raise ValueError("Confidence threshold must be between 0.5 and 1.")
    if not 0 < target_equity_fraction <= 0.35:
        raise ValueError("Target equity fraction must be in (0, 0.35].")
    signal = str(forecast.get("signal", "NO_EDGE")).upper()
    probability_up = float(forecast.get("probability_up", forecast.get("probabilityUp", 0.5)))
    if not math.isfinite(probability_up) or not 0 <= probability_up <= 1:
        raise ValueError("Forecast probability must be finite and in [0, 1].")
    confidence = probability_up if signal in ("UP", "BULLISH_BIAS") else 1.0 - probability_up
    source_id = forecast.get("as_of") or forecast.get("source_open_time") or forecast.get("sourceOpenTime")
    decision_id = (
        hashlib.sha256(f"{account_id}|{symbol.upper()}|{market}|{source_id}".encode()).hexdigest()
        if source_id is not None else str(uuid.uuid4())
    )
    previous = ledger.decision(decision_id)
    if previous:
        return {
            "decision_id": decision_id, "order_id": previous["order_id"],
            "action": previous["action"], "executed": previous["order_id"] is not None,
            "duplicate": True,
        }
    positions = [p for p in ledger.positions(account_id) if p.symbol == symbol.upper() and p.market == market]
    current = positions[0].quantity if positions else 0.0
    summary = ledger.summary({symbol.upper(): price}, account_id)
    performance = ledger.performance(account_id)
    drawdown_halt = performance["max_drawdown"] <= -0.15
    equity = float(summary["equity"])
    if equity <= 0:
        raise ValueError("Paper account equity is depleted; automatic trading is disabled.")

    direction = 0 if drawdown_halt else None
    if not drawdown_halt and signal in ("UP", "BULLISH_BIAS") and probability_up >= confidence_threshold:
        direction = 1
    elif not drawdown_halt and signal in ("DOWN", "BEARISH_BIAS") and probability_up <= 1.0 - confidence_threshold:
        direction = -1
    elif not drawdown_halt and signal in ("NO_EDGE", "HOLD"):
        direction = 0

    if direction is None:
        # A weak directional forecast is not an instruction to liquidate a valid position.
        target_quantity = current
    elif market == "equity":
        target_quantity = equity * target_equity_fraction / price if direction > 0 else 0.0
    else:
        target_quantity = direction * equity * target_equity_fraction / price

    delta = target_quantity - current
    forced_exit = direction == 0 and abs(current) > 1e-12
    action = "HOLD" if direction is None or (
        not forced_exit and abs(delta * price) < max(1.0, equity * 0.005)
    ) else ("BUY" if delta > 0 else "SELL")
    rationale = (
        f"signal={signal}; probability_up={probability_up:.4f}; confidence={confidence:.4f}; "
        f"threshold={confidence_threshold:.4f}; target_fraction={target_equity_fraction:.3f}; "
        f"current_quantity={current:.8f}; target_quantity={target_quantity:.8f}; drawdown_halt={drawdown_halt}"
    )
    ledger.record_decision(
        account_id, symbol, market, action, min(max(confidence, 0.0), 1.0),
        rationale, source=source, decision_id=decision_id,
    )
    order_id = None
    if action != "HOLD":
        order_id = ledger.execute_order(
            account_id, symbol, market, "buy" if delta > 0 else "sell",
            abs(delta), price, leverage=leverage, fee_bps=fee_bps,
            reason=rationale, decision_id=decision_id, client_order_id=decision_id,
            max_symbol_fraction=max(0.35, target_equity_fraction + 0.02),
        )
    return {
        "decision_id": decision_id, "order_id": order_id, "action": action,
        "target_quantity": target_quantity, "current_quantity": current,
        "confidence": confidence, "signal": signal, "executed": order_id is not None,
        "duplicate": False,
    }
