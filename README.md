# Theta

**简体中文** | [English](README_EN.md)

<img src="docs/theta-icon.svg" width="88" height="88" alt="Theta icon" align="right" />

Theta 是一个全开放、可自定义的 Android AI 助手基座。宿主共享 Agent 执行与设备能力，插件可扩展模型协议、工具、运行流程、聊天界面和厂商集成，让定制可以独立安装和分享。

## 宿主共享能力

- **Agent Core**：账本化执行、崩溃恢复与安全模式、多会话并行与独立模型绑定、3 层上下文窗口自动识别、非破坏性上下文压缩与长期记忆；外部工具超过 64 个时按需懒加载（`tool_search` / `tool_call`）；内置全局 Token 用量与 3 层价格账本（自定义单价 / `models.dev` / 内置参考价）、定时自动化与零 Token 条件轮询 / 后台事件唤醒；支持 OpenAI Chat / Responses、Anthropic 与 Gemini 原生协议，并内置角色卡（SillyTavern PNG/JSON）与备份恢复。
- **多模态、排版与语音**：内置纯 Compose Markdown 与原生 LaTeX 数学公式渲染、多服务商生图与 Gemini 原生参考图编辑及图片画廊；支持长按听写面板以及多服务商 ASR / TTS 语音朗读（系统、Qwen、MiMo、MiniMax、Gemini、OpenAI）。
- **终端与 Linux**：本地终端、后台常驻进程及按需 Linux 容器，支持 Root `chroot` / 外部 `proot`，挂载共享工作区。
- **文件与可视化浏览器**：共享工作区文件直通工具，以及内置共享 WebView 浏览器，支持聊天内实时可视化舞台、页面交互和人工接管浮层。
- **屏幕与后台虚拟屏**：屏幕控制、Set-of-Mark 标注与后台虚拟屏，结合 Root / Shizuku / 无障碍增强能力；支持聊天内交互式实时预览、单步 `auto / virtual / main` 路由、`present_to_user` 无损迁回主屏与主屏触控即时接管。具体能力取决于设备支持和已授予的权限。
- **双向外部控制面与快捷入口**：Intent / 分享 / 快捷设置磁贴 / 悬浮球 / 桌面小组件 / 划词提问、本地或局域网 HTTP + SSE API、宿主内置 MCP Server；外部程序可调用宿主，宿主也可使用外部工具。
- **双外观界面**：默认 **Miuix 0.9.5 液态玻璃**外观（支持毛玻璃开关、深灰/纯黑 AMOLED 夜间底色、多种色板风格与数据主题包），完整保留 **Material 3** 风格、全会话目录大纲与双语设置搜索。

## 四类扩展与插件

| 类型 | 能力 | 开发方式 |
|---|---|---|
| 数据插件 | Skill、人设、主题包、语言包、模型提供商 / MCP 配置、Hook 规则更新 | 零代码，声明式数据包（`type: "data"`） |
| 轻量脚本插件 | `.sh` / `.py` / `.js` ZIP 包（`type: "script"`）或本地目录热加载；内置脚本工作台，Agent 可自编写工具并在步边界热重载 | 免编译，使用相应脚本运行环境 |
| MCP 外部工具 | 连接外部 MCP Server（Streamable HTTP，含 OAuth），也可反向将宿主作为 MCP Server 暴露 | 配置或编写 MCP 服务 |
| dex / Hook / 混合代码插件（SDK API Level 1 / 2） | 协议适配、全链路 `AgentHook` 读写钩子、多子 Agent 编排、可替换 `ChatSurface`、六类宿主直通桥、统一 `sdk.ui` 主题组件、宿主一级设置挂载、多目标（1..8）全开放 Hook 与混合 Dex+Hook APK | 用 Kotlin 编写并编译 |

SDK 的六类宿主桥为 `ModelBridge`、`TerminalBridge`、`WorkspaceBridge`、`ScreenBridge`、`BrowserBridge` 和 `SessionBridge`，另提供 `KeepAliveBridge`（前台保活租约）、`HookStatusBridge`（Hook 运行态诊断）与 `io.github.bytejuno.thetacore.sdk.ui` 统一 UI 组件契约。内置多源插件市场支持发现页安装统计与排序。

dex 插件和 App 同进程运行，采用与 LSPosed 模块相同的显式信任模型：只安装你信任的作者的插件。卸载时立即撤销宿主注册，彻底清理可能需要重启。Hook 目标范围由用户在 LSPosed 中明确选择。

## 下载与安装

