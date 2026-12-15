# MOX Quant — Functional Module and Parallel Workstream Plan

Version: 1.0
Baseline commit: 6741daa937e34c9179ad61a9aaed555bc1e288d9
Status: Phase 3 candidate verification active; 1.0 scope is frozen under `docs/MOX_PROJECT_HANDBOOK.md` and `docs/MOX_V1_RELEASE_SCOPE.md`. No Gradle module extraction or runtime validation is implied.

## 1. Purpose and governing constraints

This plan applies the shared development governance in `docs/DEVELOPMENT_GOVERNANCE.md` and the Mox-specific 1.0 rules in `docs/MOX_PROJECT_HANDBOOK.md` to the current Android-first implementation. The handbook and release-scope document take precedence for 1.0 priorities.

Reuse the AI Italian project workflow pattern:
- decompose the product into bounded functional modules;
- give each module explicit ownership, inputs, outputs, dependencies and acceptance evidence;
- develop independent modules in parallel;
- run an independent static-review lane against each change;
- prepare targeted tests alongside feature work, rather than postponing test design;
- maintain one verification ledger and avoid rerunning unaffected checks;
- integrate only at explicit phase gates.

Current 1.0 convergence rules:
- Only P0 release blockers may enter active development. P1/P2 work is deferred; see `docs/MOX_V1_RELEASE_SCOPE.md`.
- Phase 3 has been explicitly opened. Candidate tests/builds are permitted only on immutable candidate trees and must be reported separately.
- The current diagnostics run and its results are recorded in `docs/PHASE3_EXECUTION_CHECKLIST.md`; do not treat a successful APK packaging task as a passing unit suite or a device acceptance.
- Existing module contracts remain authoritative for data integrity, risk, ledger and replay. Do not broaden test inventories absent a confirmed defect or uncovered critical invariant.
- The app remains a local virtual-trading simulator. No exchange account, API trading key, order-placement endpoint or real-money execution is permitted.

The current working baseline is a detached commit chain ending at `6741daa937e34c9179ad61a9aaed555bc1e288d9`. The active feature and main branch refs must remain unchanged during this frozen window.

## 2. Current source architecture observed at baseline

The Android project currently has one Gradle application module (`:app`). The functional workstreams below are source-level boundaries, not a claim that the project already has separate Gradle modules.

| Functional area | Current source ownership | Existing test surface |
|---|---|---|
| App shell and presentation | `MainActivity.kt` | Compose/UI tests are not yet a broad page-level acceptance suite |
| Market ingestion and live feed | `MarketApi.kt`, `MarketStreamClient.kt`, `MarketRepository.kt` | `NewsApiTest.kt`, `LocalMarketStoreInstrumentedTest.kt` |
| Local market persistence | `LocalMarketStore.kt` | `LocalMarketStoreInstrumentedTest.kt` |
| Feature/context construction | `MobileContextBuilder.kt` | `MobileContextBuilderTest.kt` |
| Forecast, training and backtest | `MobileQuantModel.kt` | `MobileQuantModelTest.kt` |
| Risk and execution rules | `PaperRiskRules.kt` | `PaperRiskRulesTest.kt` |
| Paper account, positions and cycle ledger | `PaperTradingStore.kt`, `PaperSummaryCalculator.kt` | `PaperTradingStoreInstrumentedTest.kt`, `PaperSummaryTest.kt`, `PaperTradingSettingsTest.kt` |
| Historical/offline replay | `OfflineReplayPlanner.kt`, `OfflineReplayCoordinator.kt` | `OfflineReplayPlannerTest.kt`, replay cases in `PaperTradingStoreInstrumentedTest.kt` |
| Background orchestration | `MarketSyncWorker.kt`, `NewsSyncWorker.kt`, `PaperTradingWorker.kt` | Worker lifecycle and generation cases in `PaperTradingStoreInstrumentedTest.kt` |
| Build and release | root/app Gradle files, manifest, ProGuard rules | Build/package checks deferred to Phase 3/4 |

Current high-coupling files:
- `MainActivity.kt` is approximately 2,800 lines and currently owns app composition, state refresh, navigation and several large page composables.
- `PaperTradingStore.kt` is approximately 2,700 lines and owns transactions, account state, replay settlement and position-cycle bookkeeping.
- `MobileQuantModel.kt` is approximately 1,800 lines and combines feature consumers, training, prediction and backtesting.

