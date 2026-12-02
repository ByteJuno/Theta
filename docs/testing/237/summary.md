# Issue #237 notification history validation

## Third review: expanded notification title

On reviewed head `d9e5f7ec6bf038ee83da6a4034c58e5a6745bda5`, an API 33 Robolectric probe posted a BigTextStyle notification, then updated it under the same key. Changing only the expanded title from “Tracking reference” to “Verification code” left the synthetic alphanumeric code in the tool output (expected 0 entries, got 1). With the expanded title checked before admission, the control returned 1 entry and the sensitive update returned 0. The probe and all five NotificationAndroidTest cases passed on the GPU test host. No APK or device was used for this check.

## PR #253 disable persistence retry

Implementation commit `48de2d2c87e4845b6600fc450fef5dfaf907ec52`, tree `0010a08966eb020daf66c590ed3d9cd51fe28d2d`, reviewed parent `2574fcd225139c5ad2647f28b111ba05416a6b23`, main `5d364f0d5ea023871bfd3bb50cb96e2eb0aae956`.

On the parent, a fault injected into the first disable write left the DataStore value true. The cache was empty and the tool was blocked, but Compose had no retry action. The failed regression XML and log are preserved in `E:\Desktop\AI研究\theta-auto-loop\event-runs\d6479fe9-4a6b-4462-889f-0e9d87044936`.

On this tree the same regression exercised the retry, recorded exactly two false writes, verified blocked tool access during both write callbacks, then reopened the same real DataStore under a new scope and verified the tool remained unavailable. The failed write was injected at the persistence boundary. System settings revocation was exercised only through the UI callback and settings intent tests.

Strict preflight passed in 381.3s. App tests: 1228 passed, 9 skipped, zero failures or errors. All 14 notification and host startup checks passed. 1035 paired UI keys passed. Lint: 0 errors, 142 warnings. Agent core tests and storage fixture compilation were UP-TO-DATE.

Robolectric native API 33 screenshots `en-light-disable.png` and `zh-dark-disable.png` in the run directory show the failed disable state in Device Permissions on this tree. At 360dp and 1.6x font, the restart warning and both actions wrap visibly in English light and Chinese dark. The build under test was the debug unit-test target. No installable APK generated or device operated. Actual Android/OEM revocation, live deliveries, remote CI and final independent regression remain pending.

## Prior validation and original failure evidence

# Issue #237 notification history validation

## PR #253 RETURN repair

Implementation commit `3c82926c288896914de066f6411477a8bebf51a5`, tested tree `66303a4853d3c3c82882fa532ab8947de9b5697e`, reviewed parent `0ec67582c2fe679f89f04e95e63a47c576956323`, main `5d364f0d5ea023871bfd3bb50cb96e2eb0aae956`.

The listener now checks the length and sensitivity of title, ordinary text and expanded text before selecting the displayed body. A rejected update evicts the previous record under the same notification key. The process-wide runtime uses the existing AndroidX DataStore with the original non-backup one-byte file. Missing, corrupt or unreadable preferences default to off. Enabling still requires a successful update. Disabling clears the process cache before persistence. An I/O failure while disabling can leave the previously persisted bit on disk; the UI reports save failure and the current process remains disabled.

The new tool regression failed on the reviewed code (expected zero, got one for android.text) and passed on this implementation. The same test covers rejected updates in each field, oversize payloads, same-key eviction, and the positive expanded-text path. Cold reopen tests verify off/on data, corrupt-file recovery and the one-byte format. Raw failure, Gradle log and focused XML are in `E:\Desktop\AI研究\theta-auto-loop\event-runs\7642188b-e420-422a-b404-6a27ea39bbe2`.

Full strict preflight passed in 384.75 seconds. App ran 1,236 tests: 1,227 passed, 9 skipped, zero failures/errors. The notification and host startup suites are included (13/13 passed). 1,032 bilingual keys verified; lint reported 0 errors and 142 warnings. Core tests and storage fixture compilation were UP-TO-DATE. Configuration cache reused; precommit static and diff checks passed.

