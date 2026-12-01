# Issue 234 validation

## Independent reviewer after main merge (round 4)

- Reviewed head: `58de29bce63ad76586c643db57515a422d31da55`; base: `daf230815db2fb58160aa5f57f32304dc93d34d2`. This remains round 4 after three returns; all previous failures and evidence bindings below are retained.
- Read the complete production diff and test fixtures against DESIGN's market/lifecycle requirements and PROTOCOL's revocation rules. Confirmed the market sources and tests matched the earlier repair `63eb4f46b15d928d5c3b798e7b4247bd2bad577e` before this repair. The existing bound validation is reused only for unchanged inputs. The navigation helper retains exact current/legacy labels, full arrival-header checks, ambiguity rejection and its original timeout.
- Required GPU probe `MarketInstallRecoveryProbe` reproduced a pending-disable ordering defect separately for data and code plugins. After a real manager disable failed on unavailable storage, installing version 2 succeeded with enabled state true while the version-1 notice remained pending; cold restore then disabled version 2. Each diagnostic run reported `TEST_HOST=gpu`, Gradle exit 0 and 1 test / 0 failures while asserting the faulty state. Code fixtures inject signature verification and use safe mode; this proves desired-state persistence, not dex execution. The probe remains untracked and is excluded from commits.
- Repair implementation: `ba8f89d3fe0503d23206390a27a097d181a3713b`. Both install entry points complete older revocation decisions against the existing plugin before handing off the staged replacement. Recovery failure retains the session's confirmation for retry. Two formal regressions cover real disable failure, receipt-write failure preventing publication, stage retention, successful retry, and explicit re-enable surviving cold restore.
- Required GPU validation on the repaired sources: `/opt/homelab-report/theta-gpu-test :app:testDebugUnitTest --tests '*MarketManagerTest*' --tests '*MarketLifecycleTest*' --tests '*PluginDataLifecycleTest*' --tests '*PluginUpdatesTest*'`; `TEST_HOST=gpu`, Gradle exit 0, 80 tests / 0 failures. The production and formal regression sources are identical to the repair commit; this summary update changes documentation only.
- Trusted API scan passed on the reviewed head (minSdk 33, zero hits). This repair adds no platform API, dependency, UI text or protected-file change. No APK generated, device operated or visual acceptance claimed. Final-head CI, signatures and emulator regression remain with the outer script; historical APK/device results are not transferred to this commit.

## Independent reviewer repair (round 4)

- Reviewed head: `84e57a5d5ab5d7ddd82cfa7da405bfd36ae3e6da`, after three returns. All earlier failures and their source bindings remain below.
- Confirmed that writer implementation `528fe57f9c175ccf664ec401c743e1a41bbfae9f` has tree `4c05fcae1f628022a489836d537ed9a5433ec1ce` and differs from the reviewed head only in this summary. Reused the bound preflight and 54 observation-test results; these are not new emulator or APK results. The navigation change preserves the complete management-header check, ambiguity rejection and original timeout.
- Required GPU probe `MarketReasonProbe` confirmed that both plugin-wide and per-version signed revocations with no reason were accepted, disabled once and persisted an applied notice with a null reason. `TEST_HOST=gpu`, Gradle exit 0, one diagnostic test passed by asserting the faulty state. The temporary probe was not committed.
- Repair implementation: `63eb4f46b15d928d5c3b798e7b4247bd2bad577e`. Require a nonempty reason whenever `revoked` is true, as required by DESIGN's explanation rule. Unrevoked entries may still omit it. Added a formal signed-index regression for both scopes and missing, blank and null reasons.
- Required GPU validation on the repaired sources: `/opt/homelab-report/theta-gpu-test :app:testDebugUnitTest --tests '*MarketIndexTest*' --tests '*MarketLifecycleTest*' --tests '*MarketManagerTest*'`; `TEST_HOST=gpu`, Gradle exit 0, 27 tests, zero failures. This covers parsing, durable decisions, cold recovery and manual enable. The following summary update changes documentation only.
- Trusted API scan passed at the reviewed head (minSdk 33, zero hits). This repair introduces no platform API, dependency, UI text or protected-file change. Existing networking, cryptography and parsing libraries and the documented property-persistence choice remain in use.
- No APK generated or device operated; visual and Android platform crypto/signature acceptance are not claimed. Final-head CI, signature checks and emulator regression remain with the outer review script. Production bootstrap remains unconfigured and hook staging remains fail-closed.