These are explicit integration hotspots. Do not let parallel workers independently edit the same hotspot file.

## 3. Functional module contracts

### M1 — Market data and data quality

**Scope**
- Public REST market data, WebSocket updates, ticker/candle/history retrieval.
- Candle/Mark Price/funding/OI/news validation and timestamp alignment.
- Freshness, continuity, duplicate and conflict detection.
- Repository orchestration and cache coverage reporting.

**Primary files**
- `MarketApi.kt`, `MarketStreamClient.kt`, `MarketRepository.kt`, market portions of `LocalMarketStore.kt`.
- Market/news sync workers only through coordinated interfaces.

**Contract**
- Input: public market observations and requested symbol/interval/time window.
- Output: validated, timestamped observations with explicit coverage/freshness state.
- Required failure behavior: missing, stale, malformed, contradictory or conflicting duplicate observations are rejected; only byte/value-identical duplicates may be collapsed where the domain permits it.
- Never substitute current prices for missing historical prices.

**Targeted test inventory**
- REST payload parsing and numeric edge cases.
- WebSocket reconnect, cancellation and stale-update rejection.
- Exact duplicate versus conflicting duplicate candle handling.
- Gaps, off-grid timestamps, malformed OHLC and non-finite values.
- Trade/Mark Price pairing and multi-symbol time alignment.
- Funding/OI coverage gaps and symbol coverage.
- Cache write atomicity and concurrent refresh behavior.

### M2 — Model, features and forecast

**Scope**
- Causal feature construction and cross-market context.
- Training, validation, calibration, approval gates, prediction and expected-return estimates.
- Technical snapshots and historical backtests.

**Primary files**
- `MobileContextBuilder.kt`, `MobileQuantModel.kt`.

**Contract**
- Input: closed, validated and synchronized histories with observation availability metadata.
- Output: forecast probability, expected return, direction/no-edge decision, diagnostics and backtest metrics.
- Required failure behavior: incomplete windows, stale OI, future observations, conflicting data or invalid validation evidence must not produce an approved directional signal.

**Targeted test inventory**
- No-lookahead and completed-candle boundary behavior.
- Cross-market synchronization and stale/missing OI gates.
- Train/calibration/validation/holdout chronological separation.
- Baseline approval and no-edge behavior.
- Prediction serialization/model version compatibility.
- Backtest execution timing, exact Mark Price coverage, fees, spread, funding, risk exits and compounded equity metrics.

### M3 — Risk rules and order sizing

**Scope**
- Position sizing, leverage limits, exposure limits and expected-net-return cost gate.
- Isolated margin, maintenance tiers, funding-wallet rules, stop-loss and liquidation thresholds.
- Fill-price/slippage and fee calculation.

**Primary file**
- `PaperRiskRules.kt`.

**Contract**
- Input: validated account settings, position state, market/Mark Price and requested paper action.
- Output: deterministic estimate/adjustment/settlement result or explicit rejection.
- Required failure behavior: invalid inputs, stale prices, insufficient margin or exceeded risk limits reject the risk-increasing action; risk-reducing closes remain possible when policy allows.
- This module must not persist account state or perform network requests.

**Targeted test inventory**
- Long and short symmetry.
- Leverage 1x–200x and exposure ceilings.
- Opening/closing fee and spread calculations, including the 10%/10% stress case.
- Partial close and pro-rata margin/funding allocation.
- Reverse-side close-then-open behavior.
- Maintenance-tier boundaries and conservative notional selection.
- Funding debit capped to available isolated wallet.
- Liquidation loss cap, liquidation fee and stop/liquidation priority.
- Non-finite/overflow/invalid configuration rejection.

### M4 — Paper account and audited ledger

**Scope**
- Virtual account, cash adjustments, positions, fills, decisions, fees, funding cash flows, snapshots and completed/open position cycles.
- Atomic order execution, close/reduce/reverse and account reset.
- Database schema and migrations.

**Primary files**
- `PaperTradingStore.kt`, `PaperSummaryCalculator.kt`, database entities/DAO currently colocated in `LocalMarketStore.kt` where applicable.

**Contract**
- Input: approved paper action and risk result.
- Output: committed ledger state and a corresponding user-readable execution result.
- Every multi-record operation must be atomic. Account cash, trade history, open position, position cycle and snapshots must not disagree after success or failure.
- Cycle net PnL invariant: `net_pnl = gross_realized_pnl - fees + funding_pnl`.
- Reversal closes the old cycle and opens a separate new cycle.
- Reset/generation changes must prevent stale workers from mutating the new account.

