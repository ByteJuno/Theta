# Issue 194 validation

Implementation SHA: `09b6b34a4bcada4a63b5bb71796a5f804f999def`
Tested tree: `2c028ca89b2c6ff083e0760cd6459ff8083bc226`
Base/main included: `3e4e03e4d18a360870d27ac526b6affb7204611d`.

Adds a single queued draft per session, safe stop-and-send, copy actions, inline edit/resend and non-destructive replay-prefix forks. Input stays in the durable composer until actual admission; approval/pause/failure/unknown recovery gates hold the queue. Fork import commits history and fresh recovery identity together, preserves tool/replay order, copies scoped image/document/result roots, and never changes original invocation records or approval receipts. Regenerating a final answer keeps preceding tool results without reexecuting imported calls.

`python scripts/preflight.py` passed in 207.17s with strict configuration cache and no build cache. App: 1061 tests, 0 failures/errors, 9 skips. Core: 739 tests, 0 failures/errors, 1 skip (executed in first preflight; unchanged core inputs correctly UP-TO-DATE on final run). All 12 new tests passed: 9 owner regressions, 2 Compose interaction/layout tests and 1 content-ownership test. Lint: 0 errors, 115 warnings. UI resources: 812 paired keys. Storage fixture source verification and Kotlin compile passed (compile UP-TO-DATE). Source hashes unchanged across final validation and commit; no protected files or dependency changes.

Skipped: app 6 POSIX Root supervisor cases, 1 POSIX executable-bit case, 2 native bitmap cases; core 1 POSIX symlink/dotdot case. Windows native-loader failure from Unicode temp paths and JVM crash logs are retained. Final preflight uses the previously established external ASCII temp init script; no assertions, timeouts or test selection were relaxed. Early UI resource-scanner and UI harness failures, and intermediate idle-state test failure, are retained; inline editor and admission-aware assertions passed in final full suite.

未生成 APK（APK SHA 未生成）；未操作手机或模拟器，当前构建视觉未验证。Compose/Robolectric 验证英文常规字号浅色及中文 320dp、2 倍字号深色的就地编辑、排队、停止发送和取消入口语义/交互，不等于当前 APK 截图或真实触摸验收。真实服务商、进程重启、OEM/API33 设备、R8/签名、远端 CI 和正式最终回归留待独立审核端。队列每会话单条，当前应用生命周期内排队，进程重启只恢复原草稿且不自动发送；暂停/失败/审批后保持挂起。重新生成保留选定助手消息之前的完整工具结果，但模型新生成的调用仍按原审批策略执行，不能保证外部副作用 exactly-once。

Raw evidence (not committed): `E:\Desktop\AI研究\theta-auto-loop\event-runs\d736bc42-2ee2-4f8d-a54f-597b26efb07a` and `validation-issue11/issue194-d736bc42-*`. Publication and independent review are pending; this writer did not push/create a PR or commit this summary.