## Writer RETURN: current Plugins navigation

Implementation commit: `528fe57f9c175ccf664ec401c743e1a41bbfae9f`
Base: `62a97f4de7fa870245ea227a0b74bb8a80b845df`
Exact validated tree: `4c05fcae1f628022a489836d537ed9a5433ec1ce`
Branch: `auto/234-market-engine`; PR #239 RETURN `IC_kwDOVkrS_s8AAAABszamQw`.

- Integrated reviewer commits `3cc557d2e0d3f9bed8b8ce885b74db2dd11a22ad` and `742e5435fdfebd957f9c338acdb9c2ca5d2f6330` before editing. Their download-cancellation cleanup and regression remain intact.
- The failed regression log for run `20261201-050546` identifies source `742e5435fdfebd957f9c338acdb9c2ca5d2f6330`, `VERIFY_S1_EXIT=1 seconds=743`, and `SIGNATURES_SKIPPED verify_s1_failed`. Its screenshot shows the chat drawer open with `Plugins`; the old selector only recognized `Plugins and diagnostics`.
- Reused exactly the two script blobs from `18d3e0c92a521cb836a028e199113b5e8b36b6bb` in PR #242. Accept current and legacy exact entry labels, keep the full management-header arrival check and ambiguity failure, and ignore unrelated text. No production behavior, protected file, timeout or existing assertion changed.
- Four additional formal methods cover shared S1/lifecycle navigation, arrival confirmation, duplicate/mixed entries and unrelated labels. The same tests on PR239's old selector produced five assertion failures across three methods (12 ChatNavigation tests); all failure output is retained.

## Current implementation validation

- `python scripts/preflight.py` with strict `--configuration-cache --configuration-cache-problems=fail`: PASSED in 373.85 seconds; configuration cache stored.
- App: 1208 total, 1199 passed, 9 existing platform skips, 0 failures/errors. Every result XML fresh. All 36 market tests passed, including the reviewer's cancellation-boundary regression.
- `python scripts/acceptance-observation-test.py -v`: 54 tests passed in 0.508 seconds. These validate script routing using controlled nodes, not an emulator or APK success.
- `:app:verifyUiResources`: 1008 English/Chinese keys passed. Lint: 0 errors, 138 warnings. Storage fixture source check passed; compilation UP-TO-DATE. Agent-core tests UP-TO-DATE on unchanged inputs; no fresh execution claimed.
- Final fetch confirmed unchanged main `62a97f4de7fa870245ea227a0b74bb8a80b845df` and feature remote `742e5435fdfebd957f9c338acdb9c2ca5d2f6330`, both ancestors of this implementation. Committed tree equals the preflight/staged tree; working tree clean except the preserved untracked `scripts/__pycache__/`. Writer committed only the two scripts, not this summary.
- Returned-head CI build and paired-keep-size are SUCCESS. They belong to `742e5435fdfebd957f9c338acdb9c2ca5d2f6330` and are not transferred to the new implementation. Independent reviewer owns new-head CI, final emulator regression, signatures and merge.

## Evidence and limits

- Evidence directory: `E:\Desktop\AI研究\theta-auto-loop\event-runs\97b8befb-7e8a-47ba-9253-75fb23eb76d3`. Original failed regression log, screenshot, logcat, red test output, passing observation output and preflight results are retained. Their SHA-256 hashes and source binding are in `diagnosis.json`.
- APK: not generated. No phone or emulator operation. Visual unverified for the new implementation; the copied screenshot is old failed-run evidence only, and its APK SHA was unavailable in the copied run evidence.
- The production Kotlin code and tests match the returned head; no new GPU matrix run for this script-only repair. Prior reviewer GPU cancellation checks retain their own source binding below. Current local preflight reran every app test.
- Android platform Ed25519/APK signer compatibility, R8 and independent final device gates remain required. Production official keys/index URL and refresh UI remain unconfigured; hook staging fails closed. No new dependency or protected-file edit.

