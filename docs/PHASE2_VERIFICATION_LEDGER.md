# MOX Quant — Phase 2 Verification Ledger

Date: 2026-12-12
Baseline commit: be5cee267d9dabee767ab66fc780d2bf1eec88c1
State: Phase 2 parallel development; runtime verification remains frozen.

## Rules

- Static review, targeted test-source preparation and build-configuration review are allowed.
- Unit tests, instrumentation tests, Gradle tasks, lint, Android builds, emulator/device runs, CI and GitHub Actions are NOT RUN and remain prohibited until Phase 3/4.
- A source-level observation is not a test pass.
- Each module status below is a partial review, not a complete sign-off.

## Module review status

| Module | Review state | Evidence inspected | Findings / remaining work |
|---|---|---|---|
| M1 Market data and quality | PARTIAL — active | MarketApi.kt, MarketRepository.kt, MarketStreamClient.kt, LocalMarketStore.kt; MarketCacheValidationTest, NewsApiTest and replay planner test sources | REST/WS timestamp and pagination guards, cache-boundary validation for trade/Mark Price candles, ticker, funding and OI, plus news cache/model validation and deduplication are covered by source and regression additions (fc8f7eb..., 9a1c848...). Full end-to-end freshness, coverage and concurrent refresh review remains open; tests NOT RUN. |
| M2 Model and forecast | PARTIAL — active | MobileContextBuilder.kt, MobileQuantModel.kt, MobileContextBuilderTest.kt, MobileQuantModelTest.kt; train split and artifact version gates | Chronological split, model-fit/approval cutoffs, causal observation timing, EMA gap resets, funding/news duplicate normalization and feature-window fixes have source coverage (a39c3eb..., 0aa70d7..., 9a1c848...). Full optimizer/artifact/forecast/backtest lifecycle and causal test-map review remain open; tests NOT RUN. |
| M3 Risk and sizing | STATIC REVIEW COMPLETE — runtime pending | PaperRiskRules.kt, PaperRiskRulesTest.kt, PaperTradingStore.executeForecast() and risk settlement callers | Completed bounded caller-to-ledger review: estimate/adjustment outputs feed cash, fees, position state, event snapshots, cycle adjustments and equity snapshots in one SQLite transaction; risk-increasing exposure and margin limits are checked before writes. Confirmed fee/margin, malformed entry and arithmetic overflow guards. Existing suite plus three focused regression cases cover the confirmed gaps. Test inventory frozen; tests NOT RUN. Reopen only for a concrete Phase 3/4 failure or newly identified defect. |
| M4 Paper ledger | STATIC REVIEW COMPLETE — runtime pending | PaperTradingStore.kt, PaperSummaryCalculator.kt, PaperTradingStoreInstrumentedTest.kt; migrations v1–v12 | Reviewed transactional order execution, add/reduce/close/reverse cycle attribution, funding cursor and historical snapshot rules, forced liquidation/stop-loss settlement, cash adjustments, snapshot/ROI/drawdown normalization, summary reconciliation and v1–v12 upgrade sequence. Existing instrumented cases cover funding idempotency/backfill, rollback, migration boundaries v8/v11, cash-flow neutrality, cycle totals and forced exits. No confirmed static accounting defect remains in the reviewed paths. Test inventory frozen; tests NOT RUN. Reopen only for a concrete Phase 3/4 failure or new defect. |
| M5 Offline replay | PARTIAL — active | OfflineReplayPlanner.kt, OfflineReplayCoordinator.kt, PaperTradingStore.applySynchronizedReplayBatch/settleReplayFrame/checkpoint CAS, replay instrumentation cases | Confirmed synchronized trade/mark bars, funding history coverage and strict event ordering are validated before writes; each bounded ledger batch and its watermark update commit atomically, while account-generation guards reject stale batches after reset. Remaining work: full cursor semantics across all live/replay transitions and failure-injection matrix. |
| M6 Workers and lifecycle | PARTIAL — active | PaperTradingWorker.kt, MainActivity.kt WorkManager scheduling and startup lifecycle | Market/news workers use connected-network periodic schedules; paper worker uses 15-minute periodic work with connected constraint and exponential retry, checks persisted automation state after replay, and rejects stale marks for open positions. Fixed startup catch-up being gated on opening page 4: replay now starts on app launch, retains page-entry retry, and serializes concurrent triggers with a coroutine Mutex in 13a431bdfe4755a6b94d9fd822dab7974e430057. Still need full interruption/process-death and worker-state transition audit. |
| M7 UI and interaction | PARTIAL — active | MainActivity.kt app shell, PaperTradingPage, MarketPage, NewsPage, ForecastPage, HistoryPage and SettingsPage | Traced primary market symbol/interval/refresh, news refresh/translation, forecast train/record, history filters/backtest, paper account/adjustment/reset/risk settings/automation/manual decision, and settings language/history/derivatives sync actions to real callbacks and persistence/work APIs. Corrected the storage label from Room/SQLite to SQLiteOpenHelper to match the actual database implementation. No empty primary click callbacks found in the inspected page ranges. Remaining: full state/error/loading review, accessibility and interaction edge cases, and UI test-gap mapping. No runtime interaction test executed. |
| M8 Build and release | PARTIAL — static config only | settings.gradle.kts, root build.gradle.kts, app/build.gradle.kts, manifest, ProGuard rules, Android README | One Gradle app module; compileSdk 35, minSdk 26, targetSdk 35, Java 17, AGP 8.7.3, Kotlin 2.0.21; release minification enabled. Manifest declares INTERNET and ACCESS_NETWORK_STATE only; no exchange-account or order permission. No explicit release signing configuration was found in the inspected app Gradle file. ProGuard currently keeps the entire app data package. Build/package verification remains NOT RUN. |

## M1 defect record

**Issue:** MarketStreamClient.onMessage() checked socket identity before parsing, then queued a main-thread runnable that only checked active state. If the selected symbol or callback changed before the queued runnable executed, an old socket update could be delivered to the new screen callback.

**Correction:** Commit be5cee267d9dabee767ab66fc780d2bf1eec88c1 captures the source callback and rechecks active state, socket identity and callback identity on the main thread. The callback reference is volatile to make cross-thread replacement visible.

**Regression test source:** MarketStreamClientTest.kt
- queuedUpdateFromPreviousSocketIsDiscardedAfterReconnect
- queuedUpdateIsDiscardedWhenCallbackHasBeenReplaced
- queuedUpdateIsDiscardedAfterStreamStops
- currentSocketAndCallbackMayReceiveTheirQueuedUpdate

**Execution:** NOT RUN (frozen).

## M2 defect record

**Issue:** The 20-period cross-asset correlation computes 20 returns, which require 21 contiguous closes. The previous guard checked only the 20 closes corresponding to return endpoints; a missing paired candle immediately before the first endpoint could therefore be bridged silently.

**Correction:** Commit 2ab9e62542c056913ca61f8836b4104ff1317bb6 expands the continuity check to include the full 21-close window for both target and paired assets.

**Regression test source:** `crossAssetReturnsDoNotBridgeMissingCandleIntervals` now also checks the boundary case at index 40, where the missing paired candle is the base close for the first return.

**Execution:** NOT RUN (frozen).

## M3 defect record

**Issue:** Finite user inputs could overflow derived order notional, quantity or per-unit values in `estimate()`, allowing a non-finite order estimate to escape. Liquidation checks could similarly compare infinities after mark-notional or unrealized-PnL overflow instead of stopping risk settlement.

**Correction:** Commit c25e5b458fdbff1b4a4a4322786c5bbad15a6571 validates derived estimate and liquidation intermediates and rejects overflow before returning a result.

**Regression test source:**
- `orderEstimateRejectsFiniteInputsThatOverflowNotionalOrQuantity`
- `liquidationCheckRejectsFiniteInputsThatOverflowMarkNotional`

**Execution:** NOT RUN (frozen).

## M7 UI interaction review note

**Scope inspected:** App navigation and page dispatch; market symbol/interval selection and refresh; news refresh, filter and translation actions; forecast horizon, local training and forecast recording; history filters and holdout backtest; paper account creation, cash adjustment, reset confirmation, risk-setting save, automation switch, manual AI decision and refresh; settings language, history range, market-history sync and derivatives sync.

**Static finding:** The inspected primary actions are wired to state updates, local persistence, repository operations or WorkManager scheduling. No empty primary `onClick` callbacks were found in the inspected ranges. This is a source trace only and does not establish that the controls behave correctly at runtime.

**Correction:** The Settings page previously described storage as "Room / SQLite" although the account store is implemented with Android `SQLiteOpenHelper`. The label now accurately identifies `SQLiteOpenHelper`.

**Remaining:** Complete loading/error-state and state-restoration review, accessibility and edge-case review, plus UI test-gap mapping.

**Execution:** NOT RUN (frozen).

## M4 migration defect record

