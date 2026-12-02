# Issue #244 验证摘要

- 实现源码提交：`21aac5e12659ed9d5d9c18fe9cf67acda48f1692`；分支 `auto/244-accessibility-enhancer`。
- 父提交/远端 PR #266 head：`da1b64adb10a67d18998817b5d737000488bdce7`；已包含最新 main `436c2624245637f0b263bb7c37885da6d188dc6a`。最终检查前及提交前 fetch，远端未前进，无需合并。
- 处理 RETURN `IC_kwDOVkrS_s8AAAABtiADLw`：页面协程取消后手动重绑 2 秒内收尾，恢复前重读保留其他服务；连接回调代次识别新连接、等待上限 1500ms；系统 AtomicFile 保存偏好并保留原格式、默认关闭、即时停止和安全路径门禁。自动路径不新增 su。
- 本轮只提交 9 个实现/测试文件；不提交此摘要，不推送/建 PR，不改保护文件、宿主或布局，不新增依赖。

## 实际检查
- 完整 `python scripts/preflight.py` 通过，331.7 秒，严格 `--configuration-cache --configuration-cache-problems=fail`，缓存复用。
- app 新执行 1295 项：1280 通过、15 跳过、0 失败/错误。新增 6 个回归；Windows 跳过含原有 9 项和 POSIX AtomicFile 限制的 6 项。
- agent-core:test 为 UP-TO-DATE；复用 786 项报告（785 通过、1 跳过），未声明重新执行。
- verifyUiResources、lintDebug、storage-fixture 源验证/编译通过或 UP-TO-DATE；git diff --check 通过。
- 既有 osaka-lab → gpu → gpu-test.sh 入口仅执行 Linux JVM 定向检查：最终 47 项、失败 0、GRADLE_EXIT=0，178.2 秒；该简要回执未单列跳过数。覆盖 AccessibilityEnhanc*、DevicePermissionsTest、ScreenControllerTest，包括 Windows 限制的 6 项、取消/延迟重连、权限与中英 UI 交互。
- Linux 归档和最终本地 preflight 的 9 个变更文件 SHA256 完全相同；原始日志、归档、清单与结果均在本轮输出目录，不入 Git。

## 失败与限制
- 首次 Windows 定向 41 项有 4 个存储失败；首次完整 preflight 另有 2 个 Root/UI 持久化失败。根因是平台 AtomicFile 的 File.renameTo 使用 POSIX 覆盖语义，而 Windows 不支持。只明确限定这 6 项为 Linux 验证，未删除断言；Linux 定向检查成功。
- 首次 Linux 检查因 Windows CRLF gradlew exit 127、0 项；后续归档采用未修改 Git HEAD:gradlew 的 LF 字节后成功。仓库受保护 wrapper 未改。一次启动脚本缺失 subprocess 导入在运行前失败，随后使用同一源码归档重试；证据保留。
- APK 未生成，无 APK SHA；未操作手机或模拟器。当前提交视觉未验证，没有新的人工截图检查，旧 Robolectric 图片不迁移；本轮未改 UI 布局，交互测试属于源码/JVM证据。
- 真实 OEM 重绑、开机/覆盖升级广播、Root 管理器、最终模拟器回归、当前 head CI、R8、实体断电仍未验证，由独立审核端继续。
- SettingsProvider 无跨进程 CAS；进程内 Mutex 和恢复前重读不承诺跨应用并发写的原子性。NonCancellable 只保护协程取消，不能保证进程被系统杀死后继续执行。
- 已核对 Android13 AOSP AtomicFile；平台成熟实现不增加依赖。新证据绑定完整实现 SHA；旧 CI 和视觉证据不迁移。

## 第二轮审核修复

- 基于 `56d8e492133987b09b66e36c51a6bd98d97bd25b`，与上述实现提交相比仅摘要不同，采信原有适用测试证据。
- GPU 界面探针复现撤销增强权限后关闭保存失败的死路，当前进程已停止但磁盘仍为 true，开关与重试按钮数量均为 0，首次 1 项测试失败。修复为共享待保存状态及中英文关闭重试按钮，页面重建后仍可重试。
- 首次修复定向检查 18 项、失败 0。最终代码运行 `AccessibilityOptOutProbe`、`AccessibilityEnhancerStoreTest`、`AccessibilityEnhancementUiTest`、`AccessibilityEnhancementRootTest`、`DevicePermissionsTest`，GPU 回执为 GRADLE_EXIT=0，22 项、失败 0。探针确认页面重建后有 1 个重试按钮，点击后磁盘为 false 且待保存状态清除。探针和原始输出不入 Git。
- 中英文 18 个资源键成对，git diff --check 通过。当前修复视觉未验证，待测场景为保存失败后的重试按钮及中英文小屏大字体布局。最终提交的模拟器回归由外层脚本执行。
