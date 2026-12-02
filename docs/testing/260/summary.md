实现提交 `c95ef98b80de073186f570d5e26fbdbffbc6fcec`。验证树 `676bc61f5521f315a27c7920497f7cd31f43acd6`。

聊天侧栏支持分组管理、筛选、组内新建和移动会话，保留置顶与日期排序。SQLite v12 增量迁移。删除分组在同一事务中先解除全部归属，保留会话、消息与 revision。最多 50 组，名称最多 48 个 Unicode 码点。

Linux 严格配置缓存完整 preflight 通过。应用测试 1302 项，跳过 0 项。agent-core 测试 788 项，跳过 0 项，复用相同输入的 Gradle 测试缓存。两模块均零失败和错误。双语资源、lint、storage-fixture 源码校验及编译通过。覆盖 v11 迁移、事务删除、修订号、组合分页、命名边界、组内新建、移动和冷启动审批切换。Robolectric API 33 中英文交互通过，已查看英文 360dp 浅色和中文 320dp 深色 1.5 倍字号的抽屉截图，标题、当前筛选和三点入口可见。

Windows 完整预检在较早实现上失败，其中包含 AccessibilityEnhancerStoreTest 的 AtomicFile 替换错误。前轮 Linux 完整预检也记录了 DevicePermissionsTest 超时。原始日志在轮次目录，最终 Windows 静态检查通过。未生成可安装 APK。真机、正式模拟器、R8 及远端 CI 待验证，独立审核待发布。

同一最终源码树首次完整预检在 MarketDownloadTest.cancellationAtFileCreationReturnDeletesOwnedFileBeforeCompleting 失败（期望传输次数为 0），其余 1301 项应用测试通过。保留 full3.log 及 JUnit 原始结果。市场下载代码和用例与 main 一致。