**Targeted test inventory**
- Cash and per-trade reconciliation.
- Open/add/reduce/close/reverse.
- Multiple adds plus funding plus partial reduction plus liquidation/stop-loss.
- Fee and funding attribution to the correct cycle.
- Cash adjustment audit and performance-equity neutrality.
- Transaction rollback on order/checkpoint failure.
- Duplicate event protection and stale account generation.
- DB migration from each supported prior schema version.
- Summary, win rate, drawdown and cycle totals reconcile with ledger rows.

**Ownership restriction**
- This is a high-risk, high-coupling file. One ledger owner integrates edits. Other lanes submit narrowly scoped patches or findings; they do not concurrently rewrite this file.

### M5 — Offline replay and checkpoint recovery

**Scope**
- Replay-window planning, synchronized trade/Mark Price frames, funding-event ordering and historical AI context.
- Checkpoint catch-up, batch idempotency, rollback and reset-generation safety.
- Historical stop-loss/liquidation and funding settlement.

**Primary files**
- `OfflineReplayPlanner.kt`, `OfflineReplayCoordinator.kt`, replay entry points in `PaperTradingStore.kt`.

**Contract**
- Input: persisted checkpoint and complete validated historical observations.
- Output: chronological replay batches with a committed watermark.
- No silent gap skipping. Missing or ambiguous historical data pauses replay.
- A batch's ledger mutations and checkpoint advance commit atomically.
- Retrying an already committed batch must not duplicate trades, fees, funding, snapshots or cycle adjustments.
- Same-bar stop-loss/liquidation ambiguity uses the conservative liquidation-first rule.

**Targeted test inventory**
- Exact checkpoint boundary and contiguous closed-bar windows.
- Missing/duplicate/out-of-order trade and Mark Price bars.
- Funding before/open/inside/close boundary ordering.
- Incomplete funding history and interior-candle ambiguity.
- Intrabar stop-loss/liquidation and maintenance-tier consistency.
- Batch rollback, duplicate replay, restart recovery and stale generation.
- Checkpoint never advances beyond successfully settled history.

### M6 — Workers and app lifecycle

**Scope**
- WorkManager scheduling, market/news sync, automated paper decision cycle, retry/backoff, cancellation and app restart recovery.
- Automation status and account-generation checks.

**Primary files**
- `MarketSyncWorker.kt`, `NewsSyncWorker.kt`, `PaperTradingWorker.kt`, worker orchestration in `MainActivity.kt`.

**Contract**
- Workers call the repository/model/replay/ledger contracts; they must not implement independent accounting or risk formulas.
- Network or replay failure must not be reported as a successful trade cycle.
- Retry must be idempotent and generation-aware.
- Closing the app must not be represented as continuous execution. On next launch, historical replay catches the virtual account up.

**Targeted test inventory**
- Retry/backoff and transient/permanent failure classification.
- Cancellation and interrupted-work recovery.
- Stale worker after account reset.
- Auto-trading disabled/symbol changed before execution.
- Replay catch-up before new automated risk.
- Status transitions and diagnostics.

### M7 — UI and user interaction

**Scope**
- Market, forecast/AI analysis, paper trading, positions, history, account statistics and settings.
- Chinese default and English switching; clear risk/replay explanations.
- Real interaction wiring, loading/error/empty/stale states and persisted settings.

**Primary file**
- `MainActivity.kt` (currently a large single file).

**Contract**
- Every control must invoke a real state transition or navigation action and show the result.
- UI must not fabricate market data, trade results or automation success.
- Stale/missing market and replay-blocked states must be visible and prevent misleading trade actions.
- UI formatting must not become a second source of accounting or risk calculations.

**Targeted test inventory**
- Navigation to every product area.
- Settings edit/save/reload and language switching.
- Auto-trading toggle and symbol selection.
- Open-position, trade-history and account-summary state refresh.
- Stale data, replay blocked, network error and empty-state messaging.
- Loading/disabled state prevents duplicate user submissions.
- Large-screen and ROG Phone 7 layout/interaction acceptance.

**Ownership restriction**
- UI work may proceed in parallel with domain modules, but only the UI owner edits page/state composition. Domain lanes expose agreed state and callbacks rather than editing the UI file.

