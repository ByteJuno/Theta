# Theta

[简体中文](README.md) | **English**

<img src="docs/theta-icon.svg" width="88" height="88" alt="Theta icon" align="right" />

An Android AI assistant base where almost everything is a plugin: the core only owns the agent loop and safety, while everything else can be installed and removed at any time as plugins.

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

[MIT](LICENSE). Written from scratch; does not copy code from Eta.
