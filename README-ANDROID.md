# MOX Quant — Native Android app

MOX is being built as an installable Android app first, targeting the ASUS ROG Phone 7 (Snapdragon 8 Gen 2 / Adreno 740). The mobile app is a local-first, read-only BTC/ETH perpetual-market research terminal with public internet data.

## Mobile capabilities implemented in this development branch

- Native Kotlin + Jetpack Compose interface with Binance-inspired dark styling.
- BTCUSDT and ETHUSDT USDⓈ-M perpetual market selection.
- REST market data: 24-hour ticker, closed candles, mark/index price, funding rate, current open interest and top-of-book spread.
- WebSocket ticker, mark-price and selected-timeframe kline updates while the market screen is visible, with reconnect backoff and finalized-candle persistence.
- Multi-timeframe charts: 5m, 15m, 1h, 4h and 1d.
- Paginated historical candle collection with interval-aware ranges from 30 days up to 3 years, stored locally for training.
- Room / SQLite local persistence and cached market view when offline.
- Network-constrained WorkManager background refresh.
- Public RSS headlines, BTC/ETH relevance filtering and transparent keyword sentiment, archived locally.
- Up to 365 days of historical funding-rate events and up to 30 days of 5-minute open-interest collection, stored locally; Binance retention limits are respected.
- Lightweight logistic direction and linear expected-return model trained on the phone from causal technical, funding, open-interest, timestamp-safe news and BTC/ETH cross-asset features. Long histories are deterministically thinned in chronological order to at most 50,000 samples to bound feature-vector memory and training cost. Both BTC and ETH histories are required for consistent paired-market training; longer horizons require more contiguous candles. The model uses separate training, calibration, validation-gate and final holdout slices.
- Causal market-regime and volatility-risk context in the Python forecast research pipeline, using ADX(14), EMA(21), directional indicators and trailing ATR median; insufficient history is reported as UNKNOWN rather than guessed.
- Separate validation-slice majority-baseline, balanced-accuracy and Brier-skill gating, plus untouched final holdout checks against direction and Brier baselines; signal remains NO_EDGE unless both validation and holdout evidence pass. The holdout is used only as a final approval gate, not for model fitting.
- Local forecast ledger, exact-horizon realized scoring, Brier / direction-accuracy tracking and cost-aware holdout backtest with next-bar entry, fees, slippage and archived funding; the app refuses to report a cost-aware result unless funding events cover the entire holdout window without long settlement gaps. Mobile backtest trade eligibility is determined only by the earlier validation slice; the final holdout is not reused to select trades. Local model files are schema-versioned, bound to their asset, horizon and candle interval, and rejected if feature arrays, scales, coefficients or evaluation metrics are malformed. After a model-schema update, retrain once; older local artifacts are safely rejected rather than reused. Forecasts surface ATR(14), 20-bar realized volatility, a lightweight on-device trend / high-volatility regime, ATR percentile and prior 20/50-bar swing support/resistance. The app suppresses directional bias during unusually high volatility, an opposing EMA trend or proximity within half an ATR of an opposing swing level; these are risk filters, not trading instructions.
- No exchange API key, account login, trading permissions or order execution.

## Device and build

- Primary device: ASUS ROG Phone 7, Snapdragon 8 Gen 2, Adreno 740.
- Android build: JDK 17, Android SDK 35, Gradle 8.9, Android Gradle Plugin 8.7.3 / Android Studio.
- Open the repository in Android Studio, sync Gradle and build the `app` module.

## First-run workflow

1. Open **Market** and select a timeframe.
2. In **Settings**, sync historical candles for BTCUSDT and ETHUSDT using the same timeframe. The model requires a horizon-dependent contiguous history: about 754 candles for a 4-bar horizon and 3,718 candles for the maximum 288-bar horizon; daily candles need a multi-year range.
3. Sync up to 365 days of funding events and up to 30 days of open-interest history. The mobile holdout backtest requires funding coverage across its full test window.
4. Open **News** and fetch the latest RSS headlines.
5. Open **Forecast**, choose a horizon and train the on-device model.
6. Generate / record forecasts, then use **History** to inspect exact-horizon outcomes and the chronological holdout backtest.

The first sync needs an internet connection. WorkManager refreshes public market snapshots every 15 minutes and RSS headlines about every 6 hours when Android permits background work. Once downloaded, candle history, headlines and model files remain in private app storage and can be reused offline.

## Local storage and network behavior

- Market candles, snapshots and RSS headlines are stored in the app's private Room / SQLite database.
- Model files are stored under the app's private files directory.
- Binance public endpoints and RSS feeds are accessed over HTTPS/WSS.
- Cached market data remains available without a connection.
- Background sync is constrained to network availability. It is not a guaranteed real-time service; Android may defer background work to protect battery.

## Model limitations

The selected on-device architecture is a deliberately small regularized logistic direction model plus a linear expected-return model, not a direct port of the Python HistGradientBoosting / RandomForest research ensemble. This is the best initial fit for predictable RAM use, low model size and CPU-only Snapdragon 8 Gen 2 operation; increasing model size is not assumed to improve out-of-sample accuracy. It uses causal technical features plus as-of funding, open-interest and timestamp-safe RSS context, with a chronological holdout. Direction probabilities are calibrated on a separate chronological slice; a further validation slice gates whether the model may emit a directional bias; final accuracy, Brier score and return MAE are measured on a later untouched holdout. Calibration is not a guarantee. The empirical residual band is descriptive, not a guaranteed prediction interval. The Python research pipeline separately evaluates a compact gradient-boosting / random-forest ensemble with purged walk-forward validation. It is a research comparator, not a mobile runtime dependency. A larger mobile model will only replace the selected lightweight model if repeated chronological tests show a stable improvement that justifies its additional latency, RAM and energy cost. Mobile thermal, power and inference-time measurements must be collected on the actual device before claiming a performance winner.

The Python research pipeline remains in the repository as a separate reference and research environment. The Android app must not claim parity with that pipeline until the corresponding mobile feature, validation and evaluation logic is implemented.

The isolated `feature/autonomous-paper-trading` branch adds a device-local virtual USDT account, perpetual position ledger, fees, realized/unrealized PnL, ROI and max-drawdown tracking. It can run a user-enabled WorkManager decision loop on the validated 1h / 4-bar model (Android may defer the 15-minute periodic request). It never submits exchange orders or uses API trading keys. This remains a paper-trading experiment, not financial advice or evidence of live profitability.
