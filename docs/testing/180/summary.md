# Issue 180 validation

## Seventh review correction

Reviewed PR head: `1f98bb236a457e7686e9b89820b10d2ad145a275`.
Reviewer implementation SHA: `f09c4956864741d57084bffdbc6e2b1b9ffb7fed`.

A new GPU probe reproduced silent loss of a camera result after expanding quick entry into full chat and recreating MainActivity: Android's result registry accepted the result, but the expanded route retained zero images with no error; the ordinary-launch control retained one image. The original probe run had 2 tests / 1 failure. The fix saves the full-chat route identity and separately saves whether its navigation request has been handled, preserving pending picker callbacks without overriding later navigation during recreation.

Added permanent regressions cover both camera-result paths and plugin navigation surviving recreation while a subsequent explicit expansion still returns to chat. GPU `:app:testDebugUnitTest --tests '*QuickEntryActivityTest*' --tests '*ExpandedPickerRestoreProbe*'` passed all 18 cases (16 permanent Activity tests and 2 untracked probes), `GRADLE_EXIT=0`; both probe paths received exactly one image without an error. An intermediate validation failed during the build with zero executed tests; the new non-UI saved-state key was moved into QuickEntryContract before the successful run. No existing assertions, deadlines or skips changed. Probes and raw test output remain outside Git.

This focused result covers the reviewer implementation above. The earlier full preflight below remains bound to its original implementation, not reassigned to this correction. 未生成 APK，当前 APK 视觉未验证；最终提交的完整回归仍由外层脚本执行。

## Writer implementation evidence

Implementation SHA: `344a71f40dff04b13c8e9b282399c34e9484e3ad`.
Tested tree: `90913ee71f90e6bf1cab57268afcfe07241dd764`.
Sixth RETURN source head: `9cc3036479a4b4e8f24700b9fc8800bb66a4fbe3`.
Latest fetched main: `cafd4c64c4a23a14c61eb8fd7a70ba956b0bcde2`.
APK / SHA-256: not generated.

The sixth RETURN fixes durable standalone capture recovery visibility and failed-share full-chat navigation. Recovery projection uses existing ledger records and existing explicit user decisions in the owning session, never inventing a model turn or exit. Full chat preserves the failed share Activity, URI grant and request identity with explicit return/retry/dismiss; unavailable-target navigation remains blocked. Two added permanent regressions cover real RUNNING capture SQLite snapshot/cold initialization, UI recovery controls, persistent isolation, subsequent capture/deletion, and 32,000-character draft import rejection, expansion, return/recreation and explicit retry. Existing regression assertions and production deadlines remain intact.

Validation for implementation 344a71f40dff04b13c8e9b282399c34e9484e3ad: full `python scripts/preflight.py` passed in 205.0s with --configuration-cache --configuration-cache-problems=fail --no-build-cache; configuration cache reused. App: 1038 tests, 1029 passed / 9 skipped, zero failures/errors. Core: UP-TO-DATE, reusing 738 tests (737 passed / 1 skipped) on unchanged inputs, not a fresh run. Resources: 797 English/Chinese keys. Lint: 0 errors / 115 warnings. Storage fixture source validation passed; compile UP-TO-DATE. GPU host gpu: 74 related cases passed on tree 80d38cf0115b1f36e54dd89b3753af03aecf4d1a in 139.4s; after the LocalActivity-only lint correction, all 13 Activity cases passed on final tree 90913ee71f90e6bf1cab57268afcfe07241dd764 in 101.2s. No previous-head CI rebound.

Current reviewer failures retained outside Git in reviewer-verdict.json/log, bound to 9cc3036479a4b4e8f24700b9fc8800bb66a4fbe3: QuickCaptureRecoveryProbe reported pending=1, visibleRecoveries=0, visibleRecords=0 and blocked capture/deletion until a direct recovery API call. FailedShareExpandProbe reported expandStarted=null, finishing=false, importRetried=true with 32,000-character draft unchanged. Both probes failed; none was committed. Previous fifth RETURN VERIFY_S1_EXIT=1/signature-skip evidence remains in the historical summary below.

This round also preserves unsuccessful candidate attempts: targeted-r1 resource PSI check rejected non-UI constants in new Composable files; constants moved into the existing contract. targeted-r2 exposed Windows file-range locks when copying live SQLite bytes, fixed by SQLite VACUUM INTO while the real backend waits. targeted-r3 exposed a missing wait for UI projection after durable recovery, corrected using the existing five-second bound. r2/r3 workers also reported OOM while two resized Activities remained resumed; the fixture now follows real pause/stop before full-chat launch, with unchanged heap/timeout. The isolated oversize test then passed. targeted-r4 caught restoration suppressing the existing parser-timeout retry; suppression is now limited to an explicitly expanded failed share, preserving the old regression. First full preflight completed 1038 app tests without failure but failed lint on LocalContext-to-Activity cast; LocalActivity corrected it and final full preflight passed. All logs/XML remain outside Git. No probe, raw evidence or docs/testing summary was committed by the writer.