**Issue:** The v11→v12 migration seeds an open legacy position as an incomplete position cycle. It already copied the position's accumulated funding into the cycle's `funding_pnl`, but initialized `net_pnl` to zero. This violated the cycle accounting invariant `net_pnl = gross_realized_pnl - fees + funding_pnl` and left the migrated cycle internally inconsistent when later funding or exit events were applied.

**Correction:** The v12 seed now initializes `net_pnl` from the same persisted accumulated-funding amount while retaining zero reconstructed gross realized PnL/fees and `is_complete=0`. The cycle remains excluded from completed-cycle win-rate statistics because its pre-migration opening costs cannot be fully audited.

**Regression test source:** `versionElevenMigrationCarriesLegacyFundingIntoCycleNetPnl` simulates a v11 database with an open position and booked funding, reopens it through the v12 migration, and checks both the accounting identity and incomplete-cycle marker.

**Execution:** NOT RUN (frozen).

## M5/M6 lifecycle review note

**M5 checkpoint ordering:** `applySynchronizedReplayBatch()` validates the complete bounded synchronized batch before opening its database transaction, processes all frames inside that transaction, then compare-and-sets the READY checkpoint before committing. A failure before `setTransactionSuccessful()` rolls back the batch and leaves the checkpoint unchanged. `markReplayBlocked()` is guarded by both expected watermark and account generation.

**M6 startup gap:** Previously, foreground offline replay was only invoked by the paper-trading page effect. Commit 43dd48cc92f9fd9dc24f51b3551bc2e05c5a752f moves a catch-up trigger into app startup while retaining page-entry retry. Commit 13a431bdfe4755a6b94d9fd822dab7974e430057 serializes concurrent startup/page-entry triggers with a coroutine Mutex; a waiting caller rechecks the persisted checkpoint after the first invocation completes.

**Execution:** NOT RUN (frozen). The source change has not been compiled or exercised on device.

## Verification reuse policy

For every future PASS, record the exact commit/tree, command, test/build target, dependency/toolchain fingerprint and environment. Unchanged dependency closures may reuse that result; changed closures invalidate only their affected checks. Gradle's own incremental build cache may reuse outputs when Gradle validates all declared inputs. Reuse never substitutes for the final immutable-candidate release build and artifact inspection.

Late-phase parallel build is authorized only after all near-end entry criteria in MOX_MODULE_WORKSTREAMS.md are met and Phase 3 is explicitly opened. Until then all execution below remains NOT RUN and prohibited.

## Build and test execution ledger

| Verification | Status | Reason |
|---|---|---|
| Kotlin/JVM unit tests | NOT RUN | Frozen until Phase 3/4 |
| Android instrumentation tests | NOT RUN | Frozen until Phase 3/4 |
| Gradle sync / dependency resolution | NOT RUN | Frozen until Phase 3/4 |
| Lint / static analysis task | NOT RUN | Frozen until Phase 3/4 |
| Debug APK build | NOT RUN | Frozen until Phase 3/4 |
| Release APK build / signing | NOT RUN | Frozen until Phase 3/4 |
| Emulator install / launch | NOT RUN | Frozen until Phase 3/4 |
| ROG Phone 7 acceptance | NOT RUN | Frozen until Phase 3/4 |
| GitHub Actions / CI | NOT RUN | Frozen until Phase 3/4 |

## Immediate parallel queue

1. M1: audit stale/fresh market state from REST and WebSocket through UI; map cache age boundaries and add targeted test source where a deterministic seam exists.
2. M2: inspect feature timestamp cutoffs, training split boundaries and model artifact compatibility.
3. M3: complete risk boundary matrix and inspect every formula against its ledger caller.
4. M4: audit transaction boundaries, schema migrations and all position-cycle update paths; keep edits serialized.
5. M5: inspect replay funding cursor and checkpoint commit ordering across every failure path.
6. M6: inspect WorkManager constraints, periodic scheduling, retry and cancellation behavior.
7. M7: map every interactive control to state mutation, persistence and visible feedback; isolate UI extraction proposals before code moves.
8. M8: prepare exact Phase 3/4 test/build commands, signing approach and artifact checklist without executing them.

No module is marked fully verified. The next update must promote a module only when its source review and relevant evidence are complete.


## M1 follow-up: cached-vs-live market status (static review)

- Finding: `MarketScreenState` defaulted to `isOffline=false`. On a fresh launch, before the first successful HTTP refresh or WebSocket update, the top-level status could therefore label an empty/loading or cache-only state as LIVE MARKET.
- Fix: default market state to offline/cache status; when cached ticker/candles are loaded, preserve the ticker's persisted `updatedAt` and explicitly keep offline/cache status; after a successful REST refresh, use the exchange ticker's `updatedAt` and explicitly clear offline status. A live stream event continues to clear the offline status.
- The paper-risk freshness path remains independently timestamped from `MarketTicker.updatedAt`; ordinary ticker/kline stream events do not refresh mark-price freshness.
- Added regression test source for the default cache/offline state.
- Verification: source/static review only. Unit tests, instrumentation tests, Gradle and runtime checks remain NOT RUN under the Phase 2 freeze.


## M4 migration regression test: static test-harness review

The v11→v12 funding-cycle migration regression test was checked against the current source and Android test fixture:

- The test fixture deletes and opens the same `mox-paper.db` through the instrumentation target context; the migration test closes that helper and reopens the same database using the same context.
- `SQLiteOpenHelper.close()`, the public `writableDatabase` accessor and `SQLiteDatabase.setVersion(11)` are consistent with the test's use of the framework APIs.
- The test first creates a real open position and books a funding event through `applyFunding()`; it then removes only the v12 cycle table, sets the database version back to 11, closes the helper, and triggers the actual `onUpgrade(11,12)` path on the next database access.
- The migration seeds the active cycle's `funding_pnl` and `net_pnl` from the persisted position's `accumulated_funding`; the test asserts the accounting identity and that the legacy open cycle remains incomplete.
- This is a credible migration-boundary regression test by static inspection. It is **not** a runtime PASS; instrumentation execution remains NOT RUN under the Phase 2 freeze.


## M4 decision-boundary validation follow-up

- Static review found that `executeForecast()` relied on later position-event validation for some identity fields. A HOLD decision could therefore persist a blank symbol or invalid source candle timestamp without reaching that later guard.
- The ledger entry point now validates a normalized non-empty symbol (maximum 32 characters, no control characters), a non-empty bounded signal, positive source candle open time, positive market event time, and non-negative position-event ordering before opening the database transaction.
- Added instrumentation regression source covering blank symbol, zero source timestamp, and negative event ordering; it also asserts no decision or trade rows were persisted after rejection.
- Static review only. Instrumentation tests, Gradle and build remain NOT RUN under the Phase 2 freeze.


## M5 funding settlement overflow guard

- Static review found that a finite positive funding payment could still overflow the persisted account cash when added to a large but finite balance. The previous SQL expression `cash=cash+payment` did not validate the derived balance before writing.
- Funding settlement now calculates and validates the candidate account cash and accumulated batch total before inserting the payment row or mutating account/position balances. The existing enclosing transaction remains the rollback boundary.
- Added instrumentation regression source using a deliberately extreme but finite account balance and funding event; it asserts the overflow is rejected and payment, cursor, position funding and cash remain unchanged.
- Static review only; instrumentation and build execution remain NOT RUN under the Phase 2 freeze.


## M5 non-aligned checkpoint AI-context boundary fix

- Static review found that replay context retrieval ended at `checkpointTime + 1`, while the required source candle is the candle immediately preceding the next replay-frame boundary. When a checkpoint is a wall-clock timestamp inside an interval (as at account creation or when enabling automation), that candle can close after the checkpoint but before replay begins. The old code both excluded it from the API request and required it in the validated context, causing automatic catch-up to fail closed.
- Added `replayContextEndExclusive()` to derive the next replay-frame boundary with checked arithmetic. Context retrieval now ends exclusively at that boundary and validates through the preceding fully closed candle. This does not introduce look-ahead: the candle is closed before the first replay frame opens.
- Added planner regression sources for a non-aligned hourly checkpoint and exclusion of the first replay candle.
- Static review only. Unit/instrumentation tests and Gradle/build remain NOT RUN under the Phase 2 freeze.


## M5 funding-ledger input hardening

- Static review found that replay/network callers already reject duplicate funding timestamps, but the shared `PaperTradingStore.applyFunding()` boundary did not. A direct or future caller could submit conflicting rows at one timestamp; the first row would be booked and the later row silently treated as an already-booked duplicate.
- The store now validates funding-event uniqueness and finite/range constraints before opening the ledger transaction or mutating rows/cursors.
- Added instrumentation regression source submitting conflicting same-timestamp funding observations and asserting account cash, payment rows, and cursor remain unchanged.
- Static review only. Instrumentation/unit tests and Gradle/build remain NOT RUN under the Phase 2 freeze.


