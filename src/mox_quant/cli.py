from __future__ import annotations

from datetime import datetime, timedelta, timezone
from pathlib import Path

import typer
from rich import print
from rich.table import Table

from mox_quant.backtest import align_funding_events, simulate_directional_strategy
from mox_quant.config import settings
from mox_quant.cross_asset import merge_cross_asset_features
from mox_quant.data_quality import inspect_candles
from mox_quant.derivatives import merge_derivatives_features
from mox_quant.forecast_history import evaluate_pending_forecasts, forecast_performance, record_forecast
from mox_quant.modeling import predict_latest, train_model
from mox_quant.paper_trading import PaperTradingLedger, apply_model_forecast
from mox_quant.news_features import merge_news_features
from mox_quant.providers.binance import BinanceFuturesClient, INTERVAL_MS
from mox_quant.providers.stooq import StooqEquityClient
from mox_quant.providers.news import fetch_news
from mox_quant.refresh import refresh_context
from mox_quant.storage import MarketStore
from mox_quant.timeframes import merge_timeframe_features

app = typer.Typer(help="Mox Quant — BTC/ETH perpetual-futures research")


def _path(symbol: str, interval: str) -> Path:
    return settings.data_dir / "market" / f"{symbol}_{interval}.parquet"


def _store() -> MarketStore:
    return MarketStore(settings.db_path)


def _enrich(frame, symbol: str, interval: str, store: MarketStore):
    import pandas as pd
    frame = merge_derivatives_features(
        frame, store.load_funding(symbol), store.load_open_interest(symbol, "5m")
    )
    frame = merge_news_features(frame, store.load_news(), symbol)
    companion_symbol = "ETHUSDT" if symbol == "BTCUSDT" else "BTCUSDT"
    companion_path = _path(companion_symbol, interval)
    if companion_path.exists():
        companion = pd.read_parquet(companion_path)
        companion_quality = inspect_candles(companion, interval)
        if not companion_quality["ok"]:
            raise ValueError(f"Refusing to use invalid paired {companion_symbol} history: {companion_quality}")
        frame = merge_cross_asset_features(frame, companion, companion_symbol)
    if interval not in INTERVAL_MS:
        raise typer.BadParameter(f"Unsupported interval: {interval}")
    higher = {}
    for higher_interval in ("15m", "1h", "4h", "1d"):
        if INTERVAL_MS[higher_interval] <= INTERVAL_MS[interval]:
            continue
        higher_path = _path(symbol, higher_interval)
        if higher_path.exists():
            higher_frame = pd.read_parquet(higher_path)
            higher_quality = inspect_candles(higher_frame, higher_interval)
            if not higher_quality["ok"]:
                raise ValueError(f"Refusing to use invalid {higher_interval} context: {higher_quality}")
            higher[higher_interval] = higher_frame
    return merge_timeframe_features(frame, higher)


def _load_model_frame(symbol: str, interval: str):
    import pandas as pd
    path = _path(symbol, interval)
    if not path.exists():
        raise typer.BadParameter(f"No data at {path}; run collect first.")
    return _enrich(pd.read_parquet(path), symbol, interval, _store())


@app.command()
def doctor():
    """Check configuration, database initialization and public market connectivity."""
    settings.data_dir.mkdir(parents=True, exist_ok=True)
    settings.model_dir.mkdir(parents=True, exist_ok=True)
    _store()
    print(f"[green]OK[/green] SQLite: {settings.db_path.resolve()}")
    client = BinanceFuturesClient()
    for symbol in ("BTCUSDT", "ETHUSDT"):
        try:
            result = client.fetch_mark_price(symbol)
            print(f"[green]OK[/green] {symbol}: mark price {result.get('markPrice')}")
        except Exception as exc:
            print(f"[red]FAILED[/red] {symbol}: {exc}")


