# Theta

[简体中文](README.md) | **English**

<img src="docs/theta-icon.svg" width="88" height="88" alt="Theta icon" align="right" />

Theta is an Android AI assistant that lets you choose your models, tools and plugins. Run several conversations in parallel, work with files and web pages, or schedule a task for a specific time or device event.

[Get started](#install-and-start-a-chat) · [Automation](docs/AUTOMATION_EN.md) · [Plugin API](docs/PLUGIN_API.md) · [Community](#community--feedback)

## Install and start a chat

Requires **Android 13 (API 33) or later**. This guide describes `main`. Check which commit your APK was built from.

| Build | Where to get it |
|---|---|
| Signed test build | Sign in to GitHub, open [Signed build](https://github.com/ByteJuno/Theta/actions/workflows/signed-build.yml) and choose a successful run for the branch and commit you want. Download `theta-core-release` under **Artifacts**, unzip it and install `app-release.apk`. Artifacts expire after seven days. |
| Release or prerelease | When a version is available on [Releases](https://github.com/ByteJuno/Theta/releases), download `theta-<tag>.apk` and verify it against the accompanying `.apk.sha256` file. |
| Local build | See [Build from source](#build-from-source). |

1. Choose **Connect a provider** on the welcome screen or go to **Settings → Providers and models → Add provider**. Select the protocol your provider supports and enter the endpoint and credentials it requires.
2. Add or enable a chat model and select it as the default. Start a new chat and send a short message to check the connection.
3. Review which tools can run before asking the assistant to take actions. Tools run automatically by default. You can require confirmation or disable individual tools. Grant device permissions as needed. Text chat works without root, Shizuku or accessibility access.

If the provider connects but you cannot send a message, check that a chat model is enabled. An existing chat can have its own model selection. Start a fresh chat to compare it with the default.

## Everyday use

| Goal | Where to start |
|---|---|
| Switch model or identity | Tap the model name below the input field to change the model for this chat and adjust reasoning effort when supported. Tap the title or identity in the top bar for **Characters & personas**. Manage defaults and [ChatGPT accounts](docs/CHATGPT_PLAN.md) in **Settings → Providers and models**. |
| Add a follow-up | While a reply is in progress, enter a message and tap **Send follow-up**. **Steer** does not interrupt the request. It can join after a tool batch when eligible; otherwise it gets priority after a normal finish. **Queue message** adds it in order. Open **Queue** to edit, reorder or pause. |
| Suggest the next message | Opt in under **Settings → Input prediction**; it is off by default. An extra model request after a reply can incur charges. Press Space or long-press the empty field to accept. Suggestions only fill the draft and never send automatically. See [Input prediction](docs/INPUT_PREDICTION.md). |
| Inspect the chat goal | A narrower goal strip sits directly above the composer, with a target icon, status and summary. Tap the text for details. Delete, pause/resume and edit stay on the right; deleting or resuming execution still requires confirmation. |
| Organize projects | Use **Groups** in the sidebar for project instructions, working directories and conversations. Tap a folder to toggle it. Theta remembers each group's state across restarts. At a window width of 600 dp or more, the sidebar can sit beside the conversation or collapse. |
| Inspect a conversation | Tap **Conversation details** at the top right or swipe left on a phone. **Trail** opens first, with search and shortcuts to each turn. **Overview** shows usage and project files. **Tasks** contains the goal, agent task board and pending work. |
| Open a terminal | Tap the terminal icon in the upper right of Conversation details to open an interactive shell in the project folder. Tap **＋** for a new tab. Shells stay live in the app process until stopped or exited. Scroll the key strip for more keys. Long-press and drag to select text to copy. |
| Inspect an answer | Tap the summary above a reply to review reasoning, tool calls and updates in order. Approval requests stay visible. Tap the timing below the latest answer for performance details. |
| Inspect or revise a message | Tap a message for its timestamp. Long-press your message for **Copy**, **Select text** or **Edit and resend**. Sending the edit starts a new chat and preserves the original history. |
| Check usage | Open **Conversation details → Overview → Context & usage** to inspect requests and compaction. **Settings → Usage & cost** shows global token usage. Cost estimates use custom rates first, then synced `models.dev` rates and built-in rates. Check your provider's invoice for actual charges. |
| Manage memory and research notes | Open **Settings → Long-term memory** for profile history, [focus topics and briefings](docs/FOCUS_BRIEFINGS.md). Export a research note as Markdown or save a copy to the workspace. |
| Automate recurring work | In **Settings → Scheduled tasks**, choose a schedule or device event. Each task can have one sidebar timeline. Previewing a result keeps it out of the chat list. See [triggers, retention and troubleshooting](docs/AUTOMATION_EN.md). |
| Wait for a result | A process exit, timer or local condition can wake the current conversation. Local polling uses no model tokens. Inference after wakeup can incur charges. |
| Browse or control a device | Preview, expand or take over the shared browser in chat. Device control supports annotated screens, main and virtual displays, touch takeover and `present_to_user`. See [Screen tools](docs/SCREEN_TOOLS.md). |
| Dictate or listen | Hold the microphone to dictate and slide up to cancel. After [automatic correction](docs/VOICE_TRANSCRIPTION.md), restore the original transcript before editing or sending. **Settings → Voice and read aloud** separates recognition from playback. Gemini and MiniMax can [load account voices](docs/VOICE_READING.md). |
| Generate and find images | **Settings → Image generation** shows options supported by the model. **Image gallery** collects results across chats. See [Image services](docs/IMAGE_SERVICES.md). |
| Switch appearance or language | **Settings → Appearance & theme** controls Miuix / Material 3, light and dark modes, colors and text size. **App language** supports the system default, Simplified Chinese, Traditional Chinese, English and available language packs. |
| Start outside Theta | Share content, select text, use a Quick Settings tile, or open the floating ball or home-screen widget. See [Quick entry](docs/QUICK_ENTRY.md). |

## Models and runtime

- **Models and context.** Connect OpenAI Chat or Responses, Anthropic and Gemini. Choose a model per chat, customize request bodies at the provider and model levels, and configure context and output limits. Compaction preserves the original history.
- **Personalization.** Import SillyTavern PNG/JSON character cards, configure personas, skills and long-term memory, and back up or restore your setup. Chat supports Markdown and LaTeX. The default Miuix glass interface and the optional Material 3 interface share the same conversations.
- **Tools and files.** Use the terminal, background processes, shared workspace and an optional Linux environment (root `chroot` or external `proot`). Above 64 external tools the model can discover tools with `tool_search` and invoke them through `tool_call`.
- **Integrations.** Connect over local or LAN HTTP + SSE, use the built-in MCP server or connect external MCP services. The execution ledger tracks tool calls and supports crash recovery.

## Four Extension and Plugin Types

| Type | Capabilities | Development |
|---|---|---|
| Data plugins | Skills, personas, theme packs, language packs, model provider / MCP configs, and Hook rule updates | No code; declarative data packages (`type: "data"`) |
| Lightweight script plugins | Hot-load `.sh` / `.py` / `.js` ZIP packages (`type: "script"`) or local directories; built-in Script Workbench, and the Agent can author its own tools and reload them at step boundaries | No compilation; uses the corresponding script runtime |
| External MCP tools | Connect to external MCP Servers (Streamable HTTP, including OAuth), or expose the host itself as an MCP Server | Configure or write an MCP service |
| dex / Hook / hybrid code plugins (SDK API Level 1 / 2) | Protocol adapters, full-pipeline read/write `AgentHook` hooks, multi-subagent orchestration, replaceable `ChatSurface`, six direct host bridges, unified `sdk.ui` theme components, top-level host Settings mounting, multi-target (1..8) open-policy Hooks, and hybrid Dex+Hook APKs | Written and compiled in Kotlin |

The SDK's six host bridges are `ModelBridge`, `TerminalBridge`, `WorkspaceBridge`, `ScreenBridge`, `BrowserBridge`, and `SessionBridge`, complemented by `KeepAliveBridge` (foreground keep-alive leases), `HookStatusBridge` (live Hook runtime diagnostics), and the `io.github.bytejuno.thetacore.sdk.ui` component kit. The built-in multi-source plugin market also displays install stats and sorting in Discover.

dex plugins run in-process with the host app under the same explicit trust model as LSPosed modules: install plugins only from authors you trust. Uninstalling revokes host registrations immediately; a restart may still be required for complete cleanup. Users explicitly select Hook target scopes in LSPosed.

## Build from Source

Use **JDK 25**, **Android SDK Platform 37**, **NDK 27.2.12479018** and **CMake 3.22.1** to match CI. [`agent-core`](agent-core/build.gradle.kts) selects a JDK 25 toolchain and targets JVM 17 bytecode. On Windows use `.\gradlew.bat` in place of `./gradlew`.

```bash
./gradlew assembleDebug
./gradlew assembleRelease
```

The debug APK is at `app/build/outputs/apk/debug/app-debug.apk`. Local release builds use debug signing when release signing is not configured. The official release workflow reads signing material from the protected `release` environment and enforces the expected certificate fingerprint.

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

## Developer guides

- [Architecture](docs/DESIGN.md) · [Execution protocol](docs/PROTOCOL.md) · [Ledger and archive storage](docs/LEDGER_STORAGE.md)
- UI design, development and review must follow the [Miuix Skill](https://github.com/compose-miuix-ui/miuix-skills) and [Theta UI guidelines](docs/UI_DESIGN.md). See the [per-screen audit and evidence](docs/refactoring/miuix-page-audit.md).
- [Quick entry](docs/QUICK_ENTRY.md) · [Screen and virtual display tools](docs/SCREEN_TOOLS.md) · [Terminal](docs/TERMINAL.md)
- [Calendar](docs/SYSTEM_CALENDAR.md) · [Context and model catalog](docs/CONTEXT_AND_CATALOG.md) · [Character memory](docs/CHARACTER_MEMORY.md)
- [Plugin API](docs/PLUGIN_API.md) · [Build, scan and publish plugins](docs/PLUGIN_PUBLISHING.md) · [Theme packs](docs/PLUGIN_THEMES.md)

## Community & Feedback

- **Telegram Channel**: [t.me/AndroidTheta](https://t.me/AndroidTheta) (release announcements, test builds, and plugin updates)
- **Web Plugin Directory**: [bytejuno.github.io/theta-plugins](https://bytejuno.github.io/theta-plugins/) (search, filters, downloads, and recent updates)
- **GitHub Discussions**: [ByteJuno/Theta/discussions](https://github.com/ByteJuno/Theta/discussions) (plugin/theme showcase, FAQ, and ideas)
- **GitHub Issues**: [ByteJuno/Theta/issues](https://github.com/ByteJuno/Theta/issues) (bug reports)

## License

This repository uses a split open-source license model:

- **Host application and core runtime** (`app/`, `agent-core/`, `plugin-scanner/`, and all other repository files unless otherwise noted): licensed under the [**GNU General Public License v3.0 or later (GPL-3.0-or-later)**](LICENSE).
- **Plugin SDK, Gradle build plugin, and samples** (`sdk/`, `build-logic/`, `samples/`): licensed under the [**Apache License, Version 2.0 (Apache-2.0)**](sdk/LICENSE) (see [sdk/LICENSE](sdk/LICENSE), [build-logic/LICENSE](build-logic/LICENSE), and [samples/LICENSE](samples/LICENSE)).
- **GPLv3 Section 7 Additional Permission (Plugin Interface Exception)**: As a special additional permission under Section 7 of the GNU GPLv3, independent third-party plugins (dex, Hook, script, or data plugins) that communicate with the Theta host solely through the public interfaces in `sdk/` may be distributed under any license of the author's choice (open-source or proprietary) without being subject to GPLv3 copyleft. Modifications and redistributions of the host modules (`app/`, `agent-core/`, `plugin-scanner/`) remain strictly subject to `GPL-3.0-or-later`.

See [docs/DESIGN.md](docs/DESIGN.md) for third-party dependency boundaries (compatible with Apache-2.0 / MIT / BSD / LGPL and separate-process GPL tools; `GPL-2.0-only`, AGPL, unlicensed, and noncommercial code remain prohibited). Written from scratch; does not copy code from Eta.
