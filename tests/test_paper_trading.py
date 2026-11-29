from __future__ import annotations

import pytest
import pandas as pd
import time

from mox_quant.paper_trading import PaperTradingLedger, apply_model_forecast


def test_equity_paper_orders_track_cash_position_and_roi(tmp_path):
    ledger = PaperTradingLedger(tmp_path / "paper.sqlite3")
    ledger.create_account(initial_cash=10_000)
    ledger.execute_order("default", "AAPL", "equity", "buy", 10, 100, fee_bps=0)
    summary = ledger.summary({"AAPL": 110})
    assert summary["cash"] == 9_000
    assert summary["market_value"] == 1_100
    assert summary["equity"] == 10_100
    assert summary["roi"] == pytest.approx(0.01)

    ledger.execute_order("default", "AAPL", "equity", "sell", 4, 110, fee_bps=0)
    position = ledger.positions()[0]
    assert position.quantity == 6
    assert position.average_entry == 100
    assert ledger.summary({"AAPL": 110})["cash"] == 9_440
    assert ledger.orders()[0]["realized_pnl"] == pytest.approx(40)
    assert len(ledger.orders()) == 2


def test_equity_paper_account_rejects_shorting_and_overspending(tmp_path):
    ledger = PaperTradingLedger(tmp_path / "paper.sqlite3")
    ledger.create_account(initial_cash=1_000)
    with pytest.raises(ValueError, match="Insufficient"):
        ledger.execute_order("default", "AAPL", "equity", "buy", 20, 100)
    with pytest.raises(ValueError, match="cannot create short"):
        ledger.execute_order("default", "AAPL", "equity", "sell", 1, 100)


def test_perpetual_paper_account_realizes_long_and_short_pnl(tmp_path):
    ledger = PaperTradingLedger(tmp_path / "paper.sqlite3")
    ledger.create_account(initial_cash=10_000)
    ledger.execute_order("default", "BTCUSDT", "perpetual", "buy", 1, 100, fee_bps=0)
    ledger.execute_order("default", "BTCUSDT", "perpetual", "sell", 1, 110, fee_bps=0)
    assert ledger.account().cash == pytest.approx(10_010)
    assert ledger.positions() == []

    ledger.execute_order("default", "BTCUSDT", "perpetual", "sell", 2, 100, fee_bps=0)
    ledger.execute_order("default", "BTCUSDT", "perpetual", "buy", 2, 90, fee_bps=0)
    assert ledger.account().cash == pytest.approx(10_030)
    assert ledger.positions() == []


def test_order_idempotency_and_decision_link_are_persisted(tmp_path):
    ledger = PaperTradingLedger(tmp_path / "paper.sqlite3")
    ledger.create_account(initial_cash=10_000)
    decision = ledger.record_decision(
        "default", "BTCUSDT", "perpetual", "LONG", 0.8, "Approved bullish signal"
    )
    first = ledger.execute_order(
        "default", "BTCUSDT", "perpetual", "buy", 0.05, 50_000,
        fee_bps=0, decision_id=decision, client_order_id="decision-1",
    )
    second = ledger.execute_order(
        "default", "BTCUSDT", "perpetual", "buy", 0.1, 50_000,
        fee_bps=0, decision_id=decision, client_order_id="decision-1",
    )
    assert first == second
    assert len(ledger.orders()) == 1
    assert ledger.decisions()[0]["order_id"] == first


def test_perpetual_risk_caps_and_leverage_validation(tmp_path):
    ledger = PaperTradingLedger(tmp_path / "paper.sqlite3")
    ledger.create_account(initial_cash=1_000)
    with pytest.raises(ValueError, match="3x"):
        ledger.execute_order("default", "BTCUSDT", "perpetual", "buy", 1, 1_000, leverage=4)
    with pytest.raises(ValueError, match="per-symbol"):
        ledger.execute_order("default", "BTCUSDT", "perpetual", "buy", 1, 1_000, fee_bps=0)


def test_performance_and_equity_snapshots_are_persistent(tmp_path):
    ledger = PaperTradingLedger(tmp_path / "paper.sqlite3")
    ledger.create_account(initial_cash=2_000)
    ledger.execute_order("default", "AAPL", "equity", "buy", 2, 100, fee_bps=0)
    snapshot_id = ledger.snapshot({"AAPL": 125})
    result = ledger.performance()
    assert snapshot_id > 0
    assert result["equity"] == pytest.approx(2_050)
    assert result["roi"] == pytest.approx(0.025)
    assert result["trades"] == 1


def test_forecast_policy_opens_and_closes_equity_positions(tmp_path):
    ledger = PaperTradingLedger(tmp_path / "paper.sqlite3")
    ledger.create_account(initial_cash=10_000)
    opened = apply_model_forecast(
        ledger, account_id="default", symbol="AAPL", market="equity",
        forecast={"signal": "UP", "probability_up": 0.8}, price=100, fee_bps=0,
    )
    assert opened["executed"] is True
    assert ledger.positions()[0].quantity == pytest.approx(20)

    closed = apply_model_forecast(
        ledger, account_id="default", symbol="AAPL", market="equity",
        forecast={"signal": "DOWN", "probability_up": 0.2}, price=110, fee_bps=0,
    )
    assert closed["executed"] is True
    assert ledger.positions() == []
    assert ledger.account().cash == pytest.approx(10_200)


