# Mox Quant

Online quantitative research and forecasting for BTCUSDT and ETHUSDT perpetual futures.

## First release
- Binance USDⓈ-M historical and current market data.
- OHLCV, funding rate, mark price and open interest.
- Causal technical features: returns, EMA, RSI, MACD, Bollinger Bands, ATR, volatility and volume.
- Timestamped RSS news collection with transparent keyword sentiment baseline.
- Directional probability models for configurable horizons.
- Chronological holdout evaluation; no random shuffling.
- Fee/slippage-aware backtesting is part of the next implementation milestone.
- Provider adapters are designed for later gold and EUR instruments.

## Quick start
Requires Python 3.11+.

    python -m venv .venv
    source .venv/bin/activate
    pip install -e ".[dev]"
    cp .env.example .env
    mox doctor
    mox collect --symbol BTCUSDT --interval 5m --days 180
    mox train --symbol BTCUSDT --interval 5m --horizon 12
    mox forecast --symbol BTCUSDT --interval 5m --horizon 12

For 5-minute candles, horizons 3, 12, 48 and 288 correspond to 15m, 1h, 4h and 24h.

## Safety and evaluation
This is research software, not financial advice, not a promise of accuracy and not an execution bot. Never trust a forecast without out-of-sample validation. Future candles and future news must never enter past features. Include fees, slippage and funding in any strategy backtest. Probabilities are estimates, not certainties.

## Layout
- src/mox_quant/providers: market and news providers
- features.py: causal feature engineering
- modeling.py: model training, chronological evaluation and inference
- cli.py: command-line entry points

Secrets belong in local environment variables, never in Git. Market data is stored locally under data/.
