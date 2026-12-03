# Theta

[简体中文](README.md) | **English**

<img src="docs/theta-icon.svg" width="88" height="88" alt="Theta icon" align="right" />

An Android AI assistant base where extensibility comes first: the host owns the agent core, safety/approval, and shared foundational capabilities (Root bridge, screen control & virtual display, terminal & local Linux environment, shared workspace, and built-in browser), while providers, business tools, OEM integrations, and data extensions are installable and removable plugins.

> **Status: project skeleton. Nothing is usable yet.**

## Why

The Eta community has dozens of forks repeatedly modifying the same areas — model providers, OEM voice-assistant integrations, notifications, and localization. Changing any feature currently requires maintaining your own fork and building it yourself. Theta aims to turn those customizations into shareable plugins so you no longer have to fork.

## Planned Plugin Types

| Type | Purpose | Barrier to entry |
|---|---|---|
| Data plugins | Skills, personas, language packs, model provider configs | No coding required |
| MCP | External tools | Write an MCP server |
| dex plugins | Protocol adapters, OEM hooks, notifications, native UI | Written and compiled in Kotlin |

`dex` plugins run in-process with the host app and share the same trust model as LSPosed modules: install plugins only from authors you trust. Uninstalling revokes host registrations immediately; a restart may still be required for complete cleanup.

## Building

Requires JDK 17 or higher (CI uses JDK 25) and Android SDK (Platform 37).

```bash
./gradlew assembleDebug
```

| Module | Contents |
|---|---|
| `app` | Host application |
| `sdk` | Plugin API interfaces |
| `samples/hello` | Sample dex plugin |
| `build-logic` | Gradle plugin for plugin authors |

See [docs/DESIGN.md](docs/DESIGN.md) for the architecture and [docs/PLUGIN_API.md](docs/PLUGIN_API.md) for the plugin API (currently in Chinese).

## License

[MIT](LICENSE) (all repository modules including `sdk/`, `agent-core/`, and `app/` remain MIT; per [docs/DESIGN.md](docs/DESIGN.md), the host may include separate-process GPL / LGPL tools and compliant LGPL libraries with full notice/source obligations without linking GPL libraries in-process, while AGPL and unlicensed code remain prohibited). Written from scratch; does not copy code from Eta.
