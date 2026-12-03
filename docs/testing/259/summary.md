# Issue 259 validation

Implementation SHA `391a0fb00e8ee3d9cb2c7d4e9a9b5a1856438c07`

Tested tree `1321cc4992e528cb8459cb95656df1470b03dd30` on main `e6a8ffc6f0ad2cc7d4690d3a746d6f990b88da1e`.

Full preflight passed on the merged tree. The app suite executed 1,419 tests. The agent-core suite reused cached results for 792 tests. Both suites report zero failures, errors and skips. The strict configuration cache was enabled. Storage fixture checks and verification of 1,248 bilingual resource keys passed. Lint reported 0 errors, 176 warnings and 1 hint. A second full preflight on the same checkout returned PREFLIGHT OK with up-to-date test tasks. Windows static preflight passed immediately before commit.

Six API 33 Robolectric component renders for English light and Chinese dark large-font settings and preview matched the previously inspected images byte-for-byte. No host APK was generated and no device was operated. Real Shizuku authorization, UserService binding, Android 15 QPR2/16 and OEM restrictions, actual input and pixels, task takeover, power and frame rate remain unverified. CI, paired-keep-size, R8 and independent final regression remain pending.