### M8 — Build, packaging and release readiness

**Scope**
- Gradle configuration, dependency consistency, manifest, debug/release variants, R8/ProGuard, package metadata, signing and artifact inspection.

**Primary files**
- `settings.gradle.kts`, root `build.gradle.kts`, `app/build.gradle.kts`, `AndroidManifest.xml`, ProGuard configuration and release documentation.

**Preparation allowed during freeze**
- Static dependency and plugin-version review.
- Confirm build variants, application ID/suffix, SDK levels, Java/Kotlin target and test runner declarations.
- Review manifest permissions and exported components.
- Review R8 keep rules and Room/KSP generated-code requirements.
- Prepare exact Phase 3/4 command list and artifact checklist.
- Document signing policy; never place signing secrets in Git.

**Execution prohibited until Phase 3/4**
- No Gradle test task, assemble/bundle task, lint, dependency resolution task that triggers build work, emulator launch, CI or GitHub Actions.
- No APK may be claimed as built or installable until the exact artifact is generated and inspected after the freeze is lifted.

## 4. Parallel execution map

Parallel lanes are based on file ownership and dependency boundaries, not on independent branches being merged immediately.

| Lane | Workstream | Can proceed in parallel with | Must coordinate with |
|---|---|---|---|
| A | M1 market data and validation | M2, M7, M8 | M5 for replay data contracts; M6 for sync lifecycle |
| B | M2 model/features/forecast | M1, M5, M7, M8 | M3 for risk/cost semantics; M6 for worker invocation |
| C | M3 risk rules | M1, M2, M5, M7, M8 | M4 and M5 before shared rule changes |
| D | M4 ledger/accounting | M1, M2, M7, M8 | Single-owner serialized edits with M3/M5/M6 |
| E | M5 replay/checkpoint | M1, M2, M7, M8 | M3/M4; shared settlement contract must be frozen |
| F | M6 workers/lifecycle | M1, M2, M7, M8 | M4/M5 generation and transaction interfaces |
| G | M7 UI | M1–M6 static review and interface design | Do not change domain calculations or persistence schemas |
| H | M8 build/release preparation | All source lanes | Execution remains gated until Phase 3/4 |
| QA | Independent static review and test-source gap analysis | All lanes | Must not edit the same source patch concurrently |

### Concurrency rules

1. Parallelize read/review and independent test-source planning immediately.
2. Parallel source edits are allowed only when file ownership does not overlap.
3. `PaperTradingStore.kt`, `MainActivity.kt`, `MobileQuantModel.kt` and schema/migration files are protected integration hotspots.
4. Any change to a public function signature, persisted schema, replay event order or accounting formula requires a short interface note before dependent lanes change.
5. Tests may be authored alongside the implementation, but test execution remains deferred.
6. Build configuration may be statically reviewed and prepared, but build execution remains deferred.
7. Every patch is reviewed against its parent and complete diff; no detached commit is described as merged.

## 4A. Late-phase parallel development and build policy

The user-approved late-phase workflow is to overlap remaining development with controlled verification/build work, without allowing a moving source tree to invalidate the result.

**Near-end entry criteria (all required):**
1. M1–M8 have implementation checklists and each remaining item is bounded and owned.
2. No unresolved critical static-review finding remains in ledger, risk, replay, data-quality or startup paths.
3. Shared public interfaces, database schema and accounting/replay semantics are frozen for the candidate.
4. Targeted test sources and the changed-file → test-target map are ready.
5. A candidate commit/tree and its ancestry have been recorded; active refs remain untouched.

**Parallel execution after explicit Phase 3 transition:**
- Freeze an immutable candidate tree for verification/build.
- Continue non-overlapping feature work on a separate detached candidate chain while the frozen candidate's targeted tests and debug/build checks run.
- Do not edit the frozen candidate or silently treat later commits as covered by its results.
- If a change touches a compiled module or dependency closure, invalidate only the affected cached verification outputs and rerun the smallest necessary checks.
- Keep one integration owner for shared hotspots (PaperTradingStore.kt, MainActivity.kt, MobileQuantModel.kt, schema and replay ordering).
- A release build must use a final immutable source tree after integration. The earlier parallel debug/incremental build is diagnostic and cannot replace final release artifact inspection.

**Current state:** This policy does not itself lift the current Phase 2 freeze. Until the Phase 3 transition is explicitly recorded, no tests, Gradle tasks, Android builds, lint, CI, pushes, merges or branch-ref movement may run.

