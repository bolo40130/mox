# Mox Quant — Version 1.0 Release Scope

Version: 1.0  
Effective date: 2026-12-15  
Status: Scope freeze for 1.0 convergence

This document translates the project handbook into a release checklist. It intentionally narrows active work to the smallest complete product that fulfills the established Mox goal.

## 1. Release promise

Mox 1.0 provides a local Android market-intelligence and AI-assisted **virtual trading** experience for BTC/ETH perpetual markets. It provides no real-money execution and no exchange-account integration.

## 2. Required for 1.0 (P0)

| Area | Required behavior | Release evidence |
|---|---|---|
| App foundation | Install, launch, navigate six existing destinations, restore persisted settings/account | Exact APK inspection and ROG Phone 7 smoke test |
| Market | BTC/ETH supported intervals; validated closed candles, ticker/Mark Price freshness and explicit stale/missing states | Existing market/cache tests plus device refresh/offline checks |
| News | Fetch and persist supported RSS items, timestamp and filter BTC/ETH correctly; show empty/error states | Existing news tests and device interaction |
| Forecast | Train/load compatible local model, causal context, validation/holdout approval, forecast or explicit NO EDGE | Existing model/context tests; insufficient/stale-data checks |
| Paper account | Create/reset virtual account, settings, manual/automatic decisions and status | Ledger instrumentation and device workflow |
| Virtual execution | Long/short, open/add/reduce/close/reverse; fees, spread, funding, margin, leverage, stop and liquidation | Existing risk/ledger tests and reconciliation |
| Automation | One decision per eligible closed candle; automation toggle and symbols persist; no action on stale/unapproved inputs | Worker/replay tests and device status checks |
| Offline catch-up | Replay closed historical trade/Mark Price/funding events chronologically; pause on gaps; idempotent atomic checkpoint | Existing planner/ledger tests plus restart/network-loss device scenario |
| History & performance | Positions, fills, completed cycles, cash, realized/unrealized PnL, fees, funding, ROI and drawdown reflect ledger | Summary/ledger reconciliation |
| Safety | No trading credentials, real order endpoint or real-money execution path | Static dependency/manifest/call-path review |

Only the existing BTC/ETH scope and supported intervals are included. The 10% open/10% close fee setting remains an extreme stress-test configuration, not a claim about exchange fee schedules.

## 3. Not required to ship 1.0

These are deferred and must not delay the first accepted release:
- More coins, exchanges, equities, FX or commodities.
- Real trading or exchange API integration.
- New neural architectures, LLM agents, embeddings/vector search or experimental sentiment models.
- Additional indicators and strategy families beyond the current validated baseline.
- More elaborate backtest optimization or strategy discovery.
- Cloud accounts, cross-device synchronization or remote dashboards.
- Broad MainActivity/ViewModel rewrite, Gradle module extraction or cosmetic redesign.
- Extra reports/charts that do not fix a P0 usability or correctness problem.

## 4. Acceptance scenarios

The 1.0 candidate must pass these end-to-end scenarios:

1. **Fresh install:** install and launch; database/account initialization succeeds; all six destinations open.
2. **Market integrity:** select BTC and ETH; refresh supported intervals; verify stale/missing data is clearly identified and never treated as fresh.
3. **Forecast safety:** insufficient history, invalid model, stale observations or failed approval gate produces no directional trading approval.
4. **Paper opening:** create/reset a disposable virtual account; execute a valid paper open; confirm cash, margin, fee, position and history agree.
5. **Position lifecycle:** add, partially reduce, close and reverse; confirm each cycle and fee/funding attribution reconcile.
6. **Risk boundaries:** test configured leverage/exposure, fee stress, funding debit, stop-loss and Mark Price liquidation; reject unsafe risk increases.
7. **Automation:** enable/disable automatic paper trading; confirm one decision per eligible closed candle and no duplicate decision after retry.
8. **Offline recovery:** create a disposable position, interrupt network/close app, restore connectivity and relaunch; replay catches up in order, or pauses with a clear missing-data reason.
9. **Restart persistence:** force-stop/relaunch; account, positions, settings and replay checkpoint remain consistent.
10. **Safety:** confirm the app never asks for exchange trading keys and no real order is sent.

## 5. Release stop conditions

Do not call the build 1.0-ready if any of the following remains:
- Unit tests for a P0 invariant fail without an understood and corrected cause.
- Ledger cash, position, fee, funding, cycle PnL or equity do not reconcile.
- Stale/missing market or Mark Price data can trigger a new risk-increasing decision.
- Replay can skip a missing event, duplicate a committed event or advance its checkpoint ahead of ledger settlement.
- App restart/reset can let a stale worker mutate the current account.
- The APK is missing, corrupt, incorrectly identified or not verifiably signed.
- The exact release candidate has not completed target-device P0 acceptance.

## 6. Current execution status

- Scope: frozen by this document.
- Active development: P0 defects and release verification only.
- New feature work: paused until 1.0 acceptance.
- Current Phase 3 diagnostics run: inspect the completed workflow and retained JUnit report before deciding the next code change.
- Final APK and ROG Phone 7 acceptance: not yet claimed.

## 7. Change approval

A proposed addition must include:
- The P0 user workflow it blocks or the concrete defect it fixes.
- Why it cannot be deferred to 1.1.
- The affected module/files and existing test target.
- The verification/build impact.

If these facts are absent, it is not admitted into the 1.0 scope.