No APK generated. 视觉未验证。No phone or emulator operated. Live notification delivery, system/OEM redaction, new-head CI, and final independent regression/merge remain unverified. Filtering uses visible signals and cannot identify every secret.

## Earlier implementation evidence (original commit only)

# Issue #237 notification history validation

Implementation commit: `eebdfae18fd988e536774855a2ecb57c4426af76`
Tested tree: `0ee223ba9165a4952b2e2b8b4b455a9703305d43`
Base: `5d364f0d5ea023871bfd3bb50cb96e2eb0aae956`
Branch: `auto/237-notification-reader`

Implemented a default-OFF, double opt-in notification listener and host/notifications_recent READ tool. A process-local, synchronized ring holds at most 100 entries with bounded text. It excludes self, ongoing/foreground/media/call, SECRET, supplied sensitive/redacted extras, oversize/malformed and common OTP content. A sensitive replacement removes the old public entry. Toggle-off, clearing, access revocation and service disconnect wipe the cache. Only the enable bit is atomically persisted in noBackupFilesDir. Connecting/enabling never imports earlier active notifications. Removed notifications are removed from the recent buffer. Device Permissions contains bilingual system status, settings fallback, opt-in notice and clear action; builtin title is localized. No new dependencies or protected-file edits.

Full preflight passed in 320.79s with strict configuration cache. App freshly executed: 1235 total, 1226 passed, 9 skipped, zero failures/errors. Focused notification + HostToolStartupTest: 12/12 passed. Core: UP-TO-DATE, unchanged inputs; reused 785 passed / 1 skipped, no fresh core run claimed. UI resources: 1032 paired keys. lintDebug: 0 errors, 142 warnings, none located in the new notification package. Storage fixture source verifier passed and compileDebugKotlin was UP-TO-DATE. Final static preflight and git diff --check passed before commit. No APK generated; APK SHA not available.

Tests cover double gate before extraction, permission loss, bounded eviction and Unicode truncation, query/package/limit validation, sensitive/ongoing/SECRET/own/media filtering, concurrent disable/admission, failed persistence gating, explicit clearing, real service callbacks, settings fallback, atomic preference reload, untrusted tool envelope, production catalog freezing, bilingual 360dp/1.6x font controls, dark/light states and disabled actions.

Failures retained under `E:\Desktop\AI研究\theta-auto-loop\event-runs\f461bfea-af9f-4c06-8b29-2d61f22f4741`: initial Kotlin CharSequence nullable fallback and Android test constructor errors corrected; focused preference replacement failure fixed by reusing the host's fsync + atomic move pattern; duplicate Chinese status lookup corrected. No assertions removed, timeouts extended or device success inferred. Child validation environment removed inherited _JAVA_OPTIONS banner while retaining the ASCII TEMP/TMP directory; no persistent environment change.

Limitations: 视觉未验证：本轮没有当前构建截图或 APK；Compose 小屏/大字体语义与交互测试不等于视觉验收。未操作手机或模拟器；真实通知投递、系统授权撤销、Android 15+ / OEM 脱敏、API33 设备、R8、CI 和独立最终回归待审核端验证。公共 SDK 不暴露隐藏的 Ranking.hasSensitiveContent；已过滤公开可见标记和常见验证码，但不承诺识别所有秘密信息，保守数字过滤可能丢弃普通通知。读取结果会进入现有非备份聊天历史并可能发送给所选模型；清空通知缓存不删除聊天。

Public API basis: https://github.com/aosp-mirror/platform_frameworks_base/blob/android-16.0.0_r1/core/java/android/service/notification/NotificationListenerService.java (Ranking.hasSensitiveContent is @SystemApi/@hide). Public API 37 android.jar was also inspected. No hidden-API/reflection bypass in production. Independent reviewer owns CI, final emulator regression and merge. Writer did not push or create a PR.