## M4 portfolio-summary position validation

- Static review found that `PaperSummaryCalculator` rejected non-finite quantity/entry values but still accepted malformed persisted positions such as zero quantity, non-positive entry, leverage outside the supported 1x–200x range, negative isolated margin, non-finite accumulated funding, or a blank symbol. Such rows could produce a plausible-looking but invalid equity/exposure summary instead of failing closed.
- The summary calculator now validates the complete persisted position shape before calculating unrealized PnL or gross exposure.
- Added JVM regression test source for a valid position and malformed persisted-position cases.
- Static review only. Unit/instrumentation tests and Gradle/build remain NOT RUN under the Phase 2 freeze.


## M4 summary and position-cycle reconciliation review

- Reviewed the account summary read transaction and its inputs: trade gross realized PnL/fees, funding-payment total, external cash adjustments, mark-to-market positions, ordered equity snapshots, and completed audited cycle statistics.
- Cross-checked the accounting paths for normal fills, partial reductions, reversals, stop-loss exits, liquidation, funding allocation, and cash adjustments against the position-cycle invariant `net_pnl = gross_realized_pnl - fees + funding_pnl`. Existing instrumentation sources cover the principal lifecycle combinations and cash/equity reconciliation.
- Added a JVM regression source confirming short-position unrealized PnL uses signed quantity while gross exposure remains absolute.
- No further confirmed accounting defect was found in the reviewed paths. This is a static review, not runtime verification. Unit/instrumentation tests and Gradle/build remain NOT RUN under the Phase 2 freeze.

## M7 account and open-position display semantics review

- Parent/candidate reviewed: `f37aac4224a9538c4e27d183028ddd723ab7859e`.
- Updated `app/src/main/java/com/moxquant/app/MainActivity.kt`:
  - The account-level realized-PnL metric is explicitly labeled as after fees and excluding funding. The underlying `PaperSummary.realizedPnl` remains `SUM(trade.realized_pnl) - SUM(trade.fee)`; funding remains a separate account metric and is already included in cash/equity.
  - Per-fill history is labeled as trade PnL after its fee, avoiding the implication that position-cycle funding has been allocated to each individual fill.
  - Open-position cards now show each symbol's mark price and signed mark-to-market unrealized PnL using only cached mark tickers that still pass the existing freshness limit at render time. If no fresh mark is available, the UI explicitly says mark/uPnL is unavailable rather than showing stale or fabricated values.
- Static review only: data flow and arithmetic inspected; no accounting formula or persistence schema changed.
- Test source: no new test required for these presentation-only label/data-binding changes; existing `PaperSummaryCalculatorTest` and `PaperSummaryTest` cover signed short-position mark-to-market arithmetic.
- Targeted tests: NOT RUN (Phase 2 freeze).
- Regression tests: NOT RUN.
- Gradle/build/lint/CI/APK/device verification: NOT RUN.

- Follow-up static diff check corrected the refresh snapshot to retain the validated `MarketTicker` objects (including `updatedAt`) while deriving the summary calculator's price-only map separately. This preserves freshness checks in the per-position UI.

## M7 paper-trade history surface

- Updated `app/src/main/java/com/moxquant/app/MainActivity.kt` so the Performance/History page includes the latest 100 local paper fills already loaded by the account refresh path.
- Each row displays symbol/side, timestamp, execution price and quantity, fee, signal, and realized PnL after that fill's fee. The section explicitly explains that funding is attributed at the full position-cycle/account level and is not allocated to individual fills.
- This is a real ledger-backed history view; it does not fabricate records or change persistence/accounting.
- Static review only. UI runtime, scroll/performance, and data-refresh behavior have not been executed.
- Tests/build/lint/CI/APK/device verification: NOT RUN (Phase 2 freeze).

- M7 settings-page static review: clarified the hard-coded ROG Phone 7 / Snapdragon 8 Gen 2 entry as the target device rather than implying the app dynamically detected the handset. Language, history-range persistence and sync controls are wired to app state/preferences/repository actions; runtime persistence remains unverified.

## Phase 2 near-end readiness snapshot — 2026-12-12

Candidate inspected: `9a1c848eb915184ad042103e73571e7ce3c72c26`. This remains a detached static-review chain; it does not open Phase 3 or move any branch reference.

| Module | Current readiness | Evidence / remaining blocker |
|---|---|---|
| M1 Market data | STATIC REVIEW COMPLETE — runtime pending | REST/WS exchange timestamps, callback generation, pagination, trade/Mark Price synchronization, cache validation, funding/OI/news inputs and monotonic ticker persistence reviewed. Test inventory frozen; tests NOT RUN. |
| M2 Model | STATIC REVIEW COMPLETE — runtime pending | Chronological optimizer/calibration/validation/holdout separation, artifact schema/finite-value validation, causal feature joins, paired-history gaps, forecast/backtest execution timing and approval-holdout cutoff reviewed. Test inventory frozen; tests NOT RUN. |
| M3 Risk | STATIC REVIEW COMPLETE — runtime pending | Caller-to-ledger order sizing, fee/margin checks, leverage/exposure caps, liquidation and fee arithmetic reviewed. Test inventory frozen; tests NOT RUN. |
| M4 Ledger | STATIC REVIEW COMPLETE — runtime pending | Cash/fee/funding reconciliation, position-cycle lifecycle, funding cursor/event chronology, forced exits, summary/snapshot calculations and v1–v12 migration chain reviewed. Test inventory frozen; tests NOT RUN. |
| M5 Replay | STATIC REVIEW COMPLETE — runtime pending | Synchronized history coverage, funding-event chronology, bounded batches, atomic ledger/checkpoint commits, idempotency and account-generation guards reviewed. Existing rollback/retry tests mapped; inventory frozen; tests NOT RUN. |
| M6 Lifecycle | STATIC REVIEW COMPLETE — runtime pending | Startup/page catch-up serialization, periodic vs replay-only ownership, network constraints, cancellation propagation, generation guards and disabled-account failure retries reviewed. Worker runtime remains pending; test inventory frozen. |
| M7 UI | STATIC REVIEW COMPLETE — UI runtime pending | Six navigation destinations and primary callbacks, forms, busy guards, settings persistence, account/ledger refresh and loading/error/empty states reviewed. The Compose UI test JUnit4 dependency is present, but no Compose UI test source class exists; manual device acceptance remains pending. |
| M8 Build/release | STATIC PREPARATION COMPLETE — build pending | Gradle 8.9 / AGP 8.7.3 / Kotlin 2.0.21 / KSP 2.0.21-1.0.28 / JDK 17 statically aligned; debug APK path selected for device testing. Release signing config absent; release artifact remains blocked pending secure signing setup. No build/test executed. |

Phase 3 is **NOT READY**. M1/M2 static review is now closed with frozen test inventories; their runtime evidence remains pending. Phase 2 static preparation is complete across M1–M8. Phase 3 remains NOT READY until the user explicitly opens it and QA freezes the candidate tree. Runtime evidence for M1–M7, WorkManager/UI/device acceptance, final APK generation/inspection, and independent QA sign-off remain pending. Initial phone testing will use the standard debug-signed APK; a formal release APK requires a separate secure signing setup. All test sources remain NOT RUN; all Gradle/build/lint/CI/APK/emulator/device checks remain NOT RUN under the active freeze. Explicit phase transition is required before execution.

## M6 cancellation propagation fix

- Static worker review found that MarketSyncWorker and PaperTradingWorker explicitly rethrow coroutine CancellationException, but NewsSyncWorker caught every Exception and converted cancellation into retry/failure.
- Updated NewsSyncWorker to rethrow CancellationException before handling ordinary fetch/storage errors. This lets WorkManager cancellation and stop signals propagate instead of being swallowed by the worker's generic retry branch.
- No accounting or persistence contract changed.
- No dedicated Worker test harness is currently present in the declared test dependencies; add focused worker cancellation coverage when the Phase 3 test environment is enabled rather than adding an unexecutable test with invented infrastructure.
- Static review only. Worker execution and all tests/build remain NOT RUN under the Phase 2 freeze.

## M5 funding cursor and replay-order static audit

