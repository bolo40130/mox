# MOX Quant — Android app

Native Android companion for MOX BTC/ETH perpetual-market research.

## Target device

Designed first for ASUS ROG Phone 7 (Snapdragon 8 Gen 2 / Adreno 740). The app uses Kotlin and Jetpack Compose. Public market snapshots and closed candles are cached in an on-device Room/SQLite database.

## Current mobile implementation

- Native Binance-inspired dark market terminal.
- BTCUSDT and ETHUSDT USDⓈ-M perpetual market selection.
- Public Binance REST data: 24-hour ticker, closed klines, mark/index price, funding rate, current open interest and top-of-book spread.
- Local Room persistence and offline display of cached snapshots/candles.
- Network-constrained WorkManager refresh for 1-hour BTC/ETH candles.
- No exchange API key, account login, trading permissions or order execution.

## Build

Open the repository in Android Studio (JDK 17, Android SDK 35), sync Gradle and build the `app` module.

## Important status

The native market-data shell is the first Android port milestone. The Python research engine is not yet running on Android. Forecasting, backtesting, news archive/sentiment, historical training and the forecast ledger must be ported or converted to a mobile inference format before the mobile app can claim those capabilities. The Forecast screen intentionally shows no fabricated model output.

The app is read-only research software, not financial advice or a trading bot.