@app.command()
def collect(symbol: str = "BTCUSDT", interval: str = "5m", days: int = 180):
    """Download historical closed candles and persist Parquet plus SQLite."""
    import pandas as pd
    symbol = symbol.upper()
    if days < 2:
        raise typer.BadParameter("days must be at least 2")
    started = datetime.now(timezone.utc).isoformat()
    frame = BinanceFuturesClient().collect(symbol, interval, days)
    if frame.empty:
        raise typer.Exit(code=1)
    path = _path(symbol, interval)
    path.parent.mkdir(parents=True, exist_ok=True)
    if path.exists():
        frame = pd.concat([pd.read_parquet(path), frame])
    frame = frame.drop_duplicates("open_time").sort_values("open_time").reset_index(drop=True)
    frame.to_parquet(path, index=False)
    store = _store()
    written = store.upsert_candles(symbol, interval, frame)
    store.record_run(f"candles:{symbol}:{interval}", started,
                     datetime.now(timezone.utc).isoformat(), written, "success")
    print(f"[green]Saved {len(frame)} candles[/green] to Parquet and SQLite.")


@app.command()
def collect_all(interval: str = "5m", days: int = 180):
    """Collect one selected timeframe for both supported perpetual markets."""
    for symbol in ("BTCUSDT", "ETHUSDT"):
        collect(symbol=symbol, interval=interval, days=days)


@app.command()
def collect_bundle(days: int = 180):
    """Collect BTC and ETH across 5m, 15m, 1h, 4h and 1d timeframes."""
    for symbol in ("BTCUSDT", "ETHUSDT"):
        for interval in ("5m", "15m", "1h", "4h", "1d"):
            collect(symbol=symbol, interval=interval, days=days)


@app.command()
def derivatives(days: int = 365):
    """Collect funding and 5-minute open-interest history for BTC and ETH."""
    if days < 1:
        raise typer.BadParameter("days must be at least 1")
    client, store = BinanceFuturesClient(), _store()
    now = datetime.now(timezone.utc)
    funding_start_ms = int((now - timedelta(days=days)).timestamp() * 1000)
    oi_start_ms = int((now - timedelta(days=min(days, 30))).timestamp() * 1000)
    for symbol in ("BTCUSDT", "ETHUSDT"):
        started = datetime.now(timezone.utc).isoformat()
        funding = client.fetch_funding(symbol, funding_start_ms)
        oi = client.fetch_open_interest_history(symbol, "5m", oi_start_ms)
        funding_count = store.upsert_funding(symbol, funding)
        oi_count = store.upsert_open_interest(symbol, "5m", oi)
        store.record_run(f"derivatives:{symbol}:5m", started,
                         datetime.now(timezone.utc).isoformat(), funding_count + oi_count,
                         "success", f"funding={funding_count}; open_interest={oi_count}")
        print(f"[green]{symbol}[/green] funding={funding_count}, open_interest={oi_count}")


@app.command()
def quality(symbol: str = "BTCUSDT", interval: str = "5m"):
    """Inspect saved candle integrity without silently altering source data."""
    import pandas as pd
    path = _path(symbol.upper(), interval)
    if not path.exists():
        raise typer.BadParameter(f"No data at {path}; run collect first.")
    report = inspect_candles(pd.read_parquet(path), interval)
    table = Table(title=f"{symbol.upper()} {interval} data quality")
    for key, value in report.items():
        table.add_row(str(key), str(value))
    print(table)
    if not report.get("ok", False):
        raise typer.Exit(code=2)


@app.command()
def train(symbol: str = "BTCUSDT", interval: str = "5m", horizon: int = 12):
    """Train and evaluate a horizon-purged chronological ensemble."""
    symbol = symbol.upper()
    result = train_model(_load_model_frame(symbol, interval), symbol, interval, horizon, settings.model_dir)
    table = Table(title=f"{symbol} {interval} / {horizon}-bar evaluation")
    for key, value in result["metrics"].items():
        table.add_row(key, str(value))
    print(table)
    print(f"[green]Model saved:[/green] {result['model_path']}")
    print(f"[green]Holdout predictions:[/green] {result['predictions_path']}")


@app.command()
def forecast(symbol: str = "BTCUSDT", interval: str = "5m", horizon: int = 12):
    """Refresh latest candles, derivatives and RSS news before forecasting."""
    import pandas as pd
    symbol = symbol.upper()
    path = _path(symbol, interval)
    if not path.exists():
        raise typer.BadParameter("No historical data; run collect first.")
    store = _store()
    context_status = refresh_context(symbol, store)
    for warning in context_status["warnings"]:
        print(f"[yellow]Warning:[/yellow] {warning}")
    latest = BinanceFuturesClient().collect(symbol, interval, 5)
    frame = pd.concat([pd.read_parquet(path), latest]).drop_duplicates("open_time").sort_values("open_time")
    frame.to_parquet(path, index=False)
    store.upsert_candles(symbol, interval, latest)
    result = predict_latest(_enrich(frame, symbol, interval, store), symbol, interval,
                            horizon, settings.model_dir)
    record_id = record_forecast(settings.db_path, result)
    print(result)
    print(f"[green]Forecast recorded:[/green] #{record_id}")