- Reviewed `PaperTradingStore.applyFunding()` from its shared live/replay entry boundary through payment, position, position-cycle and cursor writes.
- Confirmed duplicate timestamps within one submitted batch are rejected before the transaction; an already-booked (symbol, funding_time) row is idempotently skipped; a cursor that has passed an event without its corresponding payment audit row fails closed rather than silently dropping the event.
- Confirmed funding settlement resolves the historical position snapshot strictly before the event's persisted ordering phase, rejects ambiguous same-time position/funding phases, rejects backfilling an open-position funding event across a later position mutation, and compares the current position with the trusted latest snapshot before mutating it.
- Payment row, account cash, position accumulated funding, position-cycle funding PnL, position-event snapshot and funding cursor are committed in the same SQLite transaction. Derived cash, accumulated funding and batch totals are checked for finite results; a later cycle/event/cursor failure rolls the enclosing transaction back.
- Reviewed planner coverage and replay ordering: funding history requires a prior coverage anchor and bounded gaps; events are attached to the first frame that covers their exchange timestamp; equal-time cross-symbol events use a stable symbol tie-break; funding inside an OHLC candle is rejected for positions carried into that frame because its order relative to an intrabar exit is unknowable. Replay event phases remain explicit: open funding (10), opening-gap risk (20), intrabar close risk (10), close funding (20), post-funding liquidation (30), and AI close execution (40).
- Reviewed live settlement's outer transaction and account-generation guard, and the synchronized replay batch's expected-checkpoint/status compare-and-set plus same-transaction checkpoint advance. No confirmed cursor skip, duplicate booking, or checkpoint-ahead defect was found in the inspected paths.
- Conservative behavior is intentional: an ambiguous funding/position chronology blocks settlement instead of guessing. Remaining work includes full source audit of every caller and targeted runtime/failure-injection verification.
- Static review only. All tests, Gradle tasks, worker execution, builds and device checks remain NOT RUN under the Phase 2 freeze.

## M3/M4 live position-event chronology guard

- Static concurrency review found that foreground and WorkManager callers can capture market timestamps before contending for the same SQLite ledger transaction. A delayed caller could therefore append a liquidation, stop, open, close or other position mutation with an older event timestamp after a newer position event had already committed. The existing cycle check only prevented events predating cycle opening; it did not enforce the latest event watermark.
- `recordPositionEvent()` now enforces strictly increasing lexicographic `(event_time,event_order)` for position mutations. A same-time event is accepted only when its explicit phase is later than the last persisted phase. This preserves replay's documented event phases and rejects stale live settlement rather than rewriting event chronology.
- Flat funding observations remain exempt because the funding ledger deliberately supports safe historical backfill before a later OPEN; open-position funding backfill is separately rejected when a later position mutation exists.
- Added instrumentation regression source `stalePositionMutationCannotAppendBehindLatestPositionEvent`: opens a position, attempts a later-committing but older-timestamp EXIT, and asserts the transaction rolls back without changing position, cash or trade history.
- Static diff review only. Instrumentation/unit tests, Gradle and build remain NOT RUN under the Phase 2 freeze.

## M3/M4 forced-exit and fee-ledger call-chain audit

- Reviewed live `settleMarketCycle()`, replay `settleReplayFrame()`, `liquidateBreachedPositions()`, `closeStopLossPositions()`, and the shared `PaperRiskRules` calculations.
- Confirmed the live path applies funding before Mark Price liquidation and stop-loss checks in one outer transaction; missing position marks, invalid arithmetic, cycle/event write failures or snapshot failures roll back funding, forced exits, cash and snapshot together.
- Confirmed replay selects maintenance tiers conservatively from intrabar high notional, evaluates liquidation before stop-loss when OHLC cannot establish path order, applies close-time funding after intrabar exits, and rechecks liquidation after a funding debit at the event's historical mark.
- Confirmed stop-loss fills book gross realized PnL and closing fee separately; liquidation settlement caps net loss at the remaining isolated wallet and reconciles the capped net amount through gross realized PnL plus the charged-fee field. Position-cycle updates use the same gross/fee split and include previously booked funding in the cycle.
- Confirmed forced-exit event writes now pass through the latest per-symbol event-time/order guard added in commit `cddd2ec032a4fdc42e24b7cbf65dc76dda119edc`; an out-of-order settlement rolls back the enclosing transaction instead of rewriting history.
- No additional deterministic defect was confirmed in the inspected forced-exit path. This is static source review only; the risk-rule unit tests and ledger instrumentation tests remain NOT RUN.
- Remaining audit work: review exact exchange maintenance-tier source/refresh semantics and verify every UI/manual/worker caller passes the intended spread, tier and freshness data; runtime reconciliation remains part of the frozen Phase 3 verification.


## M1/M3 live spread-data fail-closed and replay-cost consistency

- Cross-checked MarketApi.fetchTicker(), manual execution, PaperTradingWorker, executeForecast(), live settleMarketCycle(), stop-loss and liquidation fill paths, plus offline replay.
- Found a confirmed cost-understatement path: fetchTicker() can represent an empty order book as spreadBps=null, while manual execution previously converted that absence to 0.0; executeForecast() also defaulted to zero spread. Forced stop/liquidation paths similarly treated missing spread as zero. This could produce unpriced fills and let an entry pass its expected-net-return gate with an understated execution cost.
- Added PaperRiskRules.requireObservedSpreadBps() and changed live executeForecast() to accept a nullable spread. A missing spread now fails the directional cost gate (HOLD); if any actual fill is nevertheless requested, the ledger boundary throws before writing the fill. Manual execution no longer substitutes zero. Stop-loss/liquidation fills require an observed spread and fail the enclosing transaction if it is missing, rather than fabricating a zero-cost close.
- Historical replay has no historical bid/ask quote series. It now explicitly supplies the same 4 bps round-trip spread proxy already disclosed in the backtest assumptions to both AI fills and forced exits. This is an assumption, not exchange-observed historical spread.
- Added unit-test source liveExecutionSpreadMustBeObservedRatherThanDefaultedToZero for valid zero/positive observed spreads and null/invalid rejection; added instrumentation source directionalExecutionWithoutObservedSpreadDoesNotOpenPosition. Existing executeForecast instrumentation fixtures and direct forced-close/replay fixtures now explicitly pass 0.0 when they intentionally model a zero-spread synthetic quote, preserving their previous scenario semantics.
- Maintenance-margin tier audit: the risk engine accepts contract-specific tiers, but this repository has no tier fetch/cache/refresh implementation and all default callers pass an empty list, falling back to the documented 0.5% base maintenance rate. The reviewed UI does not expose a claim that live exchange brackets are connected. Keep this limitation explicit; do not invent BTC/ETH bracket values. A future real tier integration needs an authenticated/signed exchange endpoint and secure credential handling, or a separately maintained, versioned offline contract table.
- Static source/diff review only. The new and existing tests, Gradle tasks, builds, emulator/device runs and CI remain NOT RUN under the Phase 2 freeze.


## M1 Mark Price source-timestamp freshness correction

- MarketApi.fetchTicker() previously stamped the combined MarketTicker with local System.currentTimeMillis() only after sequential 24h ticker, premiumIndex, open-interest and order-book requests. This could make the earlier Mark Price response appear newer than its exchange observation time and weaken the freshness gate.
- The fetcher now requires the premiumIndex response's exchange-provided time field and stores that exact timestamp as MarketTicker.updatedAt. Missing timestamps fail closed. The same timestamp is conservatively used for the combined ticker freshness, so a delayed order-book request cannot refresh an older Mark Price.
- Binance USDⓈ-M documentation lists time in the premiumIndex Mark Price response. No network or runtime test was performed; static source review only. All tests/build remain NOT RUN under the Phase 2 freeze.


## M1 WebSocket Mark Price event-time freshness correction

- The markPrice@1s stream parser previously discarded Binance event time E, and MainActivity stamped each received mark with local callback-receive time. A delayed message could therefore appear newer than its exchange event and pass the local freshness window.
- MarketStreamUpdate now carries markUpdatedAt derived from the exchange event-time field. MainActivity refreshes and persists Mark Price freshness only when both a valid mark and a positive exchange event timestamp are present; missing timestamps may update the transient value but cannot refresh its freshness watermark.
- Added unit-test source markPriceFreshnessUsesExchangeEventTimeAndRejectsMissingTimestamp for valid, missing and invalid mark/time combinations. Static review only; tests/build remain NOT RUN under the Phase 2 freeze.


## M6 PaperTradingWorker cancellation propagation during per-symbol market refresh

- Static cross-worker review found `PaperTradingWorker` wrapped each ticker fetch/save in `runCatching`. Kotlin's `runCatching` catches `CancellationException` as well as ordinary failures, so a WorkManager cancellation could be swallowed and the worker could continue using a cached quote for subsequent settlement.
- Replaced the broad `runCatching` with explicit exception handling: `CancellationException` is rethrown immediately; ordinary network/cache-save exceptions remain eligible for the existing fresh-cache fallback. The outer worker cancellation handler remains responsible for recording interruption and rethrowing.
- `MarketSyncWorker` and `NewsSyncWorker` were also inspected; both already rethrow cancellation at their local/outer catch boundaries. No new worker test harness was added because the current project does not include one; a dedicated worker cancellation test remains a Phase 3 test-preparation item.
- Static source review only. Worker execution, unit/instrumentation tests, Gradle/build and emulator/device verification remain NOT RUN under the Phase 2 freeze.


## M1 Prevent stale order-book spread from inheriting WebSocket Mark Price freshness