## Prior validation and failures (historical; original bindings retained)

# Issue 234 validation

## Independent reviewer repair (round 3)

- Reviewed PR head: `38e246be194b94f4e63ce331e3e60214ff69b8c4`. This is review round 3 after two returns; the prior failures and results below remain intact.
- Repair implementation commit: `3cc557d2e0d3f9bed8b8ce885b74db2dd11a22ad`. The tested production and formal regression sources match this commit; the subsequent summary update changes documentation only.
- Confirmed a cancellation leak with the required GPU entry and untracked `MarketCancellationProbe`: cancellation after temporary-file creation but before the caller resumed completed with zero transfers and one leftover file. `TEST_HOST=gpu`, Gradle exit 0, 1 probe / 0 test failures (the probe asserted the faulty state). The probe is not committed.
- Moved file acquisition inside the cleanup scope and recorded ownership before the IO return. Added a deterministic formal regression that cancels at that boundary and requires cleanup before task completion, with no transfer or consumption.
- Required GPU validation: `/opt/homelab-report/theta-gpu-test :app:testDebugUnitTest --tests '*MarketDownloadTest*'`; `TEST_HOST=gpu`, Gradle exit 0, 7 tests / 0 failures. This covers the new cancellation regression and existing mirror fallback, digest/signer rejection, expiry, consumer failure and cancellation tests. No assertion removed or existing timeout increased.
- Verified that the writer's implementation commit below has tree `006be7d88cc38957615d3a938390ddc94b06208a`, and differs from the reviewed PR head only in this summary. Reused its broader test evidence; those counts are not a new full-suite run after this repair.
- No dependency, UI, protected-file or device-operation changes. No APK generated or visual acceptance claimed. Final-head CI and emulator gates remain owned by the outer review script.

## Writer validation before reviewer repair

Implementation commit: `702cd13f70734d4864aac8b9093c97628d79c4fe`
Base: `62a97f4de7fa870245ea227a0b74bb8a80b845df`
Exact validated tree: `006be7d88cc38957615d3a938390ddc94b06208a`
Branch: `auto/234-market-engine`; PR #239 RETURN `IC_kwDOVkrS_s8AAAABsyZBwQ`.

## Current RETURN repairs

- Replay durable pending revocations before code recovery/loading and data activation, with no index/network dependency. Clear code rollback resume intent before update recovery. A failed state, preference or receipt write aborts cold admission and leaves the intent retryable.
- Serialize manual enable after completion and acknowledgement of older revocation intent. If that persistence fails, enable fails without reporting success. Once enable succeeds, identical refresh and restart preserve the user's choice.
- Do not overwrite an unfinished decision during refresh. A receipt already committed before display-write failure repairs the display without repeating disable. Retain existing per-version receipts and legacy migration.
- Add eight regressions across code/data pending cold restore, receipt failures/manual re-enable, fail-closed cold recovery and retry, unfinished-decision replacement, and receipt/display interruption. Preserve all previous market regressions.
- Synchronize the existing ordinary/expanded camera recreation fixture with actual host recovery and chat readiness using its existing five-second helper. Assert the attachment button is enabled before clicking; retain all camera launch/result/recreation assertions. No production UI change, assertion removal or timeout increase.

## Exact-tree validation

- Full `python scripts/preflight.py` with `--configuration-cache --configuration-cache-problems=fail`: PASSED in 353.36 seconds, configuration cache reused.
- App: 1207 total, 1198 passed, 9 existing platform skips, 0 failures/errors. All result XMLs fresh. All 35 market tests passed.
- UI resource validation: 1008 English/Chinese keys. Lint: 0 errors, 138 warnings; lint report reused after test-only synchronization. Storage fixture source check passed, compile UP-TO-DATE. Agent-core tests UP-TO-DATE on unchanged inputs; no fresh execution claimed.
- Required `/opt/homelab-report/theta-gpu-test`: TEST_HOST=gpu, GRADLE_EXIT=0, 151 tests / 0 failures in 191.23 seconds. Selection: all market tests, PluginImport, PluginTheme, PluginData, PluginRecovery, and complete QuickEntryActivityTest. Strict configuration cache and no build cache.
- GPU archive, preflight inputs, staged tree and final commit tree all match `006be7d88cc38957615d3a938390ddc94b06208a`. Final fetch confirmed main `62a97f4de7fa870245ea227a0b74bb8a80b845df` and feature remote `02067bde3942b87832192f7d1f1a7e5b33b7c56e`; both are ancestors. No reviewer commits overwritten. `git diff --check` passed. No protected file or testing summary committed by writer.
- Old remote head CI build and paired-keep-size succeeded at final observation. New implementation CI remains pending; old-head CI is not transferred.

