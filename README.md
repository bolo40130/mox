# MOX Quant — Android-first perpetual market intelligence

MOX is an installable, local-first Android app for **ASUS ROG Phone 7 (Snapdragon 8 Gen 2)**. It reads public market data and news, stores research data and mobile models on-device, and supports a local virtual paper-trading ledger. Market-data access is read-only: the app does not connect to exchange accounts, place exchange orders or manage real funds.

See [README-ANDROID.md](README-ANDROID.md) for the mobile app implementation and device build instructions. The Python research pipeline below remains a separate reference and research environment; it is not embedded in Android.

## Project governance and 1.0 delivery

- [Project handbook](docs/MOX_PROJECT_HANDBOOK.md) — development rules, priority system and phase gates.
- [Version 1.0 release scope](docs/MOX_V1_RELEASE_SCOPE.md) — required P0 workflows, deferred work and acceptance conditions.
- [Module workstreams](docs/MOX_MODULE_WORKSTREAMS.md) — ownership, technical contracts and verification mapping.
- [Phase 3/4 execution checklist](docs/PHASE3_EXECUTION_CHECKLIST.md) — CI, APK and device acceptance evidence.

## Capabilities

- Native Android app: Binance-inspired dark interface, BTC/ETH multi-timeframe market view, public REST/WebSocket feeds, local Room database, multi-year candle sync, funding/OI history, RSS headlines, cross-asset mobile model, local forecast ledger and holdout backtest. See [Android app details](README-ANDROID.md).
- Python research pipeline: Binance USDⓈ-M perpetual market data: historical closed OHLCV candles, funding history, mark prices, current open interest, historical open-interest series and order-book snapshots.
- Multi-timeframe collection: 5m, 15m, 1h, 4h and 1d data; higher-timeframe features are joined only after the higher-timeframe candle has closed.
- Local persistence: Parquet for analytical datasets and SQLite (WAL mode) for candles, derivative observations, timestamped news, forecast history and collection-run metadata.
- Technical features: multi-period returns, EMA distance, RSI, MACD, Bollinger position/width, ATR, ADX, stochastic oscillator, VWAP deviation, OBV, Chaikin money flow, Donchian position, realized volatility, volume z-score and taker-buy ratio.
- Derivatives context: funding rates, mark-price basis, open-interest changes and rolling z-scores.
- Cross-asset context: BTC/ETH returns, volatility, EMA state and rolling correlation; companion features are joined only after the paired candle has closed, and stale or discontinuous paired histories are rejected.
- Market regime and risk context: causal ADX(14), EMA(21), directional-indicator alignment and trailing ATR median classify trend-up, trend-down, range or unusually high volatility using a trailing ATR 90th-percentile threshold; the same forecast reports higher-timeframe alignment, BTC/ETH return coupling and prior 20/50-bar swing support/resistance with ATR-normalized distances when those synchronized features are available. A conservative context gate suppresses directional signals during extreme volatility, mixed/conflicting higher-timeframes or when price is within half an ATR of a nearby opposing swing level. Incomplete history returns UNKNOWN.
- News: configurable RSS collection, deduplication, source/publication timestamps, BTC/ETH relevance and transparent keyword sentiment baseline; rolling 1h/24h features expire naturally.
- Python research ensemble: gradient-boosted trees and random forests for directional probabilities and expected-return regression. The Android runtime intentionally uses a separate small regularized logistic / linear model to control RAM, latency and energy use; larger mobile models must prove stable out-of-sample gains before adoption.
- Forecast output: up/down probability, baseline-gated no-edge signal, expected return/price and a holdout-residual price band.
- Validation: expanding-window walk-forward folds, a separate chronological probability-calibration slice, a final purged holdout, majority and Brier baselines, balanced accuracy, fold consistency, edge precision/coverage, Brier score, 10-bin expected calibration error (ECE), AUC and regression MAE/RMSE. Directional signals are withheld unless holdout and walk-forward evidence beat their baselines.
- Backtesting: next-bar execution, configurable threshold, taker fees, slippage, funding events, drawdown, Sharpe, profit factor and equity-curve persistence. Funding events are aligned only to their actual settlement candles; a backtest is refused when the stored event series does not cover the complete holdout window or contains a settlement gap, rather than silently treating missing history as zero cost. Optional volatility targeting sizes exposure from lagged realized volatility and enforces a configurable maximum exposure (no leverage by default).
- Forecast ledger: each live forecast is recorded once per source candle and horizon, then scored against actual future closed candles when the horizon matures.
- Optional Python Streamlit research dashboard for data collection, training, forecasts, data-quality review, backtesting and realized forecast monitoring.
- Data-quality checks: gaps, irregular intervals, duplicate or off-grid timestamps, wrong candle duration, invalid OHLC, nonpositive prices, negative volume and missing or non-finite numeric values.

## Quick start

Requires Python 3.11+.

    python -m venv .venv
    source .venv/bin/activate
    pip install -e ".[dev]"
    cp .env.example .env
    mox doctor

Collect both markets at all supported timeframes, plus derivative data and recent news:

    mox collect-bundle --days 180
    mox derivatives --days 365
    mox news
    mox quality --symbol BTCUSDT --interval 5m
    mox quality --symbol ETHUSDT --interval 5m

Funding history is collected for up to 365 days; the Binance open-interest endpoint is limited to 30 days, so the collector caps that request independently.