- Follow-up audit found that MainActivity persisted a combined MarketTicker after each throttled WebSocket Mark Price update. Although `updatedAt` now correctly used exchange event time, the ticker's `spreadBps` still came from the earlier REST depth snapshot. This could make an old order-book spread appear as fresh as the new Mark Price to PaperTradingWorker and manual execution.
- Added `spreadAfterMarkPriceStreamUpdate()`: when a valid Mark Price stream event advances the freshness watermark, the cached spread is invalidated to null because the stream event carries no bid/ask book. The next successful REST ticker/depth refresh repopulates it. A stream event with missing/invalid event time does not clear or refresh the persisted quote state.
- Added unit-test source `markPriceStreamInvalidatesPreviouslyCachedOrderBookSpread` for valid event invalidation and invalid-event preservation. Static review only; tests/build remain NOT RUN under the Phase 2 freeze.


## M1 Monotonic WebSocket Mark Price event application

- Extended the WebSocket freshness review to delayed/out-of-order stream events. Previously a valid but older event could replace the currently cached mark and move `updatedAt` backwards after a newer REST/stream quote had already been applied.
- Added `isNewerMarkPriceUpdate()`. MainActivity now applies mark/index/funding values and invalidates the cached spread only when the exchange event timestamp is valid and not older than the current Mark Price watermark. Events without valid timestamps or with older timestamps cannot replace the mark, clear the current spread, or alter freshness.
- Added unit-test source `delayedMarkPriceEventCannotRegressFreshnessOrReplaceNewerMark` for equal/newer, delayed and missing-time cases. Static review only; tests/build remain NOT RUN under the Phase 2 freeze.


## M3 Preview/execution consistency — opening fee versus isolated margin

- Cross-checked `PaperRiskRules.estimate()` against the execution boundary in `PaperRiskRules.adjustPosition()` and `PaperTradingStore.executeForecast()`.
- Found a deterministic preview inconsistency: the estimate validated that notional and nominal margin were finite and that nominal margin fit account equity, but did not reject an opening fee that consumed all (or more than all) of the isolated margin. At 200x leverage, a 0.5% opening fee exactly consumes the 0.5% initial margin; the configured 10% stress fee exceeds it. The actual execution path rejects the resulting non-positive isolated wallet, while the estimate could still return a liquidation-price estimate and appear executable.
- Added a fail-closed `openFee < margin` check to `PaperRiskRules.estimate()` and regression test source `estimateRejectsOpeningFeeThatConsumesIsolatedMargin`. This aligns preview eligibility with the existing execution rejection; it does not change successful lower-fee executions.
- Static source/diff review only. The new unit test and all other tests/builds remain NOT RUN under the Phase 2 freeze.


## M2/M3 Live and replay forecast approval/entry-price alignment

- Compared `MobileQuantModel.predict()`, model training approval, the backtest entry gate, `MainActivity` manual execution, and `OfflineReplayCoordinator` automatic replay.
- Clarification from the deeper training-path audit: `edgeApproved` is already computed as `directionEdgeApproved && returnForecastApproved`, so current newly trained model artifacts indirectly required both approvals in live prediction. The additional explicit `returnForecastApproved` guard is defense-in-depth and makes the return-head requirement visible at the prediction boundary; it is not evidence that current model artifacts could bypass return approval. Gate reasons use `MODEL_EDGE_NOT_APPROVED` because `edgeApproved` represents the combined model approval, not direction-only approval.
- Confirmed a real execution-parity defect: the model's expected return is measured from the forecast source candle close, while live manual execution and historical replay execute from a later current/next-candle price. The backtest already rebased the predicted target price onto its entry reference, but manual and replay execution passed the unadjusted source-close return to the fee/spread cost gate. Both paths now call `rebaseExpectedReturnForEntry(sourcePrice, expectedReturn, actualEntryReference)` before ledger execution, so the cost gate evaluates the same target price against the actual entry reference. Invalid rebases become non-finite and are rejected by the ledger input guard.
- Added unit-test source `liveForecastRequiresBothDirectionAndReturnHeadsToBeApproved`; existing `expectedReturnIsRebasedFromSignalCloseToNextBarEntryPrice` covers rising/falling entry references and invalid entry values.
- Static call-site and diff review only. Tests, Gradle, build, emulator/device and CI remain NOT RUN under the Phase 2 freeze.


## M1/M2 Live trade-price versus Mark Price separation

- Follow-up inspection of `MarketTicker` and `MarketApi.fetchTicker()` found that manual AI execution passed `currentTicker.markPrice` as its trade execution reference, even though the same response contains the exchange's `lastPrice`. The ledger then applied the observed bid/ask spread to Mark Price, while the risk/accounting path separately received Mark Price through `markPrices`.
- Changed the manual execution reference and expected-return rebasing reference to `currentTicker.lastPrice`. Mark Price remains the independent valuation/liquidation input in `currentMarks`. This matches the replay/backtest separation: trade-price candles determine simulated fills; Mark Price determines unrealized equity and liquidation.
- Static field/call-site review only. Existing rebase unit tests cover the pure price-reference calculation; all tests/build/runtime remain NOT RUN under the Phase 2 freeze.


## M2 Prevent backtest and inference reuse of a model inside its own training-label window

- A follow-up audit found that model artifacts stored asset, interval and horizon but not the chronological end of the labels consumed by the optimizer. `backtest()` checked only asset/interval/horizon before scoring the supplied dataset's final holdout slice. If a caller supplied an older or differently windowed history, a model trained on later candles could be evaluated against earlier candles, creating direct temporal look-ahead despite the normal UI usually passing the same local history snapshot.
- Added separate model-fit and approval-evaluation cutoffs to model metadata (schema version 14). The fit cutoff is the latest target-candle close consumed by optimizer training, Platt calibration or validation residual calibration; backtest holdout signals must be strictly later. A second cutoff records the latest label inspected by the final approval holdout; live inference is permitted only at or after that point. Old artifacts are rejected and must be retrained rather than assigned guessed timestamps.
- Added unit-test source `predictionsAndBacktestsMustRespectFitAndApprovalTimeBoundaries` for earlier/equal/later timestamps and missing cutoffs. The model-training test checks both persisted timestamps.
- Methodology caveat: the final approval holdout is used to decide whether the model is approved, so performance reported on that same slice is conditional on passing the gate rather than a pristine, independent estimate. A future walk-forward evaluation should reserve a later, never-gated slice for final performance reporting.
- Static source/diff review only. Tests, Gradle, build, emulator/device and CI remain NOT RUN under the Phase 2 freeze.


## M2 Consistent funding-observation validation before training features

- Compared the training and backtest input boundaries. Backtest already rejected invalid funding timestamps/rates/mark prices and conflicting observations at one funding timestamp, while training passed the same rows directly to `MobileContextBuilder`, which sorts them and would select one conflicting same-time row according to input order.
- Added one shared validation predicate used by both training and backtest. Exact duplicate rows from overlapping pages remain harmless; invalid/non-finite values and conflicting rate/mark pairs at the same event time now fail closed before model features or replay are calculated.
- Added unit-test source `trainingAndBacktestRejectConflictingFundingEventsButAllowExactDuplicates` for exact duplicates, conflicting rates, invalid timestamps and non-finite Mark Price.
- Static source/diff review only. Tests, Gradle, build, emulator/device and CI remain NOT RUN under the Phase 2 freeze.


## M2 Reset recursive indicators across historical candle gaps

- Static review found that sample admission correctly required each selected feature/label window to be contiguous, but the EMA12/26/50 and MACD signal arrays were calculated recursively across the entire history without resetting at gaps. A missing interval outside a selected row's 50-candle lookback could therefore carry stale pre-gap price state into an otherwise-valid post-gap feature or trend gate.
- Updated model feature preparation and historical market-context snapshots to restart EMA state at every non-contiguous candle boundary. Contiguous histories retain the same EMA recurrence; post-gap windows no longer inherit stale pre-gap values.
- Added unit-test source `recursiveMarketContextIndicatorsResetAfterCandleHistoryGap`, comparing identical post-gap price histories preceded by different price regimes.
- Static source/diff review only. Tests, Gradle, build, emulator/device and CI remain NOT RUN under the Phase 2 freeze.


## M2 Model fit and approval time boundaries

- Refined the temporal guard after tracing every label-consuming stage: optimizer rows, Platt calibration rows, validation residual calibration and the final approval holdout.
- Backtest evaluation begins strictly after the latest label used by optimizer/calibration/validation. Live inference is only allowed at or after the latest label inspected by the approval holdout, preventing historical predictions from being presented as forward-looking when the model's approval decision already consumed later outcomes.
- The holdout remains an approval gate; its reported backtest performance is conditional on passing that gate. This is explicitly recorded as a model-selection limitation, not described as an untouched independent test.
- Follow-up static review confirmed both persisted cutoffs index the same sorted/deduplicated `ordered` candle list used to build sample indices; this avoids timestamp misassociation when the caller supplies unsorted input. Static source/diff review only. All tests/build/runtime remain NOT RUN under the Phase 2 freeze.


