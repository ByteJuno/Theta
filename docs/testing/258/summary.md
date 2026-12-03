# Issue 258 validation

Implementation commit: `4b9880a3224b322ff1df888056be1f8daab636c4`
Final tree: `bd8920603599c612cca3c810dbcc32a7724d3935`
Base: `34ccf3d941ba1bdd5280c846b655c168d1aaa6f8`
Branch: `auto/258-virtual-display`

- Implemented supervised Root virtual display transport/daemon, display-specific input and ImageReader capture, secondary accessibility tree, session lifecycle, atomic default-off preference and bilingual settings.
- Full Linux preflight passed on tree `e3fbe8f751d748bbdba1f4240138a597afe5c45c` in 574.97s: app 1353 passed, agent-core 789 passed, 0 skipped/failures/errors. These were fresh executions after latest main integration.
- Final delta is bounded RGBA row copy plus its regression. On final tree `bd8920603599c612cca3c810dbcc32a7724d3935`, preflight --quick (compile/resource/lint/storage fixture) and 20 targeted VirtualDisplay/RootSupervisor tests passed in 220.19s, 0 skips. Full suite not rerun after that delta; unchanged evidence is retained with original binding.
- Final lint 0 errors / 171 warnings; bilingual resources 1209 keys; strict configuration cache stored. Real POSIX supervisor test verifies stdin reaches child and EOF produces cleanup receipt.
- Native Robolectric API33 screenshots inspected: virtual-en-light.png (360dp, light) SHA256 `9557b3ca7e798723c5eb960c31548826ce11a13be0b4cac648df81fb471ec6cf`; virtual-zh-dark-large.png (320dp, dark, fontScale 1.6) SHA256 `3f140505760a2c11e42d28312dc3355d45cfc3b454d6bbd4cda98b29b2706ec5`. Final screenshots match the previously inspected frames byte-for-byte. These are component fixtures, not app APK/device acceptance.
- APK SHA256: not generated.
- 未生成 APK；未操作手机或模拟器。Robolectric API33 渲染仅覆盖新增区块英文浅色 360dp 和中文深色 320dp/1.6 字号；未验收实际 Root 授权、Android13–16/厂商 ROM 反射与注入、后台应用启动/输入、进程被杀后的系统清理、R8/paired-keep-size 或完整设备回归。疑似保护黑帧是启发式标记，不能证明 FLAG_SECURE。独立远端 CI 与正式模拟器回归待审核端执行。
- Preserved failures: trailing-lambda constructor compile compatibility, recycled Robolectric window fixture, Windows unchanged AtomicFile replacement test, first merge invocation identity failure. No assertion removal, timeout increase or new skip.
- Raw evidence: `E:\Desktop\AI研究\theta-auto-loop\event-runs\edae2ec5-fa3e-4656-b250-2590a21a47fa`; full `main-preflight.log`, `preflight-evidence-virtual258-preflight-a8TmvK`; final `focused.log`, `focused-evidence-virtual258-focused-n6NXpF`.