## Failures and diagnosis preserved

- Reviewer round 2 GPU reproductions on old head: 2 diagnostics confirmed pending intent left data active after restart and receipt failure allowed identical refresh to override manual enable. Original review verdict and JSONL retained.
- Initial local preflight: 1207 tests, 4 failures, 9 skips, 413.38 seconds. Initial GPU: 135 tests, 3 failures, 195.87 seconds. Three new data fixtures staged with a different catalog and correctly hit `Unknown or consumed data stage`; fixed by using the manager-owned catalog. Original source/XML/logs retained.
- Corrected-fixture local preflight: 1207 tests, 1 failure, 9 skips, 365.78 seconds; all 35 market tests passed. Corrected GPU: 135/135 passed. Remaining failure was existing ordinary camera recreation clicking before `Camera` node existed (QuickEntryActivityTest.kt:546).
- Camera singleton passed on old head GPU (113.10 seconds), candidate GPU (112.81 seconds), and local candidate (29.71 seconds). Class diagnostic run also passed (42.06 seconds); recorded pluginsReady=false at camera start. Diagnostic output was removed. Ready-state synchronization above resolved the full-suite failure; final full preflight and 151 GPU tests passed. No claim that a singleton pass established full-suite correctness.
- Earlier round 1 failures and validation remain below as history, not current-head evidence.

## Limits and implementation choice

APK: not generated. No phone/emulator operations. Visual not verified; backend repair and fixture synchronization only. Robolectric API 33 lifecycle and desktop JCA tests do not prove Android platform Ed25519/APK signer compatibility or device acceptance. Code fixtures use injected signer verification and safe mode for manual re-enable persistence; cold pending recovery additionally checks that the code load gate was never entered. R8, new-head CI and independent final emulator regression remain required.

Production keys and index refresh UI remain unconfigured; hook staging fails closed. No durable index anti-rollback or trusted wall-clock guarantee added. Existing manager mutex and fsync/atomic property writer retained. AndroidX AtomicFile confirms single-file integrity still requires caller exclusion; it is not a multi-file transaction: https://github.com/androidx/androidx/blob/androidx-main/core/core/src/main/java/androidx/core/util/AtomicFile.java (source blob 03b57bf0d058ec022763fc384c9716ba4fd98e0f inspected). No new library required.

Evidence directory: `E:\Desktop\AI研究\theta-auto-loop\event-runs\2bb04c92-2a7c-40d4-8517-16f182fe35b7`. Writer handed off implementation only; publisher owns this unique summary, push and PR update.

## Previous round evidence (historical; not transferred)

# Issue 234 validation

Implementation commit: `03095b1468f5749654ab7ffd5a7bc4a1371abd79`
Base: `62a97f4de7fa870245ea227a0b74bb8a80b845df`
Exact validated tree: `917f833c735dc8cb47aa6364fb4b6a2995413ee0`
Branch: `auto/234-market-engine`; PR #239 RETURN `IC_kwDOVkrS_s8AAAABsxng5A`.

## RETURN repairs

- Match both retained runtime and next-start code versions. Persist acknowledgements by decision token, migrate the legacy latest acknowledgement before replacing it, and preserve manual re-enable across refresh/restart and reversed version enumeration. Normal disable/worker cleanup semantics remain in force.
- Distinguish a mirror's own timeout from caller cancellation. A timed-out mirror falls back while the caller Job remains active; explicit cancellation and caller deadlines propagate and clean temporary files.
- Require per-version HTTPS `repositoryUrl` and a full lower-case 40/64-hex `commit`. Strict parsing rejects absent, malformed, duplicate and non-string source identities. Confirmation rechecks immutable version equality, including both source fields.
- A cancelled stage waiter that owns no stage propagates cancellation without reacquiring the operation lock. Acquired-stage cleanup retains its exact-identity check.

