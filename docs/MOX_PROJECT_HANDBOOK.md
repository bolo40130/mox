# Mox Quant — Project Handbook

Version: 1.0  
Effective date: 2026-12-15  
Project: `bolo40130/mox`  
Target: Android-first local virtual-trading application for ASUS ROG Phone 7 (Snapdragon 8 Gen 2)

This handbook is the project-level source of truth for product scope, priorities, development cadence and the 1.0 delivery definition. It applies the proven delivery discipline used by the Personal AI / AI Italian project while keeping Mox's product, code, repository and release gates independent.

Related documents:
- `MOX_V1_RELEASE_SCOPE.md` — what is in and out of the 1.0 release.
- `MOX_MODULE_WORKSTREAMS.md` — module ownership and technical contracts.
- `DEVELOPMENT_GOVERNANCE.md` — shared engineering, verification and Git rules.
- `PHASE3_EXECUTION_CHECKLIST.md` — candidate, CI, APK and device verification steps.
- `PHASE2_VERIFICATION_LEDGER.md` — historical review evidence and verification records.

## 1. Product mission

Deliver one installable, Chinese-first Android application that can:
1. Read and explain BTC/ETH market conditions from validated public market data.
2. Produce cautious AI forecasts and explicitly say when there is no reliable edge.
3. Run automated and manual **virtual** trading against a persistent paper account.
4. Enforce fees, leverage, isolated margin, funding, stop-loss and liquidation rules.
5. Preserve an auditable account ledger and recover missed historical simulation after the app has been closed.
6. Show positions, trading history, account performance and clear data/risk status.

Mox 1.0 is a local simulation and research product. It is not a broker, exchange client or real-money trading bot.

## 2. Non-negotiable product boundaries

- No exchange login, API trading key, broker connection, real order endpoint or real-money execution.
- No fabricated prices, backtest fills, funding events, forecasts or successful-trade states.
- Missing, stale, contradictory or incomplete market history must be visible and must block any decision that depends on it.
- A forecast is not a promise. If validation or expected net return is insufficient, the correct output is NO EDGE / HOLD.
- Every paper balance, position, fee, funding payment and PnL figure must reconcile to persisted ledger records.
- Closing the app does not mean an Android worker continuously traded in the background. On next launch, the app may replay validated historical events to catch the virtual ledger up.
- Chinese is the default UI language; English remains available.

## 3. 1.0 product definition

The 1.0 release is complete when a user can install the app, understand market/data status, create a virtual account, run a complete and auditable BTC/ETH simulation cycle, close and reopen the app without corrupting the account, and inspect the resulting history and performance.

The required end-to-end path is:

`Install → Launch → Market data → AI forecast / NO EDGE → Paper account → Risk check → Virtual execution → Ledger & position → Close/reduce/reverse → History & statistics → Restart → Historical catch-up`

A screen existing in source code is not completion. Each step must have working interactions, persisted state where required, clear failure states and evidence from the appropriate verification level.

## 4. Priority system — freeze feature expansion

### P0 — 1.0 release blockers

Only these items may consume the main development lane:

- App installs, launches, navigates and restores persisted settings/account state.
- BTC/ETH market data has correct timestamps, freshness, closed-candle boundaries and clear missing/stale states.
- Forecasting uses causal, validated history; model approval and NO EDGE gates fail closed.
- Manual and automatic paper decisions work for the supported BTC/ETH perpetual markets.
- Virtual open/add/reduce/close/reverse operations, positions and account balances are correct.
- Fees, spread/slippage assumptions, funding, isolated margin, leverage/exposure limits, stop-loss and Mark Price liquidation are consistently applied.
- Ledger events, position cycles, cash, realized/unrealized PnL, fees, funding, equity, ROI and drawdown reconcile.
- Offline catch-up replays complete historical data chronologically, pauses on missing data, is idempotent and commits ledger changes with the checkpoint atomically.
- History and account screens display the persisted simulation result accurately.
- Settings needed to operate the app persist across process restart.
- No path can place a real order or request trading credentials.

### P1 — important, but must not block 1.0

Defer unless a P0 workflow depends on it:
- Visual polish beyond fixing unusable layouts, clipped content or confusing risk/data states.
- Additional indicators, model features, alternative model architectures and more elaborate explanations.
- Expanded news intelligence beyond reliable collection, timestamping, filtering and the existing transparent baseline.
- Additional charts, reports and analytics that do not affect ledger correctness.
- Broad UI architecture cleanup, ViewModel extraction and Gradle module decomposition.
- Performance tuning without a measured target-device problem.

### P2 — explicitly out of 1.0

Do not start during 1.0 convergence:
- Real-money trading, exchange credentials, broker integration or order execution.
- More asset classes, exchanges, arbitrary user-defined instruments or multi-account cloud sync.
- Strategy marketplace, strategy scripting, social features or remote service/backend.
- Experimental AI/ML features without a demonstrated measurable benefit and ARM64/device feasibility.
- Optional refactors that do not fix a release blocker.

A P1/P2 idea must not enter the active sprint merely because it is interesting or technically possible. It needs a documented reason and explicit scope approval.

## 5. Development method

Use the following delivery loop for each bounded P0 item:

1. **Define:** describe the user-visible result, acceptance condition and failure behavior in a short task note.
2. **Inspect:** read the current implementation, callers, persistence/migration path and existing tests before editing.
3. **Implement:** change the smallest coherent module; keep the UI, domain logic and persistence connected end to end.
4. **Review:** an independent review checks the complete diff, invariants, error paths and unintended scope changes.
5. **Verify:** reuse existing tests first; add a regression only for a confirmed defect or a critical uncovered invariant.
6. **Integrate:** integrate only after the module contract is stable; record exact commit and affected verification targets.
7. **Freeze:** once the P0 acceptance condition is met, mark the item complete and do not reopen it without a concrete defect.

Do not turn every task into a new architecture project. Prefer finishing and validating the current design over replacing it.

## 6. Parallel work and ownership

- Parallelize independent modules and reviews, not edits to the same high-coupling file.
- Keep one integration owner for `PaperTradingStore.kt`, `MainActivity.kt`, `MobileQuantModel.kt`, schema/migrations and replay settlement ordering.
- Module lanes use the contracts in `MOX_MODULE_WORKSTREAMS.md`; they are ownership boundaries, not a requirement to create separate Gradle modules.
- A lane must state its input, output, dependency, acceptance condition and changed-file/test-target map.
- UI work can proceed alongside domain work only through agreed interfaces; it must not duplicate risk/accounting formulas.
- Reuse stable code and prior passing verification when the complete dependency/input fingerprint is unchanged.

## 7. Testing and build policy — bounded, not endless

Verification levels must be reported separately:
1. Static review.
2. Targeted unit/instrumentation test execution.
3. Relevant regression suite.
4. Full required test suite / CI.
5. APK build and artifact inspection.
6. Emulator/physical-device acceptance.

Rules:
- Test coverage is measured against critical invariants and user workflows, not the number of test methods.
- Reuse and extend existing tests. Do not add a test for every helper, branch, rename or equivalent input.
- Each module gets one bounded coverage review. Freeze its test inventory after critical invariants are mapped.
- When a test fails, diagnose the actual failure first. Change production code when behavior is wrong; change a test expectation only when its assumption is demonstrably wrong.
- Rerun the failing test and smallest relevant regression set. Do not rerun unrelated passing work without an input-fingerprint change.
- Run the full required suite once for the final immutable candidate.
- A build success does not prove tests pass; tests passing do not prove the APK installs; an installable APK does not prove real-device acceptance.
- Never claim an APK exists until the exact artifact has been generated and inspected.

## 8. Phase gates and faster delivery cadence

### Phase A — Scope lock and candidate diagnosis (current)
- Freeze the 1.0 feature scope.
- Resolve the current Phase 3 CI failures using the retained JUnit reports.
- Do not add new product features while diagnosing the candidate.
- Fix only confirmed defects or invalid test assumptions.

### Phase B — P0 convergence
- Work only on P0 release blockers.
- Close each module using its existing acceptance map; do not repeat already-completed static audits without new evidence.
- Keep one integration candidate and one verification ledger.
- When a module is complete, freeze it and move to the next blocker.

### Phase C — 1.0 release candidate
- Freeze one immutable source tree.
- Run the designated targeted tests and final required suite once.
- Build the installable Debug APK and inspect package ID, version, signature, contents and SHA-256.
- Do not continue feature development inside the frozen candidate.

### Phase D — Device acceptance and release
- Install the exact APK on ROG Phone 7.
- Complete the P0 user-flow checklist, including account persistence, stale-data handling, paper execution, ledger reconciliation and offline catch-up.
- Fix only device-confirmed P0 defects; issue a new candidate and rerun only invalidated verification plus final artifact checks.
- Mark 1.0 accepted only for the exact tested commit and APK.

### Cadence rule
Do not keep reopening completed phases. Do not make a new candidate for documentation-only or unrelated changes unless required by the release process. The goal is a small number of meaningful integration rounds, not continuous CI churn.

## 9. Scope-change control

A change may enter the 1.0 P0 lane only if at least one is true:
- It fixes data corruption, incorrect balances/PnL/fees/funding, unsafe risk behavior or a security issue.
- It prevents a core P0 workflow from completing.
- It makes the app misrepresent stale/missing data, simulation state or verification status.
- It is required for install, launch, persistence, or target-device compatibility.

Otherwise, record it as P1/P2 for after 1.0. No scope expansion may silently alter the 1.0 definition.

## 10. Progress reporting

Every update must state:
- The user-visible outcome completed or the blocker found.
- The exact files/commit/branch changed, where applicable.
- What was actually reviewed, tested, built or device-verified.
- What remains NOT RUN, BLOCKED or awaiting the user's device.
- The next single release-critical action.

Do not report progress by commit count, test count, code volume or speculative completion percentages.

## 11. Current 1.0 status

As of 2026-12-15:
- Product scope: this handbook and `MOX_V1_RELEASE_SCOPE.md` define the 1.0 convergence target.
- Development state: Phase 3 candidate verification is active; a diagnostics workflow is being used to preserve unit-test reports and run APK packaging independently.
- Diagnostics workflow run [49024733157](https://github.com/bolo40130/mox/actions/runs/49024733157) completed with unit-test failure; the debug APK task passed, JUnit reports were uploaded, and APK artifact upload was skipped. No downloadable APK is claimed from that run.
- Instrumentation, APK signature/package/checksum inspection and ROG Phone 7 acceptance remain NOT RUN.
- No 1.0 release or ROG Phone 7 acceptance is claimed by this document.
- Draft PRs remain unmerged unless the user separately approves integration.