## 4B. Bounded test policy — avoid test-count growth

The test inventory above is an acceptance-coverage map, not a requirement to create a new test for every bullet, helper, branch or minor code edit.

1. Reuse an existing test when it already exercises the same invariant or behavior; extend that test or its fixture rather than creating a duplicate.
2. Prefer a compact scenario matrix in an existing test class over many near-identical test methods.
3. Add a new test only for a confirmed defect, a high-risk invariant with no existing assertion, or a regression that cannot be represented clearly by the existing suite.
4. Do not add tests solely for defensive branches, trivial getters/setters, comments, renames or equivalent input variants already covered by a representative boundary test.
5. Each module gets one bounded coverage review. Once every critical invariant maps to an existing or newly added test, freeze that module's test inventory. Reopen it only for a new defect or a failure found during Phase 3/4 execution.
6. Phase 3 validation is coverage-driven, not count-driven: run the smallest relevant existing test target first, then only the necessary regression suite. A failed test is rerun narrowly; unrelated passing areas are not rerun without an input-fingerprint change.
7. Phase 4 still performs the required final suite/build checks, but does not authorize speculative test expansion.

The QA deliverable is a changed-file → existing/new test-target map with explicit gaps and rationale, not a growing list of test names.

## 5. Phase gates and verification sequence

### Phase 2 — Parallel feature completion (current)

Allowed:
- Source implementation and refactoring within bounded module ownership.
- Test source additions and updates.
- Static review of source, call paths, interfaces, migrations, concurrency and failure handling.
- Build configuration review and release checklist preparation.
- Detached commits and commit-diff inspection.

Not allowed:
- Running tests or builds.
- CI/Actions, pushes, merges or branch-ref movement.

Exit criteria:
- Every M1–M8 workstream has a complete implementation checklist and no unresolved critical static-review findings.
- Test sources cover the required high-risk behaviors.
- Build preparation and package checklist are ready.
- Cross-module interfaces and schema changes are documented.
- A candidate integration sequence and affected-test map exist.

### Phase 3 — Controlled integration and version freeze

Only after explicit phase transition:
1. Re-read all active refs and candidate commit ancestry.
2. Review commit DAG, changed-file scope, duplicate patches and conflicts.
3. Integrate in dependency order: M1 → M3/M4 → M5/M6 → M2 → M7 → M8 (adjust only with documented dependency evidence).
4. Freeze source and database schema.
5. Run targeted tests for each changed module, then affected regression suites.
6. Record failures and rerun only the failed test plus its smallest relevant regression surface.

### Phase 4 — Final verification and APK delivery

1. Run full unit and instrumentation suites.
2. Run static analysis/lint and release build as configured.
3. Inspect APK identity, version, manifest permissions, signing, size, integrity and native/package contents.
4. Install and launch on emulator.
5. Verify the core workflows on ROG Phone 7.
6. Complete the acceptance checklist for ledger reconciliation, risk controls, stale data, replay recovery, UI and no-real-trading guarantee.
7. Deliver only the exact verified artifact; distinguish build success from install/runtime acceptance.

## 6. Verification ledger template

Maintain one row per verification unit. Do not mark a check as passed based on source inspection.

| Commit | Module | Changed behavior | Static review | Targeted test | Regression | Build/runtime | Notes |
|---|---|---|---|---|---|---|---|
| `6741daa937e34c9179ad61a9aaed555bc1e288d9` | M4/M3 | Position-cycle net PnL invariant assertions | Diff inspected | NOT RUN | NOT RUN | NOT RUN | Instrumented test source only |

Required fields for future entries:
- Exact commit SHA and parent SHA.
- Exact file paths and behavior changed.
- Exact test class/methods affected.
- Exact commands and environment when execution is permitted.
- Result: PASS / FAIL / BLOCKED / NOT RUN.
- Failure details and smallest rerun scope.
- Branch refs before/after any authorized integration.

## 7. Immediate work queue