def test_forecast_policy_opens_short_perpetual_and_no_edge_closes(tmp_path):
    ledger = PaperTradingLedger(tmp_path / "paper.sqlite3")
    ledger.create_account(initial_cash=10_000)
    opened = apply_model_forecast(
        ledger, account_id="default", symbol="BTCUSDT", market="perpetual",
        forecast={"signal": "DOWN", "probability_up": 0.15}, price=50_000,
        leverage=2, fee_bps=0,
    )
    assert opened["executed"] is True
    assert ledger.positions()[0].quantity < 0

    closed = apply_model_forecast(
        ledger, account_id="default", symbol="BTCUSDT", market="perpetual",
        forecast={"signal": "NO_EDGE", "probability_up": 0.5}, price=49_000,
        leverage=2, fee_bps=0,
    )
    assert closed["executed"] is True
    assert ledger.positions() == []
    assert ledger.account().cash == pytest.approx(10_040)


def test_low_confidence_direction_does_not_churn_existing_position(tmp_path):
    ledger = PaperTradingLedger(tmp_path / "paper.sqlite3")
    ledger.create_account(initial_cash=10_000)
    ledger.execute_order("default", "BTCUSDT", "perpetual", "buy", 0.02, 50_000, fee_bps=0)
    decision = apply_model_forecast(
        ledger, account_id="default", symbol="BTCUSDT", market="perpetual",
        forecast={"signal": "UP", "probability_up": 0.54}, price=50_100,
        confidence_threshold=0.62, fee_bps=0,
    )
    assert decision["action"] == "HOLD"
    assert decision["executed"] is False
    assert ledger.positions()[0].quantity == pytest.approx(0.02)


def test_drawdown_circuit_breaker_forces_perpetual_position_flat(tmp_path):
    ledger = PaperTradingLedger(tmp_path / "paper.sqlite3")
    ledger.create_account(initial_cash=10_000)
    ledger.execute_order(
        "default", "BTCUSDT", "perpetual", "buy", 0.07, 50_000, fee_bps=0
    )
    ledger.snapshot({"BTCUSDT": 25_000})
    result = apply_model_forecast(
        ledger, account_id="default", symbol="BTCUSDT", market="perpetual",
        forecast={"signal": "UP", "probability_up": 0.9}, price=25_000, fee_bps=0,
    )
    assert result["executed"] is True
    assert "drawdown_halt=True" in ledger.decisions()[0]["rationale"]
    assert ledger.positions() == []


def test_perpetual_funding_is_applied_once_and_not_before_position_open(tmp_path):
    ledger = PaperTradingLedger(tmp_path / "paper.sqlite3")
    ledger.create_account(initial_cash=10_000)
    historical = (pd.Timestamp.now(tz="UTC") - pd.Timedelta(days=1)).isoformat()
    assert ledger.apply_funding("default", "BTCUSDT", [{
        "fundingTime": historical, "fundingRate": 0.001, "markPrice": 100.0,
    }]) == 0.0

    ledger.execute_order(
        "default", "BTCUSDT", "perpetual", "buy", 1.0, 100.0, fee_bps=0
    )
    time.sleep(0.01)
    settled = pd.Timestamp.now(tz="UTC").isoformat()
    event = {"fundingTime": settled, "fundingRate": 0.001, "markPrice": 100.0}
    assert ledger.apply_funding("default", "BTCUSDT", [event]) == pytest.approx(-0.1)
    assert ledger.apply_funding("default", "BTCUSDT", [event]) == 0.0
    assert ledger.account().cash == pytest.approx(9_999.9)
    assert ledger.performance()["funding_pnl"] == pytest.approx(-0.1)
    assert ledger.performance()["net_realized_pnl"] == pytest.approx(-0.1)


def test_forecast_decision_is_idempotent_per_closed_candle(tmp_path):
    ledger = PaperTradingLedger(tmp_path / "paper.sqlite3")
    ledger.create_account(initial_cash=10_000)
    forecast = {
        "signal": "UP", "probability_up": 0.8,
        "as_of": "2025-01-02T00:04:59.999000+00:00",
    }
    first = apply_model_forecast(
        ledger, account_id="default", symbol="BTCUSDT", market="perpetual",
        forecast=forecast, price=100, fee_bps=0,
    )
    second = apply_model_forecast(
        ledger, account_id="default", symbol="BTCUSDT", market="perpetual",
        forecast=forecast, price=101, fee_bps=0,
    )
    assert first["executed"] is True
    assert second["duplicate"] is True
    assert second["order_id"] == first["order_id"]
    assert len(ledger.orders()) == 1
    assert len(ledger.decisions()) == 1