- Follow-up input-boundary check applies the same funding-observation validation to live prediction as well as training and backtesting, so conflicting same-time funding rows cannot enter inference features through an alternate caller.


## M5/M6 Bounded offline replay must not be followed by live settlement

- Static call-chain review found a critical edge case in the existing 5,000-frame per-invocation replay cap. When an outage exceeded that cap, `catchUp()` committed the first bounded segment and returned a normal result with no `skippedReason`, even though additional fully closed candles remained. `PaperTradingWorker` then continued into current Mark Price settlement at wall-clock time, potentially writing newer position events ahead of the unprocessed historical interval. The next replay would encounter stale event chronology and could no longer safely reconstruct the missing interval.
- Added an explicit `hasMoreClosedFrames` result flag derived from the committed replay watermark and latest closed candle. The worker now retries without live settlement while more historical frames remain. Foreground startup displays a continuation state, and risk-setting changes, automation enablement and manual trades are blocked until the replay reaches the latest closed candle. The user can still disable automation.
- Added pure planner test source `boundedReplayReportsRemainingClosedCandlesUntilLatestIsReached` for pending/equal/already-caught-up boundaries.

## M1 Mark Price historical candle shape validation

- The Mark Price history endpoint previously checked OHLC positivity/ordering but did not enforce interval-aligned open time, exact close-time duration, or lower-bound membership in the requested interval before standalone cache persistence. The synchronized replay planner later checked interval duration, but the general Mark Price history cache path did not.
- Centralized complete Mark Price candle validation in `OfflineReplayPlanner.isValidMarkPriceCandle()`; the API now rejects misaligned, truncated, malformed or out-of-range rows before returning them.
- Added pure test source `markPriceCandlesRequireAlignedCompleteIntervalsAndValidOhlc`.
- Static source/diff review only. All tests, Gradle tasks, builds, emulator/device runs and CI remain NOT RUN under the Phase 2 freeze.


## M1 Historical pagination must fail closed instead of silently returning a partial series

- Follow-up review found three historical pagination loops (incremental funding, open interest, and general historical klines) that broke out and returned whatever had been collected when the final row failed to advance the request cursor. This could make an incomplete history look like a successful sync and feed a truncated context into downstream analytics.
- Added a shared strict cursor-advance guard and switched those loops to checked timestamp arithmetic. A non-advancing or regressing page now raises a data error instead of returning a partial result. Existing replay-specific funding/trade/Mark Price pagination already failed closed on this condition.
- Added unit-test source `historicalPaginationMustAdvanceOrFailClosed` for forward, equal and regressing cursors.
- Static source/diff review only. All tests, Gradle tasks, builds, emulator/device runs and CI remain NOT RUN under the Phase 2 freeze.

## M1 Funding and open-interest history page bounds/order validation

- Continued the exchange-history audit after adding strict cursor advancement. The incremental funding endpoint previously accepted timestamps earlier than its current cursor or at/after the local end boundary; its final row alone determined the next cursor, so a malformed/out-of-order page could advance past unseen observations. The exact replay funding endpoint checked range membership but did not reject page-local timestamp regression before choosing the next cursor.
- The open-interest history endpoint likewise validated numeric values but not symbol/period parameters, request-window membership, or strict page ordering. Its existing deduplication helper sorted the final aggregate, which could conceal an out-of-order page before cursor advancement.
- Added shared page validators that preserve page order and require every funding/OI timestamp to lie in the current half-open cursor window. Both funding paths and the OI path now validate a complete page before appending it or advancing the cursor, and use checked timestamp arithmetic. OI requests now validate the symbol and supported period set before network access.
- Added unit-test source for funding and OI pages covering valid windows, lower/upper-bound violations, reversed order and duplicate timestamps.
- Static source/diff review only. All tests, Gradle tasks, builds, emulator/device runs and CI remain NOT RUN under the Phase 2 freeze.

## M5/M6 Offline replay continuation when automatic trading is disabled

- Static lifecycle review found that the periodic paper worker returned immediately when `autoEnabled=false`, while foreground startup/page entry only performed one bounded replay invocation. If manual positions remained open and the outage exceeded the 5,000-frame invocation cap, remaining history had no reliable automatic continuation path unless the user re-entered the page.
- The paper worker now runs historical replay for disabled accounts too. In that mode it does not load an AI model, perform live mark settlement, or record automation-success/failure status; it retries only while history is blocked or more closed frames remain, and exits successfully once replay is complete.
- Foreground replay now schedules unique, network-constrained one-time continuation work for disabled accounts when a batch remains or history is blocked. WorkManager's unique KEEP policy prevents duplicate continuation chains; each retry resumes from the committed replay checkpoint. The existing periodic worker remains responsible for automatic-enabled accounts.
- Added a pure planner helper and unit-test source covering continuation decisions for remaining frames, blocked history, and completion.
- Static source/diff review only. All tests, Gradle tasks, builds, emulator/device runs and CI remain NOT RUN under the Phase 2 freeze.

- Follow-up static review of the worker transition identified two edge cases and corrected them: a manual-position continuation must hand off cleanly if automatic trading is enabled while it is running, and the monitored ticker list must not include a nullable symbol when the worker began in manual-only mode. Failure status is now written only when automation remains enabled. These are source-level corrections, not runtime verification.
- Final handoff hardening: the foreground-scheduled one-time request carries an explicit `replay_only` input flag. It never performs live mark settlement or automation-status writes, even if automation is enabled while the request is queued; the periodic automation worker remains the sole owner of live settlement. This prevents duplicate foreground/periodic jobs from both attempting live risk settlement.


## M1 Persistence-boundary validation for market cache writes

- Follow-up call-chain review confirmed the REST parsers and repository download paths validate their respective rows, but `LocalMarketStore` itself accepted raw rows from any caller. The ordinary cache write methods did not independently enforce candle shape/duplicate rules, funding uniqueness/ranges, OI validity, or ticker numeric/freshness invariants. This left the persistence boundary weaker than the downstream model/replay validators.
- Added shared pure `MarketCacheValidation` guards and applied them to ordinary and replay trade/Mark Price candle writes, ticker snapshots, funding writes (including replay batch writes), and OI writes. Exact duplicate OI observations are normalized consistently; conflicting duplicates and malformed observations fail closed before Room writes. Replay trade/mark pairs are checked independently before their timestamp alignment check.
- Added unit-test source `MarketCacheValidationTest` covering malformed OHLC, conflicting candle timestamps, invalid intervals, duplicate/invalid funding, OI overlap/conflict/period, and invalid ticker values.
- Static source review and diff inspection only. The new tests and all other tests, Gradle tasks, builds, emulator/device runs and CI remain NOT RUN under the Phase 2 freeze.


## M2 Cross-asset recursive EMA reset after historical gaps

- Continued the recursive-indicator audit beyond the primary asset. The paired-asset 20-period EMA was calculated once across the entire sorted history, while feature admission checked only that the latest 21-candle window was contiguous. A gap before that window therefore left stale pre-gap EMA state inside an otherwise-valid post-gap feature.
- Changed the paired-asset EMA to restart from the first close after every interval discontinuity, matching the gap-reset semantics already used by the primary model indicators. Current public train/backtest/predict entry points also require contiguous paired history, so this closes the lower-level context-builder boundary for direct/future callers rather than claiming an observed live prediction leak. The latest-window continuity requirement remains unchanged.
- Added regression test source `crossAssetEmaRestartsAfterEarlierHistoryGap`, which holds the post-gap series constant while changing the pre-gap price regime and requires the final EMA-distance feature to remain identical.
- Static source/diff review only. The new test and all other tests, Gradle tasks, builds, emulator/device runs and CI remain NOT RUN under the Phase 2 freeze.


## M2 Deduplicate exact overlapping funding observations before feature construction

- Static tracing found that model validation intentionally allowed exact same-timestamp funding duplicates from overlapping data sources, but `MobileContextBuilder` sorted and consumed the raw rows without collapsing them. The latest funding value was unchanged, but duplicates were counted repeatedly in the rolling funding Z-score mean/variance and therefore reweighted a model feature.
- Added `OfflineReplayPlanner.normalizeFundingObservations()`: exact duplicate model-context rows collapse, conflicting same-time rows and invalid/non-finite feature inputs fail closed. Replay ledger ingestion retains its stricter duplicate rejection because duplicate settlement events are not harmless. Model funding validation and context construction now share the normalization rule.
- Added unit-test sources `modelFundingNormalizationCollapsesExactOverlapAndRejectsConflicts` and `exactDuplicateFundingRowsDoNotReweightModelContextFeatures`.
- Static source/diff review only. The new tests and all other tests, Gradle tasks, builds, emulator/device runs and CI remain NOT RUN under the Phase 2 freeze.