1. M1: static closeout complete; keep the test inventory frozen unless Phase 3/4 exposes a concrete failure.
2. M2: static closeout complete; keep the test inventory frozen unless Phase 3/4 exposes a concrete failure.
3. M3: static closeout complete; keep its test inventory frozen unless Phase 3/4 exposes a concrete failure.
4. M4: static accounting/migration review complete; freeze its test inventory and reopen only for concrete Phase 3/4 failures.
5. M5: static closeout complete; keep the test inventory frozen unless Phase 3/4 exposes a concrete failure.
6. M6: static closeout complete; keep the test inventory frozen; verify WorkManager scheduling/cancellation during Phase 3/4 runtime acceptance.
7. M7: static UI closeout complete; keep the test scope frozen and perform the documented manual device acceptance in Phase 3/4; do not extract MainActivity during this integration pass.
8. M8: static build preparation complete; use the frozen Phase 3 execution checklist after explicit phase authorization; debug signing for first device APK, release signing remains separate.
9. QA: independently review each lane's full diff and maintain the verification ledger.

The next development cycle should take one bounded module at a time for source changes while QA and test-gap analysis proceed in parallel. Shared ledger/replay/schema files remain serialized to avoid conflicting accounting changes.


## M1 follow-up review note

The market header must default to cache/offline until a successful live REST response or stream event. Cache timestamps must come from the persisted ticker's original `updatedAt`, not the time the cache is loaded; successful refresh timestamps must come from the fetched ticker. Regression test source is tracked; execution remains blocked by the Phase 2 freeze.

## M7 current static-review status

The following M7 UI/account presentation items have now been reviewed or updated on the current detached development chain:

- Account summary labels distinguish fee-adjusted realized trade PnL from funding PnL; the two are not conflated.
- Open-position cards display fresh per-symbol Mark Price and signed unrealized PnL, and explicitly withhold those values when the cached mark is missing, invalid or stale.
- The Performance/History page now includes the latest 100 ledger-backed paper fills alongside forecast history. Each fill shows its execution details, fee and fee-adjusted realized PnL; the page explains that funding is attributed to position cycles rather than individual fills.
- The existing account summary still reports audited completed position cycles, win/loss/breakeven counts, win rate, fees, funding, ROI and drawdown from the ledger-backed summary.

Remaining M7 acceptance work:
- Static audit every navigation destination, form validation, busy/duplicate-submit guard, loading/empty/error state and settings persistence path.
- Verify that all pages refresh from persisted state after process recreation and account reset.
- Review compact-screen scrolling and layout on the target ROG Phone 7.
- Add/complete UI-focused test coverage where it can be isolated without changing accounting behavior.

This is partial static-review progress, not M7 completion. UI tests, Gradle tasks, APK build, emulator and device checks remain NOT RUN under the Phase 2 freeze.

## Phase 2 near-end gate status (2026-12-10)

The current detached candidate 3ae8266bb7da89a261e2cdabcaa1b72c1a2af410 is NOT READY for Phase 3. M1–M8 all have bounded implementation/review work remaining; the most advanced lanes are M4 (ledger invariants/migrations) and M7 (primary UI/data presentation), but neither has runtime evidence. M8 configuration is statically aligned around Gradle 8.9, AGP 8.7.3 and JDK 17; release signing remains undecided because no release signing configuration is declared.

Do not infer Phase 3 authorization from this readiness note. The freeze remains active. Before transition, close the M1–M6 static audit items, finish M7's UI interaction/state/error/test mapping, prepare the changed-file → test-target matrix, choose the device-test APK/signing path, and record an immutable candidate tree. User approval/explicit phase transition is still required.


## M2 approval-holdout boundary review (2026-12-12)

The bounded model lifecycle review found and corrected one real mismatch: backtest admission now requires the first evaluation signal to be later than the model-fit cutoff and no earlier than the holdout approval-evaluation cutoff, matching the live prediction rule. The existing time-boundary test was extended in place; no additional test method was created. Static review only; tests remain NOT RUN. The broader M2 lane remains PARTIAL until the remaining model artifact/forecast/backtest lifecycle and changed-file → existing-test mapping are closed.


## M1 monotonic ticker-cache persistence review (2026-12-12)

REST refresh and WebSocket persistence can complete out of order. The ticker cache now performs a Room-transactional timestamp comparison before replacing a stored snapshot, preventing an older exchange Mark Price timestamp from regressing cache freshness. The existing LocalMarketStore instrumentation class was extended with one regression case; no new test class was added. Static review only; tests remain NOT RUN. M1 remains PARTIAL pending the remaining bounded end-to-end cache/stream coverage review.


## M1/M2 Phase 2 static closeout and frozen test map (2026-12-12)

