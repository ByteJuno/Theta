实现提交 ba7f3f40b0cbd42df26f1517545d2aa71c4a1756
源码树 236d906fd796f2d0393e0baa737a98340c0a4f4c
主线 10c314a9c5fcc17f10d469595cf9325a61b9c227

插件页沿用「已安装 / 全部」默认入口，四个筛选项使用可换行的无描边选项卡。四项环境能力分别显示文本状态，保留未验证状态、恢复横幅、卸载和诊断操作。空清单复用公共设置模板。

调整内置 Material 3 和 Hyper 深浅色表面、分隔、禁用内容与警示容器。新增语义对比度矩阵，验证插件页选中态及环境状态的读屏分组。完整 preflight 通过，覆盖应用与核心单测、双语资源、lint 和 storage-fixture。英文浅色 360dp 与中文深色 320dp、1.6 倍字号已检查实际渲染。

定向 21 项通过。完整检查统计 {"app": {"tests": 1315, "errors": 0, "failures": 0, "skipped": 0}, "agent-core": {"tests": 788, "errors": 0, "failures": 0, "skipped": 0}}。采用严格配置缓存；核心模块复用匹配输入的 Gradle 缓存。原始输出与截图保存在 E:\Desktop\AI研究\theta-auto-loop\event-runs\7d7948c0-6ea2-49ee-97fa-9a69798fe26c。
Robolectric API 33 组件渲染。未生成宿主 APK，未操作手机；安装包、独立 CI 和正式模拟器回归待审核端验证。
