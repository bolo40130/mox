# Phase 3/4 execution checklist — Mox Quant

Phase 3 was explicitly opened by the user on 2026-12-31. Implementation and verification are now authorized on `product/prediction-first`. Keep the candidate isolated; do not merge PR #9 or alter PR #7.

## Selected APK path

- First phone-test build: standard Gradle **debug** variant.
- Expected artifact: `app/build/outputs/apk/debug/app-debug.apk`.
- Debug application ID: `com.moxquant.app.debug` (the `.debug` suffix is configured in Gradle).
- Signing: Gradle's standard local debug signing configuration. No release key is required for this first install/test.
- Formal release APK: **not prepared**. The project has no explicit release signingConfig. A secure signing-key workflow must be agreed and configured outside Git before a distributable release build.

## Phase 3 — candidate verification

After explicit authorization and candidate-tree freeze:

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
- Confirm the primary navigation is prediction-first: Market, Forecast, History and Settings. News and Paper Trading are not primary destinations; legacy data remains intact.
- Change language and historical range; force-stop/relaunch and confirm persistence.
- Market: BTC/ETH selection, chart intervals, refresh, live stream, cache/offline indication, stale/missing Mark Price behavior.
- Forecast: independently change forecast interval and horizon without changing the Market chart interval; navigate away and back to confirm forecast settings persist; verify history loading, local training, approved/unapproved model state, support/resistance, target range and automatic recording.
- History: unified newest-first records across intervals; asset/interval/horizon/status filters; load-more pagination; each record shows its own interval and horizon; verify metrics remain separated by symbol × interval × horizon and neutral outcomes are excluded from directional accuracy.
- Confirm no paper-trading actions are exposed in the primary workflow and legacy paper data has not been deleted.
- Check scrolling, touch targets, text clipping, keyboard behavior, loading/error/empty states and duplicate-submit protection.

Record device OS/build, app version, candidate SHA, APK SHA-256, exact steps, expected/actual results and screenshots/logcat for failures.

## Phase 4 — final immutable artifact

After Phase 3 failures are resolved, freeze a new immutable candidate and rerun only targets invalidated by changed input fingerprints, followed by the required final suite and debug build. Re-inspect the exact final APK and repeat device smoke tests against that exact artifact.

A release build is a separate gate: first configure secure signing outside Git, then run `./gradlew assembleRelease`, verify the release certificate and inspect the minified APK. Do not describe the debug APK as a signed production release.

## Current status

- Phase 2 static review/preparation: complete.
- Phase 3 authorization: OPEN (user authorization, 2026-12-31).
- Implementation: IN PROGRESS on `product/prediction-first`.
- Latest CI on b146014: FAIL — Kotlin parser reported a missing closing brace at MainActivity.kt:3207; no test results or APK were produced.
- Parser fix committed as fc9521e; a new push-triggered CI run is required to validate it.
- Unit/instrumentation tests: pending rerun.
- Gradle/build/CI: pending rerun.
- APK generated/inspected: NO.
- Emulator/device acceptance: NOT RUN.