@app.command()
def evaluate(symbol: str = "BTCUSDT", interval: str = "5m", horizon: int = 12):
    """Resolve matured forecast records against actual closed candles and report live performance."""
    import pandas as pd
    symbol = symbol.upper()
    path = _path(symbol, interval)
    if not path.exists():
        raise typer.BadParameter("No candle history available.")
    resolved = evaluate_pending_forecasts(settings.db_path, pd.read_parquet(path), symbol, interval)
    metrics = forecast_performance(settings.db_path, symbol, interval, horizon)
    print(f"Newly resolved forecasts: {resolved}")
    table = Table(title=f"{symbol} {interval} / {horizon}-bar realized forecast monitoring")
    for key, value in metrics.items():
        table.add_row(str(key), str(value))
    print(table)


@app.command()
def backtest(
    symbol: str = "BTCUSDT",
    interval: str = "5m",
    horizon: int = 12,
    entry_threshold: float = 0.60,
):
    """Backtest saved chronological holdout predictions with fees, slippage and funding."""
    import pandas as pd
    symbol = symbol.upper()
    path = settings.model_dir / f"{symbol}_{interval}_{horizon}.predictions.parquet"
    if not path.exists():
        raise typer.BadParameter("No saved holdout predictions; run train first.")
    predictions = pd.read_parquet(path)
    funding = _store().load_funding(symbol)
    try:
        funding_rates = align_funding_events(predictions["open_time"], funding)
    except ValueError as exc:
        raise typer.BadParameter(str(exc)) from exc
    result = simulate_directional_strategy(
        predictions[["open", "close"]], predictions["probability_up"],
        entry_threshold=entry_threshold, fee_bps=settings.taker_fee_bps,
        slippage_bps=settings.slippage_bps, funding_rate=funding_rates,
        interval=interval,
    )
    equity = result.pop("equity_curve")
    equity_path = settings.model_dir / f"{symbol}_{interval}_{horizon}.equity.parquet"
    pd.DataFrame({"equity": equity}).to_parquet(equity_path, index=False)
    table = Table(title=f"{symbol} {interval} / {horizon}-bar holdout backtest")
    for key, value in result.items():
        table.add_row(key, str(value))
    print(table)
    print(f"[green]Equity curve:[/green] {equity_path}")


@app.command()
def news(limit: int = 10):
    """Fetch, deduplicate and display latest timestamped RSS headlines."""
    items = fetch_news()
    inserted = _store().upsert_news(items)
    print(f"Fetched {len(items)} items; inserted {inserted} new records into the local news store.")
    for item in items[:limit]:
        print(f"{item['published_at'] or 'timestamp unavailable'} | "
              f"{','.join(item['assets']) or 'general'} | {item['sentiment_score']:+.2f} | "
              f"{item['title']}\n{item['url']}")


if __name__ == "__main__":
    app()


@app.command()
def stock_collect(symbol: str, days: int = 1500):
    """Download completed daily equity candles from Stooq (read-only)."""
    import pandas as pd

    ticker = StooqEquityClient.normalize_symbol(symbol).upper()
    if not ticker.endswith(".US"):
        raise typer.BadParameter("The initial paper equity account supports US-listed stocks (USD) only.")
    frame = StooqEquityClient().fetch_daily(ticker, days)
    path = _path(ticker, "1d")
    path.parent.mkdir(parents=True, exist_ok=True)
    if path.exists():
        frame = pd.concat([pd.read_parquet(path), frame])
    frame = frame.drop_duplicates("open_time").sort_values("open_time").reset_index(drop=True)
    report = inspect_candles(frame, "1d", market_type="equity")
    if not report["ok"]:
        raise typer.BadParameter(f"Refusing invalid stock candles: {report}")
    frame.to_parquet(path, index=False)
    _store().upsert_candles(ticker, "1d", frame)
    print(f"[green]Saved {len(frame)} completed daily bars[/green] for {ticker}.")


