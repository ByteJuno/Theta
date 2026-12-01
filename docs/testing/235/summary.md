# Issue 235 — official declarative themes

Implementation commit: `2ec108bab97155da96d58e9ab681218fa26f29ca`
Tested source tree: `f919c8aa3a9a9381c56a4b7aef059d0c9bf7045b`
Base: `62a97f4de7fa870245ea227a0b74bb8a80b845df`; branch: `auto/235-official-themes`.

Resumed preserved implementation `4a714f031062a4c49c63f014bb3e46b77c5afb08` after its PR-capacity wait. Fetched origin and merged current main without conflicts; the merge stayed uncommitted until full preflight passed. Commit tree exactly matches the tested tree. No testing summary was committed by the writer.

Warm Paper, Emerald Mist and Midnight Ink are a separate schema-1/API-1 data plugin, with bilingual build/install/fork instructions. Host runtime code, resources and dependencies are unchanged relative to main. Gradle `packageOfficialThemes` creates the installable ZIP; the existing app-test entry point depends on two independent deterministic archive tasks. ZIP SHA-256: `93f16a171ce4e20074ac9d09ed6e60e7d479422c292b0e2d0053d9211fce28d5` (5171 bytes). APK: not generated.

## Current implementation validation

- Full `python scripts/preflight.py` passed in 326.0s with `--configuration-cache --configuration-cache-problems=fail`. App: 1,177 tests, 1,168 passed, 9 skipped, 0 failures/errors. All five official-theme tests passed.
- Platform skips: one POSIX execute-bit test, six RootSupervisor tests and two native ScreenCapture tests. No assertions removed or timeouts enlarged.
- `:agent-core:test` and `:samples:storage-fixture:compileDebugKotlin` were UP-TO-DATE with unchanged source inputs; no fresh execution claimed. Storage fixture source verification passed. UI resource verification: 1,008 English/Chinese keys. Lint: 0 errors, 138 warnings.
- Two real Gradle ZIPs match byte-for-byte, and all four payload files match committed Git blobs. Fixed ordering/timestamps/permissions, stored ZIP entries and LF source payloads preserve deterministic packaging. Every theme passes the real parser and both light/dark host contrast checks, including primary on user bubbles/error containers, while preserving host safety colors.
- Actual ZIP consent/staging/install/cold restore/disable-enable checks pass. Current host theme chooser selections, chat rendering and send callbacks pass.
- Eight fresh native Robolectric API33 screenshots inspected: all three themes plus chooser in English/light/360dp and Chinese/dark/320dp/fontScale 1.6. Text wraps, theme presentation is distinct and send controls remain usable with 48dp touch bounds. Chooser is scrollable; screenshots show the selected row in its current viewport. `render-evidence.json` binds image hashes, this source commit/tree and the ZIP. Old screenshots are not used as current-head evidence.

## Preserved earlier evidence

Previous implementation's 294.2s preflight and 19.1s final-LF-ZIP tests remain in run `de313335-95c5-4fae-b12e-c9c7e138c25c`. That run also preserves the initial Gradle charset setter and icon visual-vs-touch-bound assertion failures, corrected before its implementation commit. This continuation's first merge command lacked a committer identity and made no changes; retry used command-local ByteJuno identity. The current full preflight passed on its first attempt.

## Limits and continuation

未生成验收 APK，未操作手机或模拟器。视觉证据仅为当前源码树的 Robolectric API33 原生渲染，不能替代设备验收。9 项平台测试跳过；agent-core 与 storage-fixture 编译为 UP-TO-DATE，不记作重新执行。远端 CI/paired-keep-size、R8、签名及审核端最终模拟器回归仍待完成。

Current remote capacity check found only tracked PR #239 open, leaving one of MAX_OPEN=2 slots available; #235 remains OPEN/auto with Depends-on: none and no existing remote branch/PR. PR239's RETURN cursor and validation remain separate. The earlier capacity wait is resolved; the publisher must fetch/check main, remote branch and capacity again, write the unique issue summary, then publish. Independent review owns CI, final regression and merge. No writer push, PR creation, device operation, protected-file edit or scheduler creation occurred.
