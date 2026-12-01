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
