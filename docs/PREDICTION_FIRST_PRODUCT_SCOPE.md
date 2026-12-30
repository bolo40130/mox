# Mox Quant — Prediction-First Product Scope

Status: approved direction, implementation pending
Baseline: `acd12ce00d2e3218b10ade15572a9e1ce5ff616b`
Branch: `product/prediction-first`

## Product decision

Mox Quant is changing from an AI paper-trading simulator into a local-first market forecasting and forecast-verification app. The primary user outcome is to understand a forecast in plain language and later see whether it was correct.

The paper-trading engine is no longer a 1.0 product requirement. Do not expand, repair, or expose automated paper trading as a core workflow during this product transition. Existing paper-trading code and stored data must not be destructively removed as part of the first migration; isolate it from the primary navigation and preserve existing databases until a separately reviewed cleanup/migration decision.

## Primary workflow

1. Select BTC or ETH and a forecast timeframe.
2. Refresh and validate market data.
3. Train/load the local model when needed; otherwise produce a forecast from a valid saved model.
4. Display a concise forecast card.
5. Persist an immutable forecast snapshot.
6. Evaluate it only after the exact target candle has fully closed.
7. Show historical accuracy and target/range evaluation using only completed, eligible forecasts.

## Forecast card

Every card must identify:
- Asset and timeframe.
- Source candle close time and forecast start time.
- Forecast horizon in both candle count and human-readable duration.
- Direction probabilities (up/down) and an explicit "no reliable edge" state.
- Current/reference price.
- Support and resistance levels, only when derived from validated market structure.
- Expected price or target zone, with a clear method/uncertainty label.
- Forecast expiry/evaluation time.
- Invalidation conditions and market-data freshness status.

Do not force a support, resistance, or target value when evidence is weak or unavailable. Show "not available / insufficient evidence" instead. Probabilities must be calibrated and presented as model estimates, not certainty or profit probability.

## Unified timeline

Use one canonical timeline definition across forecast generation, cards, persistence, history, and evaluation:
- source candle = latest fully closed candle used by the model;
- start = source candle close;
- horizon = N complete candles of the selected interval;
- target candle = the exact candle ending at the horizon boundary;
- evaluation occurs only after that target candle is fully closed and available.
Display both the source close timestamp and the expected evaluation timestamp. Never mix candle-open and candle-close semantics.

## Persistence and historical verification

- Store each forecast once using a stable identity derived from asset, timeframe, horizon, and source candle.
- A later forecast must never overwrite an earlier forecast or its evaluated result.
- Persist probability, expected return/price range, support/resistance/target fields, source price/time, horizon, model/version metadata, and data-quality state.
- Grade direction only after the exact target candle closes.
- Evaluate price target/range separately from direction; do not treat a directionally correct forecast as a target hit.
- Track pending, evaluated, invalid-data, and unscorable states separately.
- Historical accuracy must state sample count and timeframe/horizon. Exclude overlapping forecast windows or report the overlap policy explicitly.
- Keep immutable prediction snapshots so model retraining cannot rewrite past forecasts.

## 1.0 priority

P0:
- Reliable market refresh and stale/gap protection.
- Stable forecast generation and clear no-edge fallback.
- Forecast card with direction probabilities, validated support/resistance, target range, and unified timeline.
- Immutable local forecast history.
- Automatic evaluation after target candle close.
- Historical direction accuracy, target/range hit rate, sample count, and forecast error.
- Simple BTC/ETH and timeframe selection.
- Local-only operation; no real-account or real-money integration.

P1:
- Additional chart overlays, advanced model diagnostics, expanded assets/timeframes, richer explanations.

Out of primary scope:
- Automated paper trading, positions, leverage, margin, liquidation, fees, funding settlement, and trading automation UI.
- Any real-money or exchange-account execution.

## Verification gates

Before implementation, inspect existing forecast persistence and accuracy code, model output semantics, UI navigation, database migrations, and all callers. Preserve existing forecast-history data. Add only targeted tests for new prediction fields, immutable snapshots, timeline boundaries, support/resistance validation, and separate direction/target grading. Distinguish source review, unit tests, instrumentation, CI build, and physical-device acceptance. Do not claim runtime acceptance without a device test.
