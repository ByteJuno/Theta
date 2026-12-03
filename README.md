# Theta

**简体中文** | [English](README_EN.md)

<img src="docs/theta-icon.svg" width="88" height="88" alt="Theta icon" align="right" />

一个“万物可插拔”的 Android AI 助手基座：宿主统一提供 agent 核心、安全审批，以及 Root 桥、屏幕控制与虚拟屏、终端与本地 Linux 环境、共享工作区、内置浏览器等共享基础能力；其余业务功能、模型提供商与厂商适配均做成可随时安装、卸载的插件。

> **状态：工程骨架阶段，还没有可用版本。**

## 为什么要做

Eta 社区有几十个 fork 在各自重复改同样的东西：模型提供商、厂商语音助手适配、通知、本地化。改任何功能都要 fork 再自己编译。Theta 想让这些改动变成可以分享的插件，不用再 fork。

## 计划中的插件类型

| 类型 | 用途 | 门槛 |
|---|---|---|
| 数据插件 | Skill、人设、语言包、模型提供商配置 | 不用写代码 |
| MCP | 外部工具 | 写一个服务 |
| dex 插件 | 协议适配、厂商 Hook、通知、原生界面 | 用 Kotlin 编写并编译 |

dex 插件和 App 同进程运行，信任模型与 LSPosed 模块相同：只安装你信任的作者的插件。卸载时立即撤销宿主注册，彻底清理可能需要重启。

## 构建

需要 JDK 17 或更高版本（CI 用 JDK 25）和 Android SDK（platform 37）。

```bash
./gradlew assembleDebug
```

| 模块 | 内容 |
|---|---|
| `app` | 宿主 App |
| `sdk` | 插件接口 |
| `samples/hello` | 示例 dex 插件 |
| `build-logic` | 插件作者用的 Gradle 插件 |

设计见 [docs/DESIGN.md](docs/DESIGN.md)，插件接口见 [docs/PLUGIN_API.md](docs/PLUGIN_API.md)。

## 许可证

[MIT](LICENSE)（主仓各模块含 `sdk/`、`agent-core/`、`app/` 均保持 MIT；宿主按 [docs/DESIGN.md](docs/DESIGN.md) 的合规规则允许引入独立进程执行的 GPL / LGPL 组件及合规 LGPL 库并履行对应披露与源码义务，不在同进程直接链接 GPL 库，仍禁止 AGPL 与无许可证代码）。本项目全新编写，不复制 Eta 的代码。
