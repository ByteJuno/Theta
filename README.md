# Theta

**简体中文** | [English](README_EN.md)

<img src="docs/theta-icon.svg" width="88" height="88" alt="Theta icon" align="right" />

Theta 是一款可自行配置模型、工具和插件的 Android AI 助手。你可以在同一台设备上并行处理多段对话，让助手在共享工作区里读写文件、操作网页，或在指定时间和设备事件发生时运行任务。

[安装与首次对话](#安装与首次对话) · [自动化指南](docs/AUTOMATION.md) · [插件开发](docs/PLUGIN_API.md) · [社区与反馈](#社区与反馈)

## 安装与首次对话

需要 **Android 13（API 33）或更高版本**。本文介绍 `main` 分支，安装包的功能取决于它所用的提交。

| 获取方式 | 操作 |
|---|---|
| 签名测试包 | 登录 GitHub，打开 [Signed build](https://github.com/ByteJuno/Theta/actions/workflows/signed-build.yml)，选择成功的运行，在 **Artifacts** 下载 `theta-core-release`，解压后安装 `app-release.apk`。产物保留 7 天，下载前核对分支和提交。 |
| 正式版或预发布版 | [Releases](https://github.com/ByteJuno/Theta/releases) 有对应版本时，下载 `theta-<tag>.apk`，用同页的 `.apk.sha256` 核对文件。 |
| 本地构建 | 见[从源码构建](#从源码构建)。 |

1. 在欢迎页点 **连接服务商**，或进入 **设置 → 服务商与模型 → 添加服务商**。选择与服务商匹配的协议，按需填写地址和密钥。
2. 添加或启用对话模型，选为默认模型。新建对话，先发送一条普通消息，确认模型能回复。
3. 需要自动执行操作时，先到设置中检查工具范围。工具默认可直接执行，可按工具设为询问或停用。只为要使用的功能授予设备权限。普通文字对话无需 Root、Shizuku 或无障碍服务。

如果能连接服务商却无法发送消息，先确认启用的是对话模型，再检查当前会话绑定的模型。已有会话可以单独选模型，排查时可新建对话与默认模型对照。

## 日常使用

| 想做什么 | 从哪里开始 |
|---|---|
| 切换模型或人设 | 点输入框下方的模型名切换当前会话模型，支持时可调思考强度。点聊天顶栏的标题或身份进入 **角色与人设**。默认模型和 [ChatGPT 订阅](docs/CHATGPT_PLAN.md) 在 **设置 → 服务商与模型** 管理。 |
| 补充正在执行的任务 | 输入补充内容，点 **发送补充消息**，选 **插话** 或 **排队发送**。插话不会中断当前请求；符合条件时在一批工具执行结束后接入，否则等本轮正常结束再优先发送。点 **待发列表** 可编辑、排序或暂停。 |
| 预测下一句 | **设置 → 输入预测** 中手动开启，默认关闭。正常回复后可额外请求模型，可能产生费用。按空格或长按空输入框接受建议，只填草稿，不自动发送。见[输入预测](docs/INPUT_PREDICTION.md)。 |
| 查看对话目标 | 目标条贴在输入框上方，两侧收窄，靶心旁显示状态与摘要。点文字查看详情，右侧可删除、暂停或继续、编辑；删除和继续执行保留确认。 |
| 整理多个项目 | 在侧栏用 **分组** 管理对话、项目指令和工作目录。点文件夹标题展开或收起，重启后保留各组状态。可用宽度达到 600 dp 时，可把侧栏固定在对话旁并随时收起。 |
| 查看当前对话 | 点右上角的 **对话详情**，手机上也可向左滑。默认打开最左边的 **轨迹**，可搜索并跳到任意一轮。**概览** 显示用量和项目文件，**任务** 集中管理目标、工作台与等待事项。 |
| 打开终端 | 点对话详情右上角的终端图标，进入当前项目的交互式 Shell。点 **＋** 新建标签，点标签切换会话。离开页面后会话在应用进程内继续运行，点 **停止** 结束。滑动辅助键栏可找到更多按键，长按并拖动可选择要复制的文字。 |
| 查看回答过程 | 点最终回复上方的摘要，按顺序查看思考、工具和过程消息。待审批步骤直接显示。点最新回复右下方的用时可查看详细统计。 |
| 查看时间或修改消息 | 轻点消息查看发送时间。长按自己的消息，选择 **复制**、**选取文字** 或 **编辑重发**。编辑后在新会话发送，原会话记录保留。 |
| 查看模型开销 | 在 **对话详情 → 概览 → 上下文与用量** 查看请求与压缩状态，在 **设置 → 用量统计** 查看全局 Token 用量。估算依次采用自定义价、同步的 `models.dev` 价格和内置参考价。实际扣费以服务商账单为准。 |
| 管理记忆和研究笔记 | 在 **设置 → 长期记忆** 查看核心画像历史、管理[关注主题与主动简报](docs/FOCUS_BRIEFINGS.md)。研究笔记可以导出 Markdown 或将副本存入工作区。 |
| 持续跟进任务 | 在 **设置 → 定时任务** 选择按时间或按事件触发。每个任务可在侧栏显示一条时间线，预览结果不会挤满对话列表。见[触发条件、归档与排错](docs/AUTOMATION.md)。 |
| 在当前对话等待结果 | 后台进程结束、计时器或本地条件满足后可以唤醒会话。条件轮询本身不调用模型，唤醒后继续推理会产生用量。 |
| 浏览网页或操作设备 | 共享浏览器可在聊天内预览、展开和接管。设备操作另有主屏与虚拟屏路由、标注、触控接管和 `present_to_user`。详见[屏幕工具](docs/SCREEN_TOOLS.md)。 |
| 听写和朗读 | 长按麦克风听写，上滑取消。[自动校对](docs/VOICE_TRANSCRIPTION.md)后可在编辑或发送前还原原文。在 **设置 → 语音与朗读** 分别配置识别与朗读；Gemini、MiniMax 可[按账号加载音色](docs/VOICE_READING.md)。 |
| 生成和查找图片 | **设置 → 生图设置** 按当前模型能力显示选项。在 **生图画廊** 跨会话查看结果。见[图像服务](docs/IMAGE_SERVICES.md)。 |
| 切换外观和语言 | **设置 → 外观与主题** 可切换 Miuix / Material 3、明暗、配色与字号。**应用语言** 支持跟随系统、简体中文、繁體中文、English 和可用语言包。 |
| 从其他应用进入 | 可通过分享、划词、快捷设置磁贴、悬浮球和桌面小组件进入。见[快捷入口](docs/QUICK_ENTRY.md)。 |

## 模型与运行环境

- **模型和上下文**支持 OpenAI Chat / Responses、Anthropic 与 Gemini 原生协议。可按会话选择模型，设置服务商和模型级自定义请求体、上下文窗口及输出上限。上下文压缩保留原始历史。
- **助手与外观**支持角色卡（SillyTavern PNG/JSON）、人设、技能、长期记忆、备份与恢复。聊天支持 Markdown 和 LaTeX，默认使用 Miuix 液态玻璃外观，可切换到 Material 3。
- **工具和工作区**支持本地终端、后台进程、共享文件和按需 Linux 环境（Root `chroot` 或外部 `proot`）。外部工具超过 64 个时，模型可用 `tool_search` 检索、用 `tool_call` 调用。
- **外部集成**支持本地或局域网 HTTP + SSE、内置 MCP Server 和外部 MCP 服务。Agent 执行账本用于追踪工具调用和崩溃恢复。

## 四类扩展与插件

| 类型 | 能力 | 开发方式 |
|---|---|---|
| 数据插件 | Skill、人设、主题包、语言包、模型提供商 / MCP 配置、Hook 规则更新 | 零代码，声明式数据包（`type: "data"`） |
| 轻量脚本插件 | `.sh` / `.py` / `.js` ZIP 包（`type: "script"`）或本地目录热加载；内置脚本工作台，Agent 可自编写工具并在步边界热重载 | 免编译，使用相应脚本运行环境 |
| MCP 外部工具 | 连接外部 MCP Server（Streamable HTTP，含 OAuth），也可反向将宿主作为 MCP Server 暴露 | 配置或编写 MCP 服务 |
| dex / Hook / 混合代码插件（SDK API Level 1 / 2） | 协议适配、全链路 `AgentHook` 读写钩子、多子 Agent 编排、可替换 `ChatSurface`、六类宿主直通桥、统一 `sdk.ui` 主题组件、宿主一级设置挂载、多目标（1..8）全开放 Hook 与混合 Dex+Hook APK | 用 Kotlin 编写并编译 |

SDK 的六类宿主桥为 `ModelBridge`、`TerminalBridge`、`WorkspaceBridge`、`ScreenBridge`、`BrowserBridge` 和 `SessionBridge`，另提供 `KeepAliveBridge`（前台保活租约）、`HookStatusBridge`（Hook 运行态诊断）与 `io.github.bytejuno.thetacore.sdk.ui` 统一 UI 组件契约。内置多源插件市场支持发现页安装统计与排序。

dex 插件和 App 同进程运行，采用与 LSPosed 模块相同的显式信任模型：只安装你信任的作者的插件。卸载时立即撤销宿主注册，彻底清理可能需要重启。Hook 目标范围由用户在 LSPosed 中明确选择。

## 从源码构建

建议与 CI 一致，安装 **JDK 25**、**Android SDK Platform 37**、**NDK 27.2.12479018** 和 **CMake 3.22.1**。[`agent-core`](agent-core/build.gradle.kts) 选用 JDK 25 工具链，目标字节码为 JVM 17。Windows 下将 `./gradlew` 换为 `.\gradlew.bat`。

```bash
./gradlew assembleDebug
./gradlew assembleRelease
```

Debug 安装包位于 `app/build/outputs/apk/debug/app-debug.apk`。未配置正式签名时，本地 Release 构建使用调试签名。正式发版工作流从受保护的 `release` environment 读取签名材料，并强制校验证书指纹。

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

## 开发文档

- [宿主架构](docs/DESIGN.md) · [执行协议](docs/PROTOCOL.md) · [账本与归档存储](docs/LEDGER_STORAGE.md)
- [系统日历查询、变更与撤销](docs/SYSTEM_CALENDAR.md)
- [关注主题、主动简报与联网研究](docs/FOCUS_BRIEFINGS.md)
- [聊天引用、子代理只读与历史继承、社区模型目录](docs/CONTEXT_AND_CATALOG.md)
- [跨故事的角色记忆](docs/CHARACTER_MEMORY.md)
- 设计、开发和评审 UI 必须按[界面规范](docs/UI_DESIGN.md)使用 [Miuix Skill](https://github.com/compose-miuix-ui/miuix-skills)，参见[逐页核对与运行证据](docs/refactoring/miuix-page-audit.md)。
- [快捷入口](docs/QUICK_ENTRY.md) · [屏幕与虚拟屏](docs/SCREEN_TOOLS.md) · [终端](docs/TERMINAL.md)
- [插件 API](docs/PLUGIN_API.md) · [构建、扫描与上架](docs/PLUGIN_PUBLISHING.md) · [主题包格式](docs/PLUGIN_THEMES.md)

## 社区与反馈

- **Telegram 频道**：[t.me/AndroidTheta](https://t.me/AndroidTheta)（版本公告、测试包与插件更新）
- **网页版插件市场**：[bytejuno.github.io/theta-plugins](https://bytejuno.github.io/theta-plugins/)（支持搜索、分类、下载量与更新时间排序）
- **GitHub Discussions**：[ByteJuno/Theta/discussions](https://github.com/ByteJuno/Theta/discussions)（插件/主题展示、常见问题与功能建议）
- **GitHub Issues**：[ByteJuno/Theta/issues](https://github.com/ByteJuno/Theta/issues)（Bug 反馈）

## 许可证

本仓库采用分层开源协议：

- **宿主应用与核心内核**（`app/`、`agent-core/`、`plugin-scanner/` 及仓库其余代码）：采用 [**GNU General Public License v3.0 or later (GPL-3.0-or-later)**](LICENSE)。
- **插件 SDK、构建插件与示例**（`sdk/`、`build-logic/`、`samples/`）：采用 [**Apache License 2.0 (Apache-2.0)**](sdk/LICENSE)（见 [sdk/LICENSE](sdk/LICENSE)、[build-logic/LICENSE](build-logic/LICENSE)、[samples/LICENSE](samples/LICENSE)）。
- **GPLv3 第 7 条插件接口附加许可（Plugin Interface Exception）**：根据 GNU GPLv3 第 7 条，Theta 明确授予附加许可——仅通过 `sdk/` 公开接口与宿主通信的独立第三方插件（含 dex / Hook / 脚本 / 数据插件），不受宿主 `GPL-3.0-or-later` 的传染条款约束，作者可自由选择任意开源或闭源协议发布；但对宿主 `app/`、`agent-core/`、`plugin-scanner/` 本身的修改与再分发仍须遵守 `GPL-3.0-or-later`。

第三方依赖与组件合规边界见 [docs/DESIGN.md](docs/DESIGN.md)（兼容 Apache-2.0 / MIT / BSD / LGPL 及独立进程 GPL 工具，禁止 `GPL-2.0-only`、AGPL、无许可证与非商业代码）。本项目全新编写，不复制 Eta 的代码。