@app.command()
def stock_train(symbol: str, horizon: int = 5):
    """Train a daily equity model using trading-session-aware chronological splits."""
    import pandas as pd

    ticker = StooqEquityClient.normalize_symbol(symbol).upper()
    if not ticker.endswith(".US"):
        raise typer.BadParameter("The initial equity model supports US-listed stocks (USD) only.")
    path = _path(ticker, "1d")
    if not path.exists():
        raise typer.BadParameter("No stock history; run stock-collect first.")
    frame = pd.read_parquet(path)
    result = train_model(
        frame, ticker, "1d", horizon, settings.model_dir, market_type="equity"
    )
    print(result["metrics"])
    print(f"[green]Equity model saved:[/green] {result['model_path']}")


@app.command()
def paper_init(
    initial_cash: float = 10_000.0,
    account_id: str = "default",
    quote_currency: str = "USD",
):
    """Create a local simulated trading account; no real money or exchange orders."""
    ledger = PaperTradingLedger(settings.db_path)
    account = ledger.create_account(account_id, initial_cash, quote_currency)
    print(f"[green]Paper account created[/green] {account.account_id}: "
          f"{account.cash:,.2f} {account.quote_currency} virtual capital.")


@app.command()
def paper_status(account_id: str = "default"):
    """Show paper account cash, open positions, equity and realized return."""
    ledger = PaperTradingLedger(settings.db_path)
    positions = ledger.positions(account_id)
    prices = {}
    client = BinanceFuturesClient()
    for position in positions:
        try:
            if position.market == "perpetual":
                mark = client.fetch_mark_price(position.symbol)
                prices[position.symbol] = float(mark["markPrice"])
            else:
                latest_stock = StooqEquityClient().fetch_daily(position.symbol, 60)
                prices[position.symbol] = float(latest_stock.iloc[-1]["close"])
        except Exception as exc:
            print(f"[yellow]Using entry price for {position.symbol}: {exc}[/yellow]")
    summary = ledger.summary(prices, account_id)
    performance = ledger.performance(account_id)
    table = Table(title=f"Paper account {account_id}")
    for key in ("initial_cash", "cash", "market_value", "unrealized_pnl", "equity",
                "available_margin", "gross_exposure", "roi"):
        table.add_row(key, f"{summary[key]:,.4f}" if key != "roi" else f"{summary[key] * 100:.2f}%")
    print(table)
    print(f"Orders: {performance['trades']} | Fees: {performance['fees_paid']:.4f} | "
          f"Realized PnL: {performance['realized_pnl']:.4f} | "
          f"Funding PnL: {performance['funding_pnl']:.4f}")


@app.command()
def paper_orders(account_id: str = "default", limit: int = 50):
    """List the immutable simulated fill ledger for an account."""
    ledger = PaperTradingLedger(settings.db_path)
    table = Table(title=f"Paper fills — {account_id}")
    for column in ("id", "created_at", "symbol", "market", "side", "quantity",
                   "price", "fee", "realized_pnl", "reason"):
        table.add_column(column)
    for row in ledger.orders(account_id, limit):
        table.add_row(*(str(row[column]) for column in (
            "id", "created_at", "symbol", "market", "side", "quantity",
            "price", "fee", "realized_pnl", "reason"
        )))
    print(table)