## M1/M2 Validate and deduplicate news observations at cache and feature boundaries

- Static review found that RSS ingestion deduplicated IDs within one fetch result, but the Room write boundary and `MobileContextBuilder` accepted arbitrary news rows. Repeated IDs supplied by overlapping callers could inflate news-count features; non-finite/out-of-range sentiment, invalid publication timestamps, unsafe URLs or unsupported asset tags could also enter persisted/model context.
- Added `OfflineReplayPlanner.normalizeNewsObservations()`: validates stable IDs, title/description bounds, HTTPS article URLs, positive publication time, finite sentiment in [-1, 1], and BTC/ETH asset tags; exact duplicate IDs collapse while conflicting same-ID rows fail closed. Applied it before Room writes and before model feature aggregation.
- Added unit-test sources `modelNewsNormalizationCollapsesExactOverlapAndRejectsConflicts` and `duplicateNewsIdsDoNotReweightModelContextFeatures`.
- Static source/diff review only. The new tests and all other tests, Gradle tasks, builds, emulator/device runs and CI remain NOT RUN under the Phase 2 freeze.

## M3 follow-up — isolated-margin adjustment boundary and fee overflow (2026-12-12)

Static review traced `PaperRiskRules.adjustPosition()` into `PaperTradingStore.executeForecast()`. The store already rejected a surviving position whose post-opening-fee isolated margin was zero, but the pure risk function itself could still return an adjustment with a zeroed wallet when the opening fee consumed the entire margin. That left a weaker reusable API contract and made direct callers depend on a downstream guard. The adjustment now rejects any risk-increasing fill whose opening fee is greater than or equal to the total pre-fee isolated margin. Closing-only adjustments are unaffected. The same review found `feeForExecution()` multiplied finite notionals by bounded rates but did not check whether the resulting fees overflowed; it now fails closed on non-finite results.

Added unit-test source: `adjustmentRejectsOpeningFeeThatConsumesAllIsolatedMargin` (new open and same-side-add boundary cases) and `executionFeeCalculationRejectsFiniteInputsThatOverflow`. Existing estimate-level fee/margin guard remains. Static diff review only; **tests NOT RUN**. Gradle/build/lint/CI/emulator/device remain **NOT RUN** under the Phase 2 freeze. This is a bounded M3 hardening change, not Phase 3 readiness.

## M3 follow-up — persisted open-position entry validation (2026-12-12)

The risk adjustment boundary previously required a finite average entry but did not require it to be positive when the current quantity represented an open position. A malformed persisted row could therefore be passed into add/reduce/reverse arithmetic with a zero or negative entry basis. `adjustPosition()` now rejects non-positive average entry for any non-flat current quantity before calculating the fill. Added unit-test source `adjustmentRejectsNonPositiveEntryForAnOpenPosition` covering both long and short malformed positions. Static review only; tests and all build/runtime checks remain NOT RUN under the Phase 2 freeze.

## Bounded verification policy and M4 funding transaction spot-check (2026-12-12)

The user explicitly requested that test count not grow without limit. The workstream plan now states that the test inventory is an acceptance map, not a per-bullet test quota. Existing tests must be reused/extended; one bounded coverage review is performed per module; test scope freezes once critical invariants map to existing/new coverage; only confirmed defects or uncovered high-risk invariants reopen it. Phase 3 starts with the smallest relevant target and expands only on failures or changed input fingerprints. QA must deliver a changed-file → test-target map rather than more test names.

M3 is now in bounded closeout: current source review covers leverage, stress fees, maintenance tiers, funding wallet, liquidation caps, finite arithmetic, open-entry validity and opening-fee margin exhaustion. The latest three detached commits add only three focused test cases. One final caller-to-ledger consistency spot-check remains before freezing M3 test scope.

M4 static spot-check: applyFunding() validates unique funding rows before writes; treats already-booked (symbol,time) events idempotently; rejects cursor-ahead-without-audit-row; selects the position snapshot strictly before the funding event phase; rejects ambiguous same-time phases and later position mutations; verifies current position against the trusted latest snapshot; and commits payment row, cash, accumulated funding, position event, cycle funding PnL and cursor within the same SQLite transaction. This is source-level evidence only, not runtime proof. The remaining M4 review is limited to the position-event/cycle helper invariants and supported-version migration map. No tests added in this review. All tests/build/runtime checks remain NOT RUN under Phase 2 freeze.

## M3 static closeout and M4 cycle-helper review (2026-12-12)

M3 caller-to-ledger spot-check is complete at source level. PaperTradingStore.executeForecast() reads risk settings after acquiring the write transaction, calls PaperRiskRules.adjustPosition(), validates the returned margin/fees/PnL, applies cash and position changes, writes the position event and position-cycle adjustment, writes the fill, then calculates and stores the final equity snapshot before committing. Portfolio exposure and required-margin caps are checked before persistence. No further M3 test additions are planned; the existing suite plus the three focused regression cases form the frozen test inventory. Runtime remains NOT RUN.

M4 helper spot-check found no confirmed defect in the reviewed paths: recordPositionEvent() rejects duplicate symbol/time/phase events and stale non-funding mutations; createPositionCycle() books the opening fee into both fees and net PnL; updateOpenPositionCycle() updates gross realized PnL, fees, funding PnL and net PnL using the same deltas and requires an active cycle; recordPositionCycleAdjustment() handles open/add/reduce/close/reverse with old-cycle closure and a new cycle on reversal. The supported onUpgrade chain was statically traced from versions 1 through 12, including the v11→v12 cycle creation/migration. This does not replace runtime migration tests. No test was added for this review. M4 remains open only for cross-checking the broader cash/snapshot reconciliation and migration fixtures; reuse the current instrumented suite.

## M4 static accounting closeout (2026-12-12)

Completed the bounded static review across account cash, trade fees/realized PnL, funding payments, isolated margin release, position-cycle attribution, liquidation/stop-loss, snapshots, cash adjustments and summary calculations. The current instrumented suite already contains end-to-end reconciliation cases for cash = initial cash + fee-adjusted realized PnL + funding PnL (plus audited cash adjustments where applicable), and cycle net PnL = gross realized PnL - fees + funding PnL; it also covers add/reduce/reverse, forced exits, funding retry/idempotency and representative v8/v11 migration boundaries. No new test was added. Migration execution remains unverified until Phase 3/4, but the v1–v12 upgrade chain was statically traced and no deterministic defect was found. M4 test scope is frozen.

Readiness snapshot correction (2026-12-12): the earlier near-end table above has been synchronized with the latest M3 and M4 static closeouts. Their source-review scopes and test inventories are frozen; runtime evidence is still pending. Phase 3 remains NOT READY because M1/M2, M5/M6, M7, M8 and QA integration mapping remain open.


## M2 backtest approval-holdout boundary correction (2026-12-12)

A bounded model-lifecycle review found that live prediction required its source candle to be at or after `holdoutEvaluatedThroughCloseTime`, but backtest admission checked only `modelFitThroughCloseTime`. Because the final holdout is used to decide whether the model is approved, a backtest beginning after optimizer/calibration fitting but before the approval holdout had fully elapsed could reuse observations that influenced the approval decision. Added one shared backtest admission helper requiring the first evaluation signal to be strictly after model fitting and at or after the final holdout evaluation close, matching the live-prediction contract. Extended the existing `predictionsAndBacktestsMustRespectFitAndApprovalTimeBoundaries` test rather than creating a duplicate test. Static source/diff review only; the test remains NOT RUN. All Gradle/build/lint/CI/emulator/device checks remain NOT RUN under the active Phase 2 freeze. M2 remains PARTIAL pending the remaining bounded artifact/forecast/backtest lifecycle review.


## M1 Prevent out-of-order REST/stream writes from regressing cached Mark Price freshness (2026-12-12)

A bounded concurrency review found that REST refreshes and WebSocket updates both persisted ticker snapshots with REPLACE semantics. If an earlier REST response finished after a newer stream update, it could overwrite the newer cache row and move the Mark Price exchange timestamp backwards. This was fail-closed for trading freshness but could incorrectly make a current cache appear stale and reduce availability. Added a Room-transactional compare-and-write that accepts a snapshot only when its exchange timestamp is not older than the stored one; validation still occurs before the transaction. Extended the existing `LocalMarketStoreInstrumentedTest` class with `olderTickerSnapshotCannotOverwriteNewerExchangeMarkTimestamp`. Static source/diff review only; instrumentation tests remain NOT RUN. M1 remains PARTIAL pending the remaining bounded WebSocket/cache and end-to-end coverage review.


## M2 Trim validated news asset tags during feature selection (2026-12-12)

