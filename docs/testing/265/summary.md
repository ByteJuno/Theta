实现提交 `395f25321c66abec4a451c6491c24bbb029a2c20`，验证树 `a6eba3f796d8fc99b0d28c098db824f9b96f68d9`。

「发现扩展」默认使用 ByteJuno/theta-plugins 官方 HTTPS 索引和固定 Ed25519 公钥。启动和默认「已安装」页保持零市场请求。发现页标明当前源，支持保存第三方配置并一键恢复官方源。切换时清除旧索引并使旧确认失效。持久化配置残缺时阻止加载，可手动恢复。

Linux 严格配置缓存完整 preflight 通过。app 1305 项（跳过 0），agent-core 788 项（跳过 0），均零失败和错误。storage-fixture 源码校验与编译、双语资源和 lintDebug 通过。

Windows 应用测试 1305 项，1 个既有 AccessibilityEnhancerStoreTest.unsafeAtomicSidecarsFailClosedAndCannotUndoOptOut 文件替换失败，15 项跳过。市场管理器、发现页、插件页面 36 项全过。桌面端用固定公钥验证了线上 1194 字节索引和 64 字节签名。未生成可安装 APK，无 APK SHA。正式模拟器、真机安装、R8 和远端 CI 待审核流程验证。

已查看同一源码树的 Windows Robolectric API 33 debug 单测渲染。360dp 英文浅色为官方源离线错误和第三方列表，中文深色 1.4 倍字号为第三方下架列表。源标识、配置与刷新控件可见。Compose 操作覆盖配置第三方并恢复官方。
