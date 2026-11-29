# Issue 199 validation

Implementation SHA: `c53e743c58eb5edf04044a29ab2a7a43b8c2909f`.
Tested tree: `715ba16a93af7b977102e9ce7fae41f9dbe03198`.
Base / final fetched main: `cafd4c64c4a23a14c61eb8fd7a70ba956b0bcde2`.

The writer changed only seven files under app screen production/test packages. Read-only screen_ui_tree tries a ready accessibility memory tree first; missing, empty, errored or exceptional reads fall back to the existing Root compressed XML path after cleanup. Cancellation propagates. Other tools retain their Root-first routing and pre-start-only fallback. Both producers populate short resourceId (64 Unicode code points), checked only for checkable nodes (including false), and selected only when true. Semantic-only nodes survive filtering; password text and descriptions remain hidden. Complete UTF-8 JSON envelope accounting enforces 160 nodes and 24 KiB.

Validation on this exact implementation:
- `python scripts/preflight.py` passed in 340.9s, with --configuration-cache --configuration-cache-problems=fail --no-build-cache. Configuration cache stored; no source changes during checks.
- `:agent-core:test`: 734 tests, 733 passed, 1 skipped, 0 failures/errors; executed in this preflight.
- `:app:testDebugUnitTest`: 1002 tests, 993 passed, 9 skipped, 0 failures/errors; executed in this preflight.
- `:app:verifyUiResources`: 784 English/Chinese keys, passed. No new UI resources.
- `:app:lintDebug`: 0 errors, 115 warnings.
- `:samples:storage-fixture:verifyStorageFixtureSources` passed; `:samples:storage-fixture:compileDebugKotlin` UP-TO-DATE.
- Earlier targeted `:app:testDebugUnitTest --tests '*screen.*'`: 25 tests, 23 passed, 2 existing native-bitmap skips, 0 failures/errors in 158.3s. All 9 added regressions passed, including actual ThetaAccessibilityService Robolectric node extraction, fallback ordering, worker cleanup/cancellation, all non-tree tools' routing, XML semantics, password redaction and output bounds. Root XML backend regression was extended too.
- `git diff --check` and protected-path/preflight checks passed. No dependency, manifest, protected file, probe or raw evidence committed. docs/testing/199/summary.md is intentionally reserved for the publisher.

Limitations: 未生成 APK，APK SHA 未生成；未操作手机或模拟器；当前 APK 视觉未验证（本轮无界面布局/文案改动）。Robolectric/JVM 证据不能证明真实设备读树延迟、OEM Root/无障碍兼容性或 uiautomator 锁行为，未宣称毫秒级提速。Windows 既有跳过：app 9 项（6 项 POSIX Root supervisor、1 项 POSIX executable bit、2 项 native bitmap），core 1 项（POSIX symlink/dotdot 条件）。Linux/GPU、API33 真机、R8/签名、正式最终回归及远端 CI 留待独立审核流程。

Evidence: `E:\Desktop\AI研究\theta-auto-loop\event-runs\34ea4696-3042-4850-9072-14b836c02c14` (screen-targeted/preflight-final logs, result JSON and XML, validated-source-hashes.json, validation-summary.json).
No test failures occurred. The initial legacy-encoding read was redone with explicit UTF-8. One local remote-ref guard expected exit 1 but Git reports 128 for an absent exact ref; a successful empty for-each-ref confirmed absence, and the diagnostic is preserved in remote-branch-check.log. No source/test relaxation was used.

PR198 remains independently tracked at b679160efe8c660fadacbd414070500a334cf11b, cursor IC_kwDOVkrS_s8AAAABsCfYhQ. Its reviewer-owned picker correction was verified against ancestry, trusted reviewer state and verdict; its original implementation validation was not rebound to the new head. This issue has no PR or review cursor until the existing publisher creates it.
