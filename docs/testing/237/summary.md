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