M1 static review covers REST/WS source timestamps, callback identity, pagination/range checks, synchronized trade/Mark Price history, cache validation and monotonic ticker persistence. M2 static review covers chronological model fitting/approval cutoffs, artifact validation, causal context joins, paired-market continuity, feature normalization, forecast/backtest timing and entry-price consistency. Both lanes are STATIC REVIEW COMPLETE — runtime pending; test inventories are frozen.

Changed-file → test-target mapping:
- M1 market API/repository/stream/cache files → MarketStreamClientTest, MarketCacheValidationTest, OfflineReplayPlannerTest, LocalMarketStoreInstrumentedTest.
- M2 MobileContextBuilder.kt → MobileContextBuilderTest; MobileQuantModel.kt → MobileQuantModelTest; shared funding/news normalizers in OfflineReplayPlanner.kt → OfflineReplayPlannerTest.

All mapped targets remain NOT RUN. Do not expand these inventories unless Phase 3/4 reveals a concrete regression or a newly confirmed high-risk gap.


## M6 disabled-account replay retry after startup failure (2026-12-12)

The foreground catch-up path now schedules a network-constrained replay-only continuation when an ordinary fetch/replay exception occurs while automatic trading is disabled. Cancellation is rethrown and does not enqueue a retry. Automatic accounts remain owned by the periodic paper worker. The existing OfflineReplayPlanner continuation-policy test was extended in place; no new test method was created. Static review only; tests and WorkManager execution remain NOT RUN.


## M5/M6 Phase 2 static closeout and frozen test map (2026-12-12)

M5 and M6 are STATIC REVIEW COMPLETE — runtime pending. M5 covers synchronized history, funding coverage/order, bounded replay batches, transactional checkpoint advancement, rollback/idempotency and account-generation guards. M6 covers startup/page catch-up serialization, replay-only continuation vs periodic live settlement, cancellation, retry/backoff and disabled-account retry after startup exceptions.

M5 test targets: OfflineReplayPlannerTest; PaperTradingStoreInstrumentedTest transaction rollback, duplicate-batch and stale-generation cases. M6 test targets: the existing OfflineReplayPlannerTest continuation-policy case (extended in place) and PaperTradingStoreInstrumentedTest worker-generation/status cases. No dedicated WorkManager test harness is currently configured; scheduler/cancellation integration remains a Phase 3/4 runtime acceptance item.

All mapped tests remain NOT RUN. Both module inventories are frozen; do not add more tests absent a concrete runtime failure or high-risk gap.


## M7 News filter consistency correction (2026-12-12)

The News page's asset filter now trims comma-separated BTC/ETH tags before matching, consistent with cache validation and model feature selection. The bounded static UI audit confirms six navigation destinations map to real page composables; primary page controls are wired to state changes, persisted preferences, repository sync, model train/predict/backtest, or paper-ledger actions. The large MainActivity remains a single-owner file; no extraction is planned before integration. UI state/error/loading and real-device interaction acceptance remain pending Phase 3/4.


## M7 Phase 2 static closeout and frozen UI acceptance map (2026-12-12)

All six navigation destinations and primary page actions are wired to real state transitions, local persistence, network sync, model operations or paper-ledger actions. Settings and account persistence paths were traced; loading/error/empty and busy/duplicate-submit states are present. The News BTC/ETH filter now trims asset tags. MainActivity remains a single-owner file and will not be split during this integration pass.

The Compose UI test JUnit4 dependency is present, but no Compose UI test source class currently exists. Domain callbacks reuse MobileQuantModelTest, OfflineReplayPlannerTest and PaperTradingStoreInstrumentedTest; navigation, screen state, translation, scrolling, accessibility and process restoration require manual Phase 3/4 device acceptance. M7 static review is complete, UI runtime pending, and test scope frozen.


## M8 static preparation and APK path (2026-12-12)

Static configuration review is complete: Gradle 8.9, AGP 8.7.3, Kotlin/Compose 2.0.21, KSP 2.0.21-1.0.28 and JDK 17; minSdk 26, compile/target SDK 35; debug application ID suffix `.debug`; release minification enabled; no release signing config. The first installable phone-test artifact will be the standard debug-signed APK. Formal release signing remains a separate secure setup and no keystore/secret may be committed. See `docs/PHASE3_EXECUTION_CHECKLIST.md`. All execution remains blocked until Phase 3 is explicitly opened.