The bounded feature-input review found a mismatch between validation and consumption: news normalization accepted harmless surrounding whitespace in comma-separated asset tags, but feature selection compared untrimmed tokens. A valid row tagged `BTC, ETH` was therefore omitted from ETH model context. Feature selection now trims each token before matching. The existing news deduplication/context test was extended and renamed to cover both deduplication and whitespace-tolerant asset selection; no new test method was added. Static source/diff review only; tests remain NOT RUN. M2 remains PARTIAL pending final artifact/backtest lifecycle and test-map closeout.


## M1/M2 bounded static-review closeout and test map (2026-12-12)

M1 static review is closed for Phase 2: REST Mark Price exchange-time freshness, WebSocket callback/socket identity and event-time monotonicity, stale-spread invalidation, history pagination and range validation, synchronized trade/Mark Price replay coverage, cache-boundary validation, and transactional monotonic ticker persistence were reviewed. The out-of-order REST/stream cache overwrite was corrected. No further M1 test additions are planned.

M2 static review is closed for Phase 2: chronological optimizer/calibration/validation/holdout construction and purging, model-fit and approval-holdout timestamps, model v14 feature-schema and finite-array/scalar validation, fail-closed artifact loading, causal context joins, paired-market continuity/EMA resets, funding/news deduplication, news asset-tag trimming, forecast/backtest entry-price rebasing and trade-price/Mark Price separation, and backtest approval-holdout admission were reviewed. The backtest approval boundary and whitespace-tag selection defects were corrected. No further M2 test additions are planned.

Changed-file → existing/new test-target map:
- M1 `MarketApi.kt`, `MarketRepository.kt`, `MarketStreamClient.kt`, `LocalMarketStore.kt` → `MarketStreamClientTest`, `MarketCacheValidationTest`, `OfflineReplayPlannerTest`, and `LocalMarketStoreInstrumentedTest` (including `olderTickerSnapshotCannotOverwriteNewerExchangeMarkTimestamp`).
- M2 `MobileContextBuilder.kt` → `MobileContextBuilderTest` (including the existing news-deduplication test extended for whitespace tags); `MobileQuantModel.kt` → `MobileQuantModelTest` (including the existing fit/approval-boundary test extended for backtests); shared funding/news normalization in `OfflineReplayPlanner.kt` → `OfflineReplayPlannerTest`.

These are static-review conclusions only. All mapped tests remain NOT RUN; no PASS or runtime claim is made. M1/M2 test inventories are frozen and will reopen only for a concrete Phase 3/4 failure or a newly confirmed high-risk defect.


## M6 Retry disabled-account offline replay after startup exceptions (2026-12-12)

A bounded lifecycle review found that startup/page catch-up scheduled replay-only WorkManager continuation when it returned a blocked or bounded-backlog result, but not when history/network retrieval threw before producing a result. Automatic accounts are covered by the periodic paper worker; disabled accounts with manual open positions have no periodic paper worker, so after an offline launch failure they could remain behind until the user manually revisited the page. The UI catch-up path now schedules the same network-constrained replay-only continuation after an ordinary exception when automation is disabled, rethrows coroutine cancellation without scheduling, and retains periodic-worker ownership for enabled accounts. Extended the existing `offlineReplayContinuationDecisionRetriesUntilHistoryIsComplete` test with the scheduling policy; no new test method was added. Static review only; tests and WorkManager runtime remain NOT RUN.


## M5/M6 bounded static-review closeout and test map (2026-12-12)

M5 static review is closed for Phase 2. Reviewed synchronized trade/Mark Price frames and gap rejection; funding history coverage and stable event ordering; exact event-to-frame assignment; bounded 500-frame transactions and 5,000-frame invocations; atomic ledger plus checkpoint compare-and-set; rollback on frame-handler failure; generation/watermark guards against stale workers and account resets; retry from the committed watermark; and the prohibition on live settlement while historical backlog remains. No further M5 test additions are planned.

M6 static review is closed for Phase 2. Reviewed startup and page-level catch-up serialization, network-constrained replay-only continuation, periodic-worker ownership of live settlement, disabled-account manual-position catch-up, auto-enable/disable transitions, WorkManager retry/backoff, cancellation propagation and generation-aware automation status. Corrected the missing replay-only retry scheduling after an ordinary startup/page catch-up exception for disabled accounts. Cancellation continues to propagate without scheduling a retry. No further M6 test additions are planned.

Changed-file → existing/new test-target map:
- M5 `OfflineReplayPlanner.kt` and `OfflineReplayCoordinator.kt` → `OfflineReplayPlannerTest` for timeline, coverage, bounded continuation and synchronized-frame contracts; `PaperTradingStoreInstrumentedTest` for `synchronizedReplayBatchRollsBackFrameLedgerAndCheckpointTogether`, `synchronizedReplayBatchCannotBeAppliedTwiceAfterCheckpointAdvances`, and `staleReplayGenerationCannotSettleOrBlockTheResetAccount`.
- M6 `PaperTradingWorker.kt`, `MarketSyncWorker.kt`, `NewsSyncWorker.kt`, and `MainActivity.kt` → `OfflineReplayPlannerTest.offlineReplayContinuationDecisionRetriesUntilHistoryIsComplete` (extended for replay-only scheduling policy) and `PaperTradingStoreInstrumentedTest` worker-generation/status cases. There is no dedicated WorkManager worker test harness in the current test dependencies; end-to-end scheduler/cancellation behavior remains a Phase 3/4 runtime acceptance item, not a claimed automated PASS.

All mapped tests remain NOT RUN. M5/M6 inventories are frozen and reopen only for concrete Phase 3/4 failures or a newly confirmed high-risk defect.


## M7 News asset-filter whitespace correction (2026-12-12)

Static UI review found the News page's BTC/ETH filter compared raw comma-separated asset tokens, while the cache/model validator permits surrounding whitespace. A valid `BTC, ETH` row could therefore be omitted from the ETH news list even though it was accepted by the cache and model context. NewsPage now trims tokens before matching, consistent with MobileContextBuilder. This is a focused UI correction; the Compose UI test JUnit4 dependency exists, but no Compose UI test source class currently covers this filter. Static review only; UI/runtime validation remains NOT RUN.


## M7 bounded UI static-review closeout and manual acceptance map (2026-12-12)

Static review is closed for Phase 2. All six bottom-navigation destinations map to concrete page composables. Primary controls were traced to actual state changes or operations: market symbol/interval/refresh; RSS refresh, safe article links and local translation; model horizon, local training and forecast recording; chronological backtest and history filters; paper-account creation/reset, cash adjustment, risk-setting save, auto-trading toggle, manual AI decision and refresh; language/history-range preferences and historical/derivatives sync. Busy flags disable duplicate submissions on long-running actions. Language/history range preferences persist locally; account, positions, fills, decisions, risk settings and cash adjustments reload from the local ledger. Loading/error/empty states are present across the main data workflows. The News asset filter was corrected to trim tags consistently.

Changed-file → test-target map:
- `MainActivity.kt` UI callbacks that invoke domain behavior → existing `MobileQuantModelTest`, `OfflineReplayPlannerTest`, and `PaperTradingStoreInstrumentedTest` for their respective model/replay/ledger contracts.
- Navigation, Compose state, scrolling, accessibility, translation callbacks and process-restoration have no dedicated Compose UI test source class yet, although the Compose UI test JUnit4 dependency is already present. These are explicit Phase 3/4 manual acceptance items on the target ROG Phone 7, not automated PASS claims.
- The already-added ledger-backed history, Mark Price freshness and account-summary domain behavior reuse the M4/M7 store and summary coverage; no additional M7 test cases are planned before runtime feedback.

M7 source review is complete, but UI runtime/device acceptance remains NOT RUN. Freeze the M7 test scope; reopen only for a concrete Phase 3/4 failure or high-risk interaction defect.


## M8 build and artifact preparation closeout (2026-12-12)

Static configuration review confirms Gradle wrapper 8.9, AGP 8.7.3, Kotlin Android/Compose plugins 2.0.21, KSP 2.0.21-1.0.28 and Java/Kotlin target 17. App configuration is namespace/application ID `com.moxquant.app`, minSdk 26, compile/target SDK 35, versionCode 1 and versionName 0.1.0. Debug uses application ID suffix `.debug`; release minification is enabled. No explicit release signingConfig is declared. Manifest declares only INTERNET and ACCESS_NETWORK_STATE, disables backup and cleartext traffic, and exports only the launcher activity. The current ProGuard rule keeps the complete data package; retain it until minified release behavior is actually verified.

Initial real-device acceptance will use the standard Gradle debug signing configuration, producing `app/build/outputs/apk/debug/app-debug.apk` with package `com.moxquant.app.debug`. A formal release APK is not prepared and remains blocked until a secure signing-key workflow is configured outside Git.

No Gradle wrapper, dependency resolution, tests, lint, build, APK inspection, emulator/device or CI task was executed. See `docs/PHASE3_EXECUTION_CHECKLIST.md` for the frozen execution sequence and artifact acceptance steps.
