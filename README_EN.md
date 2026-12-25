# Theta

[简体中文](README.md) | **English**

<img src="docs/theta-icon.svg" width="88" height="88" alt="Theta icon" align="right" />

Theta is an open, customizable Android AI assistant base. The host shares Agent execution and device capabilities, while plugins extend model protocols, tools, execution flows, chat UI, and OEM integrations so customizations can be installed and shared independently.

## Shared Host Capabilities

- **Agent Core**: ledger-backed execution, crash recovery and safe mode, context compaction and long-term memory, and scheduled automation; supports native OpenAI Chat / Responses, Anthropic, and Gemini protocols.
- **Terminal and Linux**: a local terminal and on-demand Linux containers using Root `chroot` / external `proot`, with shared workspace mounts.
- **Files and browser**: direct file tools for the shared workspace and a built-in shared WebView browser with page interaction and a manual takeover overlay.
- **Screen and voice**: screen control and background virtual displays with Root / Shizuku / accessibility enhancements, plus system voice input and read-aloud. Availability depends on device support and granted permissions.
- **Bidirectional external control**: direct Intent / broadcast access, a local or LAN HTTP + SSE API, and a built-in MCP Server; external programs can call the host, and the host can use external tools.

## Four Extension and Plugin Types

| Type | Capabilities | Development |
|---|---|---|
| Data plugins | Skills, personas, theme packs, language packs, and model provider configs | No code; declarative data packages |
| Lightweight script plugins | Hot-load `.sh` / `.py` / `.js` ZIP packages or local directories; the Agent can write its own tools and reload them at execution step boundaries | No compilation; uses the corresponding script runtime |
| External MCP tools | Connect to external MCP Servers (including OAuth), or expose the host itself as an MCP Server | Configure or write an MCP service |
| dex code plugins (SDK API Level 2) | Protocol adapters, full-pipeline read/write `AgentHook` hooks, multi-subagent orchestration, replaceable `ChatSurface`, six direct host bridges, all-target OEM hooks, and native UI | Written and compiled in Kotlin |

The SDK's six host bridges are `ModelBridge`, `TerminalBridge`, `WorkspaceBridge`, `ScreenBridge`, `BrowserBridge`, and `SessionBridge`, providing direct access to models, terminals, files, screens, the browser, and sessions respectively.

dex plugins run in-process with the host app under the same explicit trust model as LSPosed modules: install plugins only from authors you trust. Uninstalling revokes host registrations immediately; a restart may still be required for complete cleanup. Users explicitly select Hook target scopes in LSPosed.

## Download and Install

Visit [GitHub Releases](https://github.com/ByteJuno/Theta/releases), select a version, and download `theta-<tag>.apk` to install it. Use the accompanying `theta-<tag>.apk.sha256` to verify the download. Requires Android 13 (API 33) or later.

## Build from Source

Requires JDK 17 or higher (CI uses JDK 25) and Android SDK Platform 37.

```bash
./gradlew assembleDebug
./gradlew assembleRelease
```

Local Release builds use debug signing when release signing is not configured. The official release workflow reads signing material from the protected `release` environment and enforces the expected certificate fingerprint.

Push a version tag (for example, `v0.1.0`), or manually run the [Release workflow](.github/workflows/release.yml) with an existing tag, to build that tag's officially signed APK, create or update its GitHub Release, and upload the APK and SHA-256 checksum. Selecting `prerelease` manually or including `-` in the tag marks it as a prerelease. Repository administrators must configure signing secrets in the `release` environment and allow the release refs (automatic runs use `v*` tags) through its protection rules.

## Modules and Samples

These entries match the modules and included build in [settings.gradle.kts](settings.gradle.kts); official themes are a separate data sample directory.

| Module / Directory | Contents |
|---|---|
| `app` | Host application |
| `agent-core` | Agent execution, ledger, model protocols, MCP, and other core capabilities |
| `sdk` | Public plugin interfaces (API Level 1 / 2) |
| `plugin-scanner` | Plugin code scanning and validation |
| `build-logic` | Gradle plugin for plugin authors (included build) |
| `samples/hello` | Sample dex plugin |
| `samples/probe` | Plugin runtime probe sample |
| `samples/fixtures` | Plugin lifecycle and installation test fixtures |
| `samples/hook-target` | Hook target test app |
| `samples/hook-fixture` | Hook plugin test fixtures |
| `samples/blocked-provider` | Blocking document provider test app |
| `samples/storage-fixture` | Storage test fixtures |
| `samples/official-themes` | Official theme data samples; not a Gradle subproject |

See [docs/DESIGN.md](docs/DESIGN.md) for the architecture, [docs/PLUGIN_API.md](docs/PLUGIN_API.md) for the plugin API (in Chinese), and [docs/PLUGIN_THEMES.md](docs/PLUGIN_THEMES.md) for the theme package format (in English).

## Community & Feedback

- **Telegram Channel**: [t.me/AndroidTheta](https://t.me/AndroidTheta) (release announcements, test builds, and plugin updates)
- **Web Plugin Directory**: [bytejuno.github.io/theta-plugins](https://bytejuno.github.io/theta-plugins/) (search, filters, downloads, and recent updates)
- **GitHub Discussions**: [ByteJuno/Theta/discussions](https://github.com/ByteJuno/Theta/discussions) (plugin/theme showcase, FAQ, and ideas)
- **GitHub Issues**: [ByteJuno/Theta/issues](https://github.com/ByteJuno/Theta/issues) (bug reports)

## License

[MIT + NO CLAUDE License (MITNC-1.0)](LICENSE) (all repository modules including `sdk/`, `agent-core/`, and `app/` remain MITNC-1.0; per [docs/DESIGN.md](docs/DESIGN.md), the host may include separate-process GPL / LGPL tools and compliant LGPL libraries with full notice/source obligations without linking GPL libraries in-process, while AGPL and unlicensed code remain prohibited). Written from scratch; does not copy code from Eta.
