# Shared Development Governance

Version: 1.0
Effective date: 2026-12-09
Applies to: Personal AI (bolo40130/ai), PhotoMind (bolo40130/Photomind-android), and Mox Quant (bolo40130/mox).

This document defines the shared engineering process for the three independent projects. It does not combine their code, branches, release artifacts, product scope, or acceptance criteria. A stricter project-specific freeze, security rule, or release gate always takes precedence.

## 1. Product and scope integrity

- Implement real user-facing behavior end to end: interaction, domain logic, state change, persistence where required, and visible feedback.
- Do not ship placeholder screens, inert controls, fabricated data, or claims that an unimplemented feature works.
- Keep each project's approved scope and architecture independent. Cross-project reuse means sharing engineering rules and proven techniques, not copying unrelated code or assumptions.
- Record scope changes before implementation. Do not silently expand a frozen release.

## 2. Parallel development and change batching

- Split work by bounded modules with explicit ownership, inputs, outputs, and dependencies.
- Parallelize independent modules; serialize changes that touch the same critical files, database schema, public interfaces, or shared state.
- Batch related edits and review them together. Avoid repeated full-suite runs for every small edit.
- Before editing, inspect the current commit, relevant callers, tests, data migrations, and adjacent modules. After editing, inspect the complete diff and affected call paths.

## 3. Verification discipline

Track verification as separate levels; never treat one as proof of another:

1. Static review: source, call paths, error handling, concurrency, persistence, security, and diff inspection.
2. Targeted automated tests: only the changed behavior and its direct regression surface.
3. Relevant regression tests: affected modules and dependencies.
4. Full project test suite / CI: at the project's designated integration gate.
5. Build and artifact inspection: package structure, permissions, native libraries, signing, integrity, and version metadata as applicable.
6. Runtime acceptance: emulator or simulator, then physical-device testing where required.

- Preserve a verification ledger containing commit SHA, changed modules, exact commands, outcomes, and environment.
- Reuse a prior passing result only when the tested code, dependencies, interfaces, build environment, and relevant configuration are unchanged.
- When a later change fails, rerun the failing test and the smallest relevant regression set; do not rerun unrelated verified suites without a reason.
- If a test or build has not actually run, label it NOT RUN. Static inspection is not a passing test.

## 3A. Verification and build-result reuse

Use a dependency-aware verification cache instead of repeating unchanged work.

- Give every verification result an exact identity: commit/tree, changed-file set, test target or build variant, dependency graph/lock state, Gradle wrapper and plugin versions, JDK/SDK/toolchain, relevant environment/configuration, and command.
- A prior PASS may be reused only when every input that can affect that result is unchanged. Record the source commit and input fingerprint; otherwise mark the result stale and rerun the smallest affected scope.
- For tests, map changed production files to direct tests and transitive callers. Rerun affected tests and regression boundaries; retain unrelated PASS results only when their dependency closure is unchanged.
- For Android builds, Gradle incremental compilation/build cache may reuse outputs only through Gradle's input/output validation. Do not copy APKs, class files, generated sources or native outputs between different input fingerprints.
- Reuse of an incremental compile is not proof of a clean release build. At the final immutable release candidate, perform the designated clean/controlled build and inspect the resulting artifact once.
- Never transfer a PASS between different branches/trees merely because filenames or commit messages look similar. Detached commits are identified by their exact tree and ancestry.
- Record reusable results as REUSED with the original PASS evidence and matching fingerprint; do not relabel an unexecuted check as PASS.

## 4. Data, state, and failure safety

- Treat persistence, migrations, idempotency, retries, cancellation, concurrency, and process restarts as first-class behavior.
- Prefer atomic state transitions for operations that update multiple related records or checkpoints.
- Fail closed when required source data is missing, stale, malformed, contradictory, or incomplete. Do not silently substitute unrelated/current data for historical or authoritative data.
- Add regression tests for every confirmed defect and for high-risk boundary conditions.
- Never hide partial failure behind a success state. Preserve enough diagnostics to explain what was blocked and why.

## 5. Git and integration discipline

- Keep project repositories and branch histories independent.
- Use isolated feature branches or detached commit objects according to the project's current freeze. Never move a branch ref, push, merge, or trigger CI unless the applicable project gate authorizes it.
- Before integration, verify parentage, ancestry, changed-file scope, conflicts, generated files, and whether the candidate is ahead/behind the intended base.
- Integrate only after the relevant static review and project-specific acceptance gates are satisfied. Avoid force-pushes and destructive history rewrites.
- A commit object that is not referenced by a branch is not a merged change or a durable branch backup. Report this distinction accurately.

## 6. Release and delivery truthfulness

- A source change, commit, CI result, successful build, installable package, and real-device acceptance are different milestones.
- Never claim an artifact exists until its exact file is verified. Never provide a guessed download path.
- Before delivery, verify the artifact's package identity, version, completeness, integrity, signing state, and installation/launch behavior as required by that project.
- Include a concise acceptance checklist and clearly list any unverified limitations.

## 7. Progress reporting

Every meaningful development update should state:
- what was inspected or changed;
- the user-visible or data-integrity impact;
- files and commit SHA when applicable;
- tests/builds actually run versus NOT RUN;
- current branch/ref status and the next concrete gate.

Do not inflate progress by counting commits or lines. Report working behavior and verified evidence.

## 8. Project-specific gates remain authoritative

- Personal AI: preserve its frozen product scope and its Android, model, voice, native-library, package-integrity, and ROG Phone 7 acceptance requirements. Distinguish unit tests, instrumentation, CI, emulator, and physical-device results.
- PhotoMind: preserve its media-permission, photo comparison/zoom, video-access/deduplication, web/UI, package, and physical-device acceptance requirements. A successful build does not prove media permissions or device workflows.
- Mox Quant: the prediction-first product scope in `docs/PREDICTION_FIRST_PRODUCT_SCOPE.md` supersedes the earlier paper-trading-first product direction. Keep all functionality local, with no real-account connection or real-money execution. Forecast generation, immutable history, timeline consistency, and outcome verification are now authoritative; automated paper trading is outside the primary 1.0 workflow. Preserve existing local data and avoid destructive removal until a separately reviewed migration is approved. During the current frozen development window, static review and detached commits are allowed, while tests, builds, CI, pushes, and branch-ref movement remain deferred until its designated integration and acceptance gate.

When project-specific rules are stricter than this shared baseline, follow the stricter rule.