未生成 APK（APK SHA 未生成）；未操作手机或模拟器，当前 APK 视觉未验证。Robolectric Compose 语义/点击与 SQLite 快照冷恢复属于 JVM 证据，不等于真实进程死亡、Android 任务栈或设备验收。待审核端验证失败分享展开/返回/放弃在小屏、大字体、中英文及明暗主题下的当前 APK 渲染，URI 授权、系统旋转/进程回收、QS/默认助手、IME/合成器、OEM/Root/无障碍、API33 真机、R8/签名及 S1/S2 最终回归。新实现 SHA 的远端 CI 尚未运行，未复用旧 head CI。

Evidence: `E:\Desktop\AI研究\theta-auto-loop\event-runs\eddfe18e-14e0-4376-9d47-dbd470213fff`.

## Preserved historical evidence (bound to original heads)

# Issue 180 validation

Implementation SHA: `81ebea60a60642d661c5591e35f31ad5fe625a30`.
Tested tree: `80dcff8a03194704d6f071c2e0ff7611a5ace9d6`.
Fifth RETURN source head: `8d8ebc2b3b3355f89c20443972f0e8d7ef7432c5`.
Latest fetched main: `cafd4c64c4a23a14c61eb8fd7a70ba956b0bcde2`.
APK / SHA-256: not generated.

This RETURN fixes a regression test scheduling race, not production sharing logic. The original GPU full-regression XML records QuickEntryActivityTest.deletedSessionCannotReplayShareFromStateSavedBeforeImport failing at line 148: assertNull(entry_session) saw an already-selected session. The failure happened before deletion or replay assertions. Robolectric PAUSED mode does not stop ChatSessionOwner.open on Dispatchers.IO. The test now holds the existing owner's operation gate while saving state, retaining the null target/unconsumed assertions and adding no-receipt/empty-draft checks. Releasing the gate permits the real import and durable receipt. Both save-before-import and new save-after-import scenarios delete the session, restore the actual Activity, and verify failure feedback, unchanged current session, original receipt ownership, empty memory/SQLite drafts and zero accepted messages. No production code, deadlines, existing assertions, test skips or protected files changed.

Validation for implementation 81ebea60a60642d661c5591e35f31ad5fe625a30: full `python scripts/preflight.py` passed in 212.2s with --configuration-cache --configuration-cache-problems=fail --no-build-cache (configuration cache stored). App: 1036 tests freshly executed, 1027 passed, 9 skipped, zero failures/errors. Core: :agent-core:test UP-TO-DATE; unchanged core inputs reuse the previous 738-test result (737 passed, 1 skipped), not a fresh core run. Resources: 794 English/Chinese keys. Lint: 0 errors / 115 warnings. Storage fixture source validation passed and compilation was UP-TO-DATE. GPU host gpu: all 11 QuickEntryActivityTest cases passed in 99.5s, GRADLE_EXIT=0 on the exact candidate tree. Source remained unchanged during validation. No need to merge: current remote PR branch and origin/main are already ancestors.

Original failure evidence retained outside Git: reviewer-failed.xml and reviewer-regression.log from GPU run 20261129-032722, exactly bound to source 8d8ebc2b3b3355f89c20443972f0e8d7ef7432c5. The previous head's app suite ran 1035 tests with one failed precondition, VERIFY_S1_EXIT=1 after 334s; signatures were skipped. reviewer-verdict.json records code review merge recommendation before this final regression failure; it is not final approval and is not rebound to this implementation.

未生成 APK（APK SHA 未生成），未操作手机或模拟器。本轮只改测试，未新增界面变化；当前 APK 视觉仍未验证。GPU 主机 JVM 测试不等于设备验收。真实 URI 授权/解析子进程、系统旋转/进程死亡、QS/默认助手、IME/合成器、OEM/Root/无障碍、API33 真机、R8/签名及 S1/S2 最终回归交独立审核端；新提交的远端 CI 尚未运行，不复用旧 head CI。

Evidence: `E:\Desktop\AI研究\theta-auto-loop\event-runs\cf7e16f6-ecd2-4de5-a843-f1632b47e496`.

## Preserved historical evidence (bound to the original heads)

# Issue 180 validation

Implementation SHA: `be9503edcc93e614f6f303fa5b0e3dced7ff3060`.
Tested tree: `7be80312ba26e87df4e86174c383e31e2b11c68a`.
Fourth RETURN source head: `e6035e0266cfbe0324e17a8190cb5c363a2b7a6f`.
Latest fetched main: `cafd4c64c4a23a14c61eb8fd7a70ba956b0bcde2`.
Remote PR branch and main are included; no reviewer additions or conflicts needed integration.
APK / SHA-256: not generated.

