# Issue #281 validation

Implementation: `7ea9906a335fbbc0754cd76009fc8b1882facd51`
Source tree: `0d5b4b5d1a83f52ac97e1107b951c233464a3e06`
Branch: `auto/281-open-3`
Main included: `1b28f621e079a8177ab42b65a067a769ec1c2d9a`
Reviewed input: `ae63a7084e463d3e2d2df100e9879be1a58a021d`
RETURN cursor: `IC_kwDOVkrS_s8AAAABuTiqww`

## Changes

Fixed all five findings from PR #295's second RETURN: plugin text preserves unsent composer text/images/documents; composer action identity includes plugin id; SDK CallBinding preserves provider/request/response/part/wire identity plus independent kernel UUID through SQLite reopen; child execution waits cancelably for real capacity release and retries ledger admission; template metadata registration retries release signals while checking disable/replacement/registration identity. Existing budget sizes, actual-exit rules and protected scopes remain intact. Latest main integrated without conflict.

## Validation

- Full `python3 scripts/preflight.py` on Linux: PASS, 607.5s. Strict `--configuration-cache --configuration-cache-problems=fail`.
- App: 1476 tests, zero failures/errors/skips; agent-core: 795 tests, zero failures/errors/skips. XML retained outside Git.
- Affected suites: ChatExtensionsUiTest 4, ChatSessionOwnerTest 94, SdkCapacityRegressionTest 3, SdkV2IntegrationTest 4, SdkV2RegressionTest 10; all passed in full final-tree run.
- Allowed `theta-gpu-test` capacity regression: 3/3 PASS on this final tree. Earlier wider GPU run passed 114/115 before the test fixture was corrected; final full preflight confirms all 115.
- SDK: 7 tests; scanner: 21 tests; zero failures/errors/skips.
- UI resources: 1295 English/Chinese keys. Lint: 0 errors, 190 warnings, 1 hint.
- Windows R8 release build and original plugin-link checker: PASS for hello, existing probe sample and 12 API1 fixture variants. Both hello manifest/entry checks, 3 scanner smoke scans and original verify-sdk-publication.py PASS. These execute verify-plugins.sh's conditions on Windows; the Bash command itself did not complete on Linux after host connectivity failed.
- Local static `python scripts/preflight.py --static-only` against actual origin/main: PASS immediately before the implementation commit. Linux validation scratch git base differs; local actual-main static check supplies the protected-file/evidence diff check.
- APK: release `app-release.apk`, SHA-256 `7ff68d2c8050d36def2b177b5816ff89788a02f0778177aa44d2b7c8666aab3b`, 26734264 bytes. Built from the exact implementation tree; no phone or emulator installed/accessed.

## Failure history and limitations

Initial GPU compile found a missing queue receipt declaration from the edit and was repaired. The binding test initially used an invalid part index sequence; repaired with ordered text/reasoning/tool events. The template test initially occupied execution capacity instead of the separate metadata budget; repaired to exercise the real metadata budget, preserving all assertions. Original logs/XML retained at `E:\Desktop\AI研究\theta-auto-loop\event-runs\2418b36c-fd5c-45ff-ad65-8f00e2dbde80`. No assertions removed, timeouts expanded, or mock device pass claimed.

GPU host SSH became unavailable only after full preflight passed. Later Linux release build outcome is unknown; its log and connectivity evidence are preserved. Completed remaining no-device gates locally without changing remote infrastructure or creating schedules.

Current APK visual/device acceptance not performed. Compose/Robolectric interaction regressions passed, but no current APK screenshots, small-screen/font/theme visual matrix or device execution claimed. Linux GPU disconnected during later release build; that build outcome remains unknown. Equivalent no-device release/link gates passed on Windows. Current API33 static scan not rerun after GPU outage; no API33 device acceptance. Remote CI, paired-keep-size and independent final emulator review pending. API1 links use rebuilt samples/fixtures; historical released APK runtime compatibility not claimed.

Publication/remote CI and final independent reviewer acceptance are pending. Writer has not pushed, created/updated PR, or merged on GitHub. Publisher owns the sole docs/testing/281/summary.md commit.
