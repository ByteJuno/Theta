实现提交：c4393a9f40d9fe462fd77975e1647fede58ea83e。

设置首页按偏好与设备诊断分组，Material 3 采用分段色调卡片，Hyper 沿用整卡与折叠标题。统一服务商默认模型、记忆、定时任务、MCP 与人设空状态等入口。工具规则按需展开，保留拒绝、最低风险等级和全自动二次确认。外观页即时预览主题气泡与宿主警示色。

最终源码在 Linux 通过完整严格预检，测试汇总 2085 项零失败。Robolectric API 33 检查中文小屏大字体设置首页、英文浅色 Material 3 和深色 Hyper 预览。Windows 首次全量预检有一项 AtomicFile 替换失败，该用例在 Linux 已通过。未生成可安装 APK，其他页面整页视觉、真机、正式模拟器回归和远端 CI 待验证。

Linux 完整预检耗时 7 分 58 秒。双语资源、lint、storage-fixture 编译及 agent-core 与 app 单测门禁全部成功。最终 JUnit 中 SettingsIntegrationScreenTest 17 项、MemoryScreenTest 3 项全部执行通过，AccessibilityEnhancerStoreTest 7 项全部执行通过。中文 320dp、1.6 倍字号首页的首两行间距为 2dp，截图中可见行标题完整。两张英文预览均显示气泡、助手文字、警示和主色操作。