前往 [GitHub Releases](https://github.com/ByteJuno/Theta/releases)，选择版本并下载 `theta-<tag>.apk` 安装；同页的 `theta-<tag>.apk.sha256` 用于校验下载文件。Android 最低版本为 13（API 33）。

## 从源码构建

需要 JDK 17 或更高版本（CI 用 JDK 25）和 Android SDK Platform 37。

```bash
./gradlew assembleDebug
./gradlew assembleRelease
```

未配置正式签名时，本地 Release 构建使用调试签名。正式发版工作流从受保护的 `release` environment 读取签名材料，并强制校验证书指纹。

推送版本 tag（例如 `v0.1.0`）或手动运行 [Release 工作流](.github/workflows/release.yml) 并填写已有 tag，即可构建该 tag 对应的正式签名 APK，创建或更新 GitHub Release 并上传 APK 与 SHA-256 校验文件。手动勾选 `prerelease` 或 tag 含 `-` 时标为预发布。仓库管理员需在 `release` environment 中配置签名 secrets，并允许所用发版 ref（自动触发使用 `v*` tags）通过环境保护规则。

## 模块与示例

以下与 [settings.gradle.kts](settings.gradle.kts) 的模块及包含构建对应；官方主题是独立的数据示例目录。

| 模块 / 目录 | 内容 |
|---|---|
| `app` | 宿主 App |
| `agent-core` | Agent 执行、账本、模型协议与 MCP 等核心能力 |
| `sdk` | 插件公开接口（API Level 1 / 2） |
| `plugin-scanner` | 插件代码扫描与校验 |
| `build-logic` | 插件作者使用的 Gradle 插件（包含构建） |
| `samples/hello` | 示例 dex 插件 |
| `samples/probe` | 插件运行时探针示例 |
| `samples/fixtures` | 插件生命周期与安装测试夹具 |
| `samples/hook-target` | Hook 测试目标 App |
| `samples/hook-fixture` | Hook 插件测试夹具 |
| `samples/blocked-provider` | 阻塞式文档提供商测试 App |
| `samples/storage-fixture` | 存储测试夹具 |
| `samples/official-themes` | 官方主题数据示例，非 Gradle 子模块 |

文档索引：架构设计见 [docs/DESIGN.md](docs/DESIGN.md)，插件 API 见 [docs/PLUGIN_API.md](docs/PLUGIN_API.md)（中文），构建扫描与上架见 [docs/PLUGIN_PUBLISHING.md](docs/PLUGIN_PUBLISHING.md)（英文），主题包格式见 [docs/PLUGIN_THEMES.md](docs/PLUGIN_THEMES.md)（英文），屏幕与虚拟屏工具见 [docs/SCREEN_TOOLS.md](docs/SCREEN_TOOLS.md)（英文），UI 设计规范见 [docs/UI_DESIGN.md](docs/UI_DESIGN.md)（中文）。

## 社区与反馈

- Telegram 讨论群：[t.me/AndroidTheta](https://t.me/AndroidTheta)
- 插件市场目录：[bytejuno.github.io/theta-plugins](https://bytejuno.github.io/theta-plugins/)
- 讨论与分享：[GitHub Discussions](https://github.com/ByteJuno/Theta/discussions)
- 问题反馈：[GitHub Issues](https://github.com/ByteJuno/Theta/issues)

## 社区与反馈

- **Telegram 频道**：[t.me/AndroidTheta](https://t.me/AndroidTheta)（版本公告、测试包与插件更新）
- **网页版插件市场**：[bytejuno.github.io/theta-plugins](https://bytejuno.github.io/theta-plugins/)（支持搜索、分类、下载量与更新时间排序）
- **GitHub Discussions**：[ByteJuno/Theta/discussions](https://github.com/ByteJuno/Theta/discussions)（插件/主题展示、常见问题与功能建议）
- **GitHub Issues**：[ByteJuno/Theta/issues](https://github.com/ByteJuno/Theta/issues)（Bug 反馈）

## 许可证

[MIT + NO CLAUDE License (MITNC-1.0)](LICENSE)（主仓各模块含 `sdk/`、`agent-core/`、`app/` 均保持 MITNC-1.0；宿主按 [docs/DESIGN.md](docs/DESIGN.md) 的合规规则允许引入独立进程执行的 GPL / LGPL 组件及合规 LGPL 库并履行对应披露与源码义务，不在同进程直接链接 GPL 库，仍禁止 AGPL 与无许可证代码）。本项目全新编写，不复制 Eta 的代码。