## Validation on this exact tree

- `python scripts/preflight.py` with strict `--configuration-cache --configuration-cache-problems=fail`: PASSED in 368.12 seconds; configuration cache reused.
- App: 1199 total, 1190 passed, 9 existing platform skips, 0 failures/errors. All 27 market tests passed, including 9 additional RETURN regressions.
- `:app:lintDebug`: 0 errors, 138 warnings. `:app:verifyUiResources` and storage fixture source/compile checks passed. No new UI resource or protected-file edits.
- `:agent-core:test`: UP-TO-DATE, unchanged inputs; no fresh core execution claimed.
- Required `/opt/homelab-report/theta-gpu-test` through Osaka: `TEST_HOST=gpu`, `GRADLE_EXIT=0`, 38 tests / 0 failures, 174.72 seconds. Selection: all `plugin.market.*`, `PluginImport*Test`, and `ChatSessionOwnerTest.stopAndSendFillsToolResultsBeforeAdmittingNextUser`.
- The mirror test exercises the real MarketHttp 60-second DNS deadline and verifies fallback; caller-deadline and explicit-cancellation tests require exactly one attempt. No production timeout was enlarged or assertion removed.
- GPU archive and local preflight used tree `917f833c735dc8cb47aa6364fb4b6a2995413ee0`; committed tree is identical. Final fetch confirmed feature head `0f9270a758937503bb7ecf8677171d095a7ac91f`; latest main `62a97f4de7fa870245ea227a0b74bb8a80b845df` was merged without conflicts. No reviewer commits were overwritten. `git diff --check` passed.

## Failure evidence retained

- Independent review's old-head GPU reproductions confirmed omitted running-version revocation, timeout aborting fallback, missing source identity, and a cancelled waiter blocked until gate release. Initial reviewer probe scheduling failure and its corrected rerun remain in review-evidence.jsonl.
- First local preflight: 1199 tests, 3 failures, 9 skips (492.13 seconds). Two new manager fixtures replaced the store but left PluginUpdates bound to the original platform verifier; corrected by injecting the fixture verifier into the existing shared store. The cancellation test asserted completion before the Main.immediate/Unconfined event loop resumed; corrected by yielding to Default and requiring completion while the same gate stays locked. The final checks above cover these fixture corrections. Original preflight log and failed XML are preserved.
- Old PR head CI run 46567295499 failed `ChatSessionOwnerTest.stopAndSendFillsToolResultsBeforeAdmittingNextUser`. It passed in this exact-tree GPU selection and local full preflight without editing that test or its implementation. New-head CI has not run yet; this is not a claim that historical CI passed.

## Limits

APK: not generated. No phone/emulator operations; visual unverified (backend-only repair). Robolectric API 33 lifecycle tests and desktop JCA Ed25519 are not device acceptance. Injected APK signer fixtures prove policy/lifecycle only; Android platform crypto/signature verification, R8, new-head CI and the independent reviewer's final emulator regression remain required.

Production keys/index refresh UI remain unconfigured until provided by the host; hook staging fails closed. This does not add durable cross-restart anti-rollback or trusted wall-clock guarantees. No new dependency: existing Kotlin coroutines scoped timeout/cancellation semantics suffice (https://github.com/Kotlin/kotlinx.coroutines/blob/1.11.0/kotlinx-coroutines-core/common/src/Timeout.kt).

Evidence directory: `E:\Desktop\AI研究\theta-auto-loop\event-runs\b73e1df4-fb58-475b-98f8-a959d49ccec7`. The writer committed only implementation/tests plus the main merge; the publisher owns updating this unique summary and pushing the PR.

## Previous implementation evidence (historical, not transferred)

Original implementation `305361326748c6e07d762926d291f3e359d69958` on base `6c87f8d5a2747fa770e5a9bbada6d770792ad0ff`: strict preflight passed in 298.85 seconds; app 1190 total / 1181 passed / 9 skipped; 18 market tests passed; lint 0 errors / 136 warnings; core UP-TO-DATE; APK not generated. This evidence belongs to the old implementation and does not replace the exact-tree checks above.