@app.command()
def paper_run(
    symbol: str = "BTCUSDT",
    interval: str = "5m",
    horizon: int = 12,
    account_id: str = "default",
    market: str = "perpetual",
    confidence_threshold: float = 0.62,
    target_equity_fraction: float = 0.20,
    leverage: float = 1.0,
):
    """Run one autonomous paper decision for a stock or perpetual; never sends live orders."""
    import pandas as pd

    if market == "equity":
        symbol = StooqEquityClient.normalize_symbol(symbol).upper()
        if not symbol.endswith(".US"):
            raise typer.BadParameter("The initial paper equity account supports US-listed stocks (USD) only.")
        if interval != "1d":
            raise typer.BadParameter("Equity paper trading currently supports daily bars only (1d).")
        path = _path(symbol, "1d")
        if not path.exists():
            raise typer.BadParameter("No stock history; run stock-collect and stock-train first.")
        latest = StooqEquityClient().fetch_daily(symbol, 60)
        market_type = "equity"
    elif market == "perpetual":
        symbol = symbol.upper()
        if symbol not in ("BTCUSDT", "ETHUSDT"):
            raise typer.BadParameter("Supported perpetuals: BTCUSDT and ETHUSDT.")
        path = _path(symbol, interval)
        if not path.exists():
            raise typer.BadParameter("No historical candles; collect data and train a model first.")
        store = _store()
        context_status = refresh_context(symbol, store)
        for warning in context_status["warnings"]:
            print(f"[yellow]Warning:[/yellow] {warning}")
        latest = BinanceFuturesClient().collect(symbol, interval, 5)
        market_type = "crypto"
    else:
        raise typer.BadParameter("market must be 'equity' or 'perpetual'.")

    ledger = PaperTradingLedger(settings.db_path)
    ledger.account(account_id)
    frame = pd.concat([pd.read_parquet(path), latest]).drop_duplicates("open_time").sort_values("open_time")
    frame.to_parquet(path, index=False)
    _store().upsert_candles(symbol, interval, latest)
    if market == "perpetual":
        enriched = _enrich(frame, symbol, interval, _store())
    else:
        enriched = frame
    forecast = predict_latest(
        enriched, symbol, interval, horizon, settings.model_dir, market_type=market_type
    )
    price = float(frame["close"].iloc[-1])
    if market == "perpetual":
        funding_events = _store().load_funding(symbol).to_dict(orient="records")
        funding_payment = ledger.apply_funding(
            account_id, symbol, funding_events, mark_price=price
        )
        if funding_payment:
            print(f"[yellow]Funding settlement:[/yellow] {funding_payment:+.4f}")
    decision = apply_model_forecast(
        ledger, account_id=account_id, symbol=symbol, market=market,
        forecast=forecast, price=price, confidence_threshold=confidence_threshold,
        target_equity_fraction=target_equity_fraction, leverage=leverage,
        fee_bps=settings.taker_fee_bps + settings.slippage_bps,
    )
    ledger.snapshot({symbol: price}, account_id)
    print({"forecast": forecast, "paper_decision": decision})
    print(ledger.performance(account_id))


@app.command()
def paper_auto(
    symbols: str = "BTCUSDT:perpetual,ETHUSDT:perpetual,AAPL:equity",
    interval: str = "5m",
    horizon: int = 12,
    account_id: str = "default",
    poll_seconds: int = 900,
    cycles: int = 0,
):
    """Keep evaluating configured stocks and perpetuals; all orders remain simulated."""
    import time

    if not 60 <= poll_seconds <= 86_400:
        raise typer.BadParameter("poll-seconds must be between 60 and 86400.")
    if cycles < 0:
        raise typer.BadParameter("cycles cannot be negative; use 0 for continuous operation.")
    ledger = PaperTradingLedger(settings.db_path)
    ledger.account(account_id)
    instruments = []
    for item in symbols.split(","):
        parts = item.strip().split(":")
        if len(parts) != 2 or parts[1] not in {"equity", "perpetual"}:
            raise typer.BadParameter("Use SYMBOL:equity or SYMBOL:perpetual entries.")
        instruments.append((parts[0], parts[1]))
    if not instruments:
        raise typer.BadParameter("At least one paper instrument is required.")

    completed_cycles = 0
    print("[green]Paper agent running[/green] · Ctrl+C to stop · no live orders.")
    while cycles == 0 or completed_cycles < cycles:
        for ticker, market in instruments:
            selected_interval = "1d" if market == "equity" else interval
            selected_horizon = 5 if market == "equity" else horizon
            try:
                paper_run(
                    symbol=ticker, interval=selected_interval, horizon=selected_horizon,
                    account_id=account_id, market=market,
                )
            except Exception as exc:
                print(f"[yellow]Skipped {ticker} ({market}): {exc}[/yellow]")
        completed_cycles += 1
        if cycles == 0 or completed_cycles < cycles:
            print(f"Cycle {completed_cycles} complete; next evaluation in {poll_seconds}s.")
            time.sleep(poll_seconds)
    print(ledger.performance(account_id))
