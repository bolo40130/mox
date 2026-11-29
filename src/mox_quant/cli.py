from __future__ import annotations

from datetime import datetime, timezone
from pathlib import Path

import typer
from rich import print
from rich.table import Table

from mox_quant.config import settings
from mox_quant.modeling import predict_latest, train_model
from mox_quant.providers.binance import BinanceFuturesClient
from mox_quant.providers.news import fetch_news

app = typer.Typer(help="Mox Quant — BTC/ETH perpetual-futures research")


def _path(symbol: str, interval: str) -> Path:
    return settings.data_dir / "market" / f"{symbol}_{interval}.parquet"


@app.command()
def doctor():
    """Check configuration and connectivity to public market data."""
    settings.data_dir.mkdir(parents=True, exist_ok=True)
    settings.model_dir.mkdir(parents=True, exist_ok=True)
    client = BinanceFuturesClient()
    for symbol in ("BTCUSDT", "ETHUSDT"):
        try:
            result = client.fetch_mark_price(symbol)
            print(f"[green]OK[/green] {symbol}: mark price {result.get('markPrice')}")
        except Exception as exc:
            print(f"[red]FAILED[/red] {symbol}: {exc}")
    print(f"Data: {settings.data_dir.resolve()}")
    print(f"Models: {settings.model_dir.resolve()}")


@app.command()
def collect(symbol: str = "BTCUSDT", interval: str = "5m", days: int = 180):
    """Download historical closed candles and persist Parquet."""
    import pandas as pd
    symbol = symbol.upper()
    if days < 2:
        raise typer.BadParameter("days must be at least 2")
    frame = BinanceFuturesClient().collect(symbol, interval, days)
    if frame.empty:
        raise typer.Exit(code=1)
    path = _path(symbol, interval)
    path.parent.mkdir(parents=True, exist_ok=True)
    if path.exists():
        frame = pd.concat([pd.read_parquet(path), frame])
    frame = frame.drop_duplicates("open_time").sort_values("open_time")
    frame.to_parquet(path, index=False)
    print(f"[green]Saved {len(frame)} candles[/green] → {path}")


@app.command()
def train(symbol: str = "BTCUSDT", interval: str = "5m", horizon: int = 12):
    """Train and evaluate a chronological holdout ensemble."""
    import pandas as pd
    symbol = symbol.upper()
    path = _path(symbol, interval)
    if not path.exists():
        raise typer.BadParameter(f"No data at {path}; run collect first.")
    result = train_model(pd.read_parquet(path), symbol, interval, horizon, settings.model_dir)
    table = Table(title=f"{symbol} {interval} / {horizon}-bar evaluation")
    for key, value in result["metrics"].items():
        table.add_row(key, str(value))
    print(table)
    print(f"[green]Model saved:[/green] {result['model_path']}")


@app.command()
def forecast(symbol: str = "BTCUSDT", interval: str = "5m", horizon: int = 12):
    """Refresh recent candles and generate a forecast from a trained model."""
    import pandas as pd
    symbol = symbol.upper()
    path = _path(symbol, interval)
    if not path.exists():
        raise typer.BadParameter("No historical data; run collect first.")
    latest = BinanceFuturesClient().collect(symbol, interval, 5)
    frame = pd.concat([pd.read_parquet(path), latest]).drop_duplicates("open_time").sort_values("open_time")
    print(predict_latest(frame, symbol, interval, horizon, settings.model_dir))


@app.command()
def news(limit: int = 10):
    """Read latest headlines from configured RSS sources."""
    for item in fetch_news()[:limit]:
        print(f"{item['published_at'] or 'timestamp unavailable'} | {','.join(item['assets']) or 'general'} "
              f"| {item['sentiment_score']:+.2f} | {item['title']}\n{item['url']}")


if __name__ == "__main__":
    app()