Train and forecast:

    mox train --symbol BTCUSDT --interval 5m --horizon 12
    mox forecast --symbol BTCUSDT --interval 5m --horizon 12
    mox backtest --symbol BTCUSDT --interval 5m --horizon 12
    mox evaluate --symbol BTCUSDT --interval 5m --horizon 12

Repeat the train/forecast/backtest/evaluate commands for ETHUSDT. The 5-minute horizons 3, 12, 48 and 288 correspond to 15m, 1h, 4h and 24h. A horizon is measured in bars, not minutes. Forecasts are evaluated only after the exact future candle horizon has closed; records crossing missing candle intervals are not scored.

## Optional Python research dashboard

For the separate Python research environment, run the local web interface:

    streamlit run src/mox_quant/dashboard.py

This is a desktop/reference research interface, not the Android app. It has no exchange order-placement controls.

## Configuration

See `.env.example`. Public market-data endpoints do not require API credentials. Keep secrets out of Git. Data is stored locally under `data/`; model artifacts and holdout predictions are stored under `models/`.

## Important model caveats

- The RSS sentiment scorer is a transparent keyword baseline, not a finance-trained language model. It is not yet a full article-level semantic news model.
- A separate chronological calibration slice is used for sigmoid (Platt) probability calibration when it contains both classes. Calibration is not a guarantee; review Brier score and out-of-sample behavior.
- The empirical price band is derived from final holdout residual quantiles; it is not a guaranteed or formally calibrated prediction interval.
- Walk-forward folds use expanding historical windows and horizon purge gaps, followed by a separate calibration slice and final holdout. This is stronger than random splitting, but it is not yet a full multi-year, multi-regime study across distinct bull, bear and sideways cycles.
- The backtest is a research simulation. It does not model every exchange-specific fill, liquidation, margin, funding settlement or market-impact detail. Results are not live performance.
- Open-interest history availability and retention are limited by the exchange endpoint. Collection coverage is reported by the stored time series; do not assume all requested dates are available.
- News features are only as historically complete as the locally archived RSS records. Running the collector over time improves the archive; old news history is not fabricated.

## Data integrity and safety

This is research software, not financial advice, not a promise of accuracy and not an execution bot. Never trust a forecast without out-of-sample validation. Only closed candles are ingested. Derivative, news, cross-asset and higher-timeframe joins are backward-looking and must not expose future observations to historical rows. Do not connect trading keys or enable automatic order placement in this project. The Android debug build and Python quality/test workflows are run from the integrated `main` branch before distributing an installable APK.

## Autonomous paper trading (isolated feature branch)

The `feature/autonomous-paper-trading` branch adds a local virtual-capital ledger. It is simulation-only: there is no exchange order endpoint, no broker connection and no trading-key support.

- Create a paper account with configurable starting cash (default USD 10,000).
- Record each model decision with its confidence, rationale, source and linked simulated fill.
- Simulate cash-only equity buys/sells and long/short perpetual positions with configurable leverage, fees and slippage.
- Persist positions, fills, fees, realized PnL, perpetual funding settlements, equity snapshots, ROI and max drawdown in SQLite.
- Apply a 15% peak-to-trough drawdown circuit breaker that stops new risk and attempts to flatten the paper position.
- Apply idempotent client order IDs and per-symbol / gross exposure limits.
- A forecast with no approved edge moves the target position to flat; confidence thresholds and target allocation are configurable. Weak directional forecasts do not churn existing positions.
- The continuous `paper-auto` runner evaluates a configurable mix of stocks and perpetuals, with one decision per closed candle; keep the process running to continue the simulation.
- The initial autonomous CLI runner supports BTCUSDT and ETHUSDT perpetuals plus daily US-listed equities through Stooq (tickers such as AAPL default to AAPL.US). The first release keeps stock and USDT futures accounts USD-denominated, treating USDT at par with USD for simulation; European listings and FX conversion are deferred. Daily equity validation understands weekends and normal market closures; irregular multi-session gaps are rejected.
- The Streamlit dashboard exposes virtual capital, open positions, decisions, simulated fills and ROI. The Android portfolio screen and unattended scheduled decision loop remain in development.

Example:

```bash
mox paper-init --initial-cash 10000 --quote-currency USD
mox paper-run --symbol BTCUSDT --interval 5m --horizon 12
mox stock-collect --symbol AAPL --days 1500
mox stock-train --symbol AAPL --horizon 5
mox paper-run --market equity --symbol AAPL.US --interval 1d --horizon 5
mox paper-auto --symbols BTCUSDT:perpetual,ETHUSDT:perpetual,AAPL:equity --poll-seconds 900
mox paper-status
mox paper-orders
```

All balances and fills are virtual. A profitable simulation is not evidence that a strategy will be profitable with real capital.

## Architecture

- `providers/`: Binance and RSS adapters
- `features.py`: causal technical indicators and targets
- `derivatives.py`, `news_features.py`, `cross_asset.py`, `timeframes.py`: timestamp-safe context joins
- `storage.py`: SQLite persistence
- `data_quality.py`: source integrity checks
- `validation.py`: purged expanding-window validation
- `modeling.py`: classifiers, regressors, calibration, holdout evaluation and inference
- `forecast_history.py`: persistent forecast ledger and realized performance
- `backtest.py`: cost-aware research simulation
- `dashboard.py`: local Streamlit interface
- `cli.py`: command-line workflow

## Extension path

Gold and EUR/USD can be added later through separate data-provider adapters. Their trading hours, contract specifications, funding mechanics and price conventions differ, so they should not be mixed into crypto futures training data.

No API secrets are needed for the initial read-only Binance data workflow.
