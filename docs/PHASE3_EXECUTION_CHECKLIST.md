# Phase 3/4 execution checklist — Mox Quant

This checklist governs the already-open Phase 3 candidate verification and Phase 4 final artifact process. Phase 3 was explicitly authorized on 2026-12-12. Candidate runs must use immutable trees; do not edit a tree while its CI verification is running.

## Selected APK path

- First phone-test build: standard Gradle **debug** variant.
- Expected artifact: `app/build/outputs/apk/debug/app-debug.apk`.
- Debug application ID: `com.moxquant.app.debug` (the `.debug` suffix is configured in Gradle).
- Signing: Gradle's standard local debug signing configuration. No release key is required for this first install/test.
- Formal release APK: **not prepared**. The project has no explicit release signingConfig. A secure signing-key workflow must be agreed and configured outside Git before a distributable release build.

## Phase 3 — candidate verification

For each authorized candidate, after its commit/tree is frozen:

1. Record immutable candidate commit and tree SHA; record JDK, Android SDK/build-tools and device/emulator identity.
2. Run the smallest relevant unit-test target for the changed module first. Expand only if it fails or a changed input fingerprint invalidates a prior result.
3. Run the full required unit suite once for the frozen candidate:
   ```bash
   ./gradlew testDebugUnitTest
   ```
4. Run instrumentation tests only with a connected supported device/emulator:
   ```bash
   ./gradlew connectedDebugAndroidTest
   ```
5. Build the first device-test APK:
   ```bash
   ./gradlew assembleDebug
   ```

Do not repeat unchanged passing targets when the complete dependency/input fingerprint is identical. Record PASS, FAIL, BLOCKED or NOT RUN separately; a successful unit test is not a build or device-test result.

## APK artifact inspection

After `assembleDebug` succeeds:

```bash
test -s app/build/outputs/apk/debug/app-debug.apk
apksigner verify --verbose --print-certs app/build/outputs/apk/debug/app-debug.apk
apkanalyzer manifest application-id app/build/outputs/apk/debug/app-debug.apk
sha256sum app/build/outputs/apk/debug/app-debug.apk
```

Confirm the package is `com.moxquant.app.debug`, signature verification succeeds, artifact size is non-zero, and SHA-256 is recorded. Then install/update on the target device:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell pm path com.moxquant.app.debug
```

A path or file name alone is not evidence that an APK is valid or installable; retain the exact inspection outputs.

## Manual target-device acceptance

On the target ROG Phone 7:

- Fresh install, first launch, database creation and startup state restoration.
- Navigate all six destinations: Market, News, Forecast, History, Paper, Settings.
- Change language and historical range; force-stop/relaunch and confirm persistence.
- Market: BTC/ETH selection, intervals, refresh, live stream, cache/offline indication, stale/missing Mark Price behavior.
- News: refresh, BTC/ETH filter, safe article opening, translation success/failure states.
- Forecast: insufficient-history guard, local training, approved/unapproved model state, fresh prediction and recording.
- History: horizon/asset/status filters, backtest result and ledger-backed paper-fill history.
- Paper account: create/reset, risk-setting edit/save/reload, auto enable/disable, manual AI decision, cash-adjustment guards, positions, fees/funding and history.
- Offline recovery: open manual position, lose network, close/reopen app, restore network; verify replay-only continuation catches up in bounded batches and no live settlement occurs before all closed historical frames are processed.
- Worker lifecycle: enabled/disabled automation, cancellation/interruption, network constraint, retry/backoff, account reset while stale work is queued/running.
- Confirm no real exchange credentials are requested and no real order is ever sent.
- Check scrolling, touch targets, text clipping, keyboard behavior, loading/error/empty states and duplicate-submit protection.

Record device OS/build, app version, candidate SHA, APK SHA-256, exact steps, expected/actual results and screenshots/logcat for failures.

## Phase 4 — final immutable artifact

After Phase 3 failures are resolved, freeze a new immutable candidate and rerun only targets invalidated by changed input fingerprints, followed by the required final suite and debug build. Re-inspect the exact final APK and repeat device smoke tests against that exact artifact.

A release build is a separate gate: first configure secure signing outside Git, then run `./gradlew assembleRelease`, verify the release certificate and inspect the minified APK. Do not describe the debug APK as a signed production release.

## Current status (updated 2026-12-15)

- Phase 2 static review/preparation: complete.
- Phase 3 authorization: OPEN.
- Fix1 candidate `0e98eefeaf316d7617721a825491107991051188`: the earlier combined CI run failed in unit tests; do not use it as a release candidate.
- Diagnostics candidate `02640d6884abc1307d81ccda63ca2ae60330dfc8`: workflow run [49024733157](https://github.com/bolo40130/mox/actions/runs/49024733157) completed with job conclusion FAILURE.
- Unit tests: FAIL; the workflow uploaded JUnit reports as artifact `mox-quant-unit-test-reports` (artifact ID `16638955573`). Diagnose these existing failures before changing code or expectations.
- Debug APK task: PASS in the diagnostics run. APK artifact upload: SKIPPED because the job failed at the unit-test step. No downloadable APK is claimed from this run.
- Instrumentation tests: NOT RUN.
- APK signature/package/checksum inspection: NOT RUN.
- Emulator / ROG Phone 7 acceptance: NOT RUN.
- Next action: inspect the retained JUnit report, classify each failure as implementation defect or invalid test assumption, then make one bounded fix pass. Do not expand test scope speculatively.
