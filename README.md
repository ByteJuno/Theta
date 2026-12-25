# Theta

**简体中文** | [English](README_EN.md)

<img src="docs/theta-icon.svg" width="88" height="88" alt="Theta icon" align="right" />

Theta 是一个全开放、可自定义的 Android AI 助手基座。宿主共享 Agent 执行与设备能力，插件可扩展模型协议、工具、运行流程、聊天界面和厂商集成，让定制可以独立安装和分享。

## 宿主共享能力

- **Agent Core**：账本化执行、崩溃恢复与安全模式、上下文压缩与长期记忆、定时自动化；支持 OpenAI Chat / Responses、Anthropic 和 Gemini 原生协议。
- **终端与 Linux**：本地终端及按需 Linux 容器，支持 Root `chroot` / 外部 `proot`，挂载共享工作区。
- **文件与浏览器**：共享工作区文件直通工具，以及内置共享 WebView 浏览器，支持页面交互和人工接管浮层。
- **屏幕与语音**：屏幕控制与后台虚拟屏，结合 Root / Shizuku / 无障碍增强能力；支持系统语音输入与朗读。具体能力取决于设备支持和已授予的权限。
- **双向外部控制面**：Intent / 广播直通、本地或局域网 HTTP + SSE API、宿主内置 MCP Server；外部程序可调用宿主，宿主也可使用外部工具。

## 四类扩展与插件

| 类型 | 能力 | 开发方式 |
|---|---|---|
| 数据插件 | Skill、人设、主题包、语言包、模型提供商配置 | 零代码，声明式数据包 |
| 轻量脚本插件 | `.sh` / `.py` / `.js` ZIP 包或本地目录热加载；Agent 可自编写工具，执行到步边界时热重载 | 免编译，使用相应脚本运行环境 |
| MCP 外部工具 | 连接外部 MCP Server（含 OAuth），也可反向将宿主作为 MCP Server 暴露 | 配置或编写 MCP 服务 |
| dex 代码插件（SDK API Level 2） | 协议适配、全链路 `AgentHook` 读写钩子、多子 Agent 编排、可替换 `ChatSurface`、六类宿主直通桥、全目标厂商 Hook 与原生界面 | 用 Kotlin 编写并编译 |

SDK 的六类宿主桥为 `ModelBridge`、`TerminalBridge`、`WorkspaceBridge`、`ScreenBridge`、`BrowserBridge` 和 `SessionBridge`，分别直通模型、终端、文件、屏幕、浏览器与会话能力。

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

架构设计见 [docs/DESIGN.md](docs/DESIGN.md)，插件接口见 [docs/PLUGIN_API.md](docs/PLUGIN_API.md)（中文），主题包格式见 [docs/PLUGIN_THEMES.md](docs/PLUGIN_THEMES.md)（英文）。

## 社区与反馈

- **Telegram 频道**：[t.me/AndroidTheta](https://t.me/AndroidTheta)（版本公告、测试包与插件更新）
- **网页版插件市场**：[bytejuno.github.io/theta-plugins](https://bytejuno.github.io/theta-plugins/)（支持搜索、分类、下载量与更新时间排序）
- **GitHub Discussions**：[ByteJuno/Theta/discussions](https://github.com/ByteJuno/Theta/discussions)（插件/主题展示、常见问题与功能建议）
- **GitHub Issues**：[ByteJuno/Theta/issues](https://github.com/ByteJuno/Theta/issues)（Bug 反馈）

## 许可证

[MIT + NO CLAUDE License (MITNC-1.0)](LICENSE)（主仓各模块含 `sdk/`、`agent-core/`、`app/` 均保持 MITNC-1.0；宿主按 [docs/DESIGN.md](docs/DESIGN.md) 的合规规则允许引入独立进程执行的 GPL / LGPL 组件及合规 LGPL 库并履行对应披露与源码义务，不在同进程直接链接 GPL 库，仍禁止 AGPL 与无许可证代码）。本项目全新编写，不复制 Eta 的代码。