Fourth RETURN repairs: short-lived database-local identity reservations coordinate real ChatSessionOwner.send validation with shared imports. Reservations contain no content and release in finally; no database lock is held across configuration or media IO. The share transaction rejects a reserved/consumed source without a success receipt. A share committed before send admission atomically retires its replaced source identity, preventing stale snapshot admission. New edits survive old consumption. Restored pending and completed shares select the saved/durable target before import and success; expansion refocuses it. Busy different sessions show bilingual failure with a retry action inside the scrollable feedback area, preserving the same request.

Full `python scripts/preflight.py` passed in 194.6s with --configuration-cache --configuration-cache-problems=fail --no-build-cache. App: 1035 tests, 1026 passed, 9 skipped. Core: 738 tests, 737 passed, 1 skipped. Zero failures/errors. Resources: 794 English/Chinese keys. Lint: 0 errors / 115 warnings. Storage fixture source validation and Kotlin compilation passed. Configuration cache reused. Final candidate source remained unchanged throughout this successful validation.

GPU host gpu: 71 targeted tests, zero failures, GRADLE_EXIT=0 in 138.7s. Includes all entry tests, ChatScreenStateTest, HostUiLifetimeTest and SharedImportPersistenceTest. Eight new methods cover send validation/share ordering, failed-send release/retry, new edits surviving old send receipts, share-before-admission stale-send rejection, reservations across store instances with retirement surviving reopen, pending/completed share restoration after session switch, expansion target and busy-session error/retry. The retry Activity test inspects the real Compose semantics, scrolls, invokes the button action, verifies database/memory agreement and confirms the retry action disappears. Small English/light and Chinese/large-font/dark layout tests remain passing. This is JVM layout/interaction evidence, not APK pixel acceptance.

Historical fourth-RETURN reviewer failures are retained in reviewer-verdict.json/log: SharedSendOrderingProbe (1 test/1 failure, accepted=1 and already submitted|incoming remained in memory/SQLite); SharedRestoredSessionProbe (1 test/1 failure, ready=true with empty visible draft and content in another session). They were observed on e6035e0266cfbe0324e17a8190cb5c363a2b7a6f, not the implementation above.

This round's failures are also preserved outside Git. targeted-r1 failed test compilation due to a wrong NoAuthCredentials import, then corrected. First full preflight: one core assertion failed because inherited JAVA_TOOL_OPTIONS printed a startup banner before actual BLOCKED; app failed because saveInstanceState left Activity lifecycle CREATED before Compose inspection. Correcting lifecycle exposed Espresso drain-until-idle looping in the resized Robolectric window: GPU r2 reported OutOfMemoryError in ShadowLineBreaker; Windows test workers exited with the corresponding heap failure/connection reset. The bounded semantic-tree approach already used by QuickEntryLayoutTest, explicit scrolling and Compose test-clock advancement now verify the same actual retry button and all original state assertions. Retry attempts r1/r2/r3 preserve worker exit, missing lazy item and stale recomposition evidence; retry-ui-r4 passes. No production deadline or heap limit was increased, no assertion or regression was removed, and no new test is skipped. External validation configuration limits ASCII TEMP/JAVA_TOOL_OPTIONS to app test JVMs; core child output remains unchanged. Successful final preflight and GPU result supersede these failed candidate-tree runs.

Previous three RETURN rounds remain recorded in event-runs/ba576409-e135-44f1-89c5-358351b23f95, 92482850-e16a-4f6c-a1c7-cde6d935105b, 74a6af2b-8bf0-4a57-890e-06c6b42082a7 and initial 1167015e-00a3-4ef6-869a-bb7e555d03fa. Their unique summary history preserves service-binding harness errors, legacy-schema fixtures, CRLF scratch launch failure, two earlier import/receipt/capacity failures and third-RETURN three failing probes (consumed-text resurrection and capture overflow), plus Windows ICU Unicode-temp-path failure. Prior results remain bound to their original heads. No Probe, raw logs, XML, APK or docs/testing summary was committed by the writer.

未生成 APK（APK SHA 未生成），未操作手机或模拟器，视觉未验证。Robolectric Activity/Compose 语义与 GPU 主机 JVM 测试不能替代当前 APK 像素、真实 URI 授权/解析子进程、系统旋转/进程死亡、QS/默认助手或输入法/合成器验收。OEM/Root/无障碍、API33 真机、R8/签名和 S1/S2 最终回归仍由独立审核端执行；本实现 SHA 的远端 CI 尚未运行，未复用旧 head 的 CI。

Evidence: `E:\Desktop\AI研究\theta-auto-loop\event-runs\9acce4b4-3e80-4bae-8969-5edf39cabbad`.
