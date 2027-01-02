# Eta-informed Theta refactoring

This is a historical comparison, not the UI specification. For current design, implementation and review, use the [Miuix Skill and Theta UI guidelines](../UI_DESIGN.md). See the [per-screen audit](miuix-page-audit.md) for build-specific evidence.

## Native LaTeX math and multi-backend image generation

`MarkdownParser` now extracts display math (`$$...$$`, `\[...\]`) and tight inline math (`$...$`, `\(...\)`) into Private Use Area placeholders outside fenced code blocks, inline code spans, and escaped dollars before CommonMark parses emphasis, preserving currency ranges and streaming prefixes. Display blocks render via a clean-room Compose `LatexRenderer` inside themed Miuix/MD3 cards with horizontal scrolling and raw-formula copy; inline math flows inside paragraphs via `FlowRow` and supports tap-to-copy. `LatexParser` covers Greek letters, operators, blackboard-bold symbols, fractions, roots, scripts, accents, `\left`/`\right`, and `matrix`/`pmatrix`/`bmatrix`/`vmatrix`/`cases`/`aligned` environments with bounded depth and length.

`OpenAiImageClient` adds `ImageGenerationOptions` (`aspectRatio`, `resolution`, `referenceImages`), OpenAI multipart `images/edits` for reference edits, and native Gemini `models/<model>:generateContent` image generation (`x-goog-api-key`, `imageConfig`, and inline PNG references). `ProviderConnections` and `ModelEditSheet` now permit Gemini image models, and `BuiltinProviderPresets` includes curated image starter models for OpenAI, Gemini, xAI, SiliconFlow, Bailian/DashScope, and Doubao/Volcengine. A dedicated `ImageGenerationSettingsScreen` (linked from Settings and the cross-session gallery) binds the active image model in `OpenAiSettingsStore` and persists default aspect ratio and resolution in `ImageGenerationPreferenceStore`. `HostImageGenerationTool` merges explicit tool arguments over those defaults and resolves `private:<call_id>` and workspace reference images before submitting generation requests.

## Task archive and dedicated task channels

Database schema 22 adds `task_archives` (`session_id` referencing `sessions(session_id) ON DELETE CASCADE`, `task_id`, `name`, `started_at`, `channel`, `opened`, and `excerpt`) and migrates v21 databases without hiding existing legacy chats.

Scheduled runs always create an archived session instead of binding the active foreground chat, even when idle, keeping each occurrence and its follow-ups independent. Per-task `channel` (`ScheduledTask.channel`, default `false`) is persisted in `scheduled-tasks.json` and preserved across configuration backup and restore. When enabled, results are grouped by task under Task channels in the chat session drawer; all archived runs remain searchable and cursor-paginated from the task center and task detail screens. Archived runs stay excluded from the main session list, recent previews, and normal chat search until explicitly selected (`selectChat` marks `opened = 1`), which promotes that session into visible chats.

## Tool selection for individual scheduled tasks

Eta's ScheduledTaskEditorScreen and ScheduledTaskModels group tools by use. Theta offers
inheritance, no general tools, web search and fetch only, or a selection from 17 groups.
Manual tests and scheduled runs freeze the same selection before the model receives its
catalog. Explicit selections use registered identities and do not pick up unknown tools.
Without memory read access, even the initial profile and recall are skipped. Per-occurrence
notebook progress and change reporting still depend on their separate settings. History
retains the selection at execution time. Restoring an active task pauses it as interrupted,
including legacy exports that no longer contain a live execution token.

## Model and reasoning per scheduled task

Eta's ScheduledTaskEditorScreen supports a default model and per-task reasoning. Theta keeps
existing pins and lets the user explicitly opt into resolving the default chat model at run
time. The provider catalog and credentials are read together. Missing or disabled pins and
image-only targets pause the plan with a model-specific result. A change in supported effort
falls back to the selected model's configuration. The model picker, title generation, quick
window and subagents share the same capability lookup. Each bound run persists its public
provider name, model ID and initial request effort for history and search. Records predating
this change keep their original fields. The request does not reveal any server-side routing.

## Scheduled run controls

Eta's scheduled task detail screen pairs the trial action with a stop control. The Theta
detail page distinguishes a queued trial, a running trial on a paused plan and a running
plan. Withdrawing a queued trial leaves the regular alarm intact. Stopping a running plan
pauses future occurrences. Both the switch and stop button compare the displayed occurrence
under the scheduler lock before cancellation. A completed run keeps its progress and report
if it wins the race. Only explicit stops confirmed by local history without a tool record or
unknown server execution are shown as manually stopped. Other interruptions retain review
status. Existing version-one books still decode the underlying interrupted status.

## Scheduled wakeups and run history, 2026-12-19

Eta's ScheduledTaskAlarmScheduler, ScheduledTaskHealthChecker and the scheduled task list and
detail screens informed the system entry points, task health controls and timeline. Theta keeps
one durable WorkManager request per scheduled occurrence. Precise wakeup is optional for each
task. When Android grants access, an immutable per-task alarm can also enqueue expedited work.
Both workers validate the current revision and planned instant and compete for the same durable
claim. Manual trials never register alarms. A delivery that arrives before its planned wall time
retries without admitting the model. A late or quiet-hours skip advances the schedule once.
Reboot, replacement and access grants restore future alarms. Delivery remains subject to Android
power policy, process scheduling and expedited work quotas.

The task center opens a Miuix readiness sheet on demand. The app notification switch and the
scheduled task channel are independent. Opening the sheet only inspects system state. Run
history records the winning worker, planned time and claim time, including interrupted and
skipped occurrences. Delay measures time to the claim and excludes inference. Search combines
local times, model, status and excerpts with source filters. Older entries retain their original
data without assigning a dispatch path to them. A short styled preview preserves emphasis and
code without activating links. No plugin extension or model capability is required to schedule
an alarm or inspect a run.

## Dictation providers and trial, 2026-12-17

Eta's SpeechRecognitionScreen and SpeechAsrProviderFields give users a way
to test a recognizer and choose language and provider features. Theta uses a
separate trial pane. Testing requires a tap to start. Cancelling closes the
recorder or pending network call. The transcript remains local to the pane
and never appends to a conversation. Both trial and chat use the same
bounded 16 kHz mono capture and the same provider protocol.

System recognition and OpenAI multipart input remain available. The new
[Qwen Flash](https://help.aliyun.com/zh/model-studio/qwen-asr-api-reference)
and [MiMo](https://platform.xiaomimimo.com/docs/en-US/news/previous-news/v2.5-tts-release)
paths send short WAV recordings as data URIs. Qwen accepts context, language
and number normalization. MiMo offers automatic, Chinese and English modes.
Tests use synthetic audio and local servers. They do not establish service
availability, microphone quality, realtime streaming or long-file support.

The encrypted v4 record reads v1 through v3, preserves existing reading
profiles and keeps a separate draft and saved connection for each input
provider. The active system input of earlier versions may have retained
OpenAI fields. Only that provider may recover those fields when switching.

## Voice selection and preview, 2026-12-17

Eta 4.0.1 separates speech input and output and offers per-provider voice
choices in SpeechSynthesisScreen, SpeechVoiceFields and SpeechAccountVoiceSheet.
Theta keeps Android and OpenAI-compatible dictation and adds two reading
providers, MiniMax and Gemini. Search combines the name, ID and translated
description. Each result has a separate preview action. The chosen voice is
applied to the draft only after selection. Opening the list uses local data.
The service list is fetched on request and stays in memory while browsing.

Reading profiles are stored separately in the existing encrypted file. Version
3 imports versions 1 and 2, including OpenAI fields saved while system speech
was selected. A preview uses the draft endpoint and checks the original
revision. The saved key is scoped to the provider and normalized endpoint.
Saving Android speech keeps the last saved online profiles. Clear a key in
its own provider settings to remove it. Older builds cannot read v3.

The implementation follows [MiniMax speech](https://platform.minimax.io/docs/api-reference/speech-t2a-http),
[MiniMax voice lists](https://platform.minimax.io/docs/api-reference/voice-management-get),
[Gemini speech](https://ai.google.dev/gemini-api/docs/speech-generation) and
[OpenAI speech](https://developers.openai.com/api/docs/guides/text-to-speech).
Gemini 2.x uses generateContent with PCM wrapped in WAV. Newer Gemini models
use Interactions and WAV. Android applies playback speed locally for Gemini.
The matching tests use local responses, without a paid account. Real account
availability, speech quality, additional vendor ASR and TTS services, and
custom voice creation are outside the evidence for this batch.

## Task notification settings, 2026-12-17

Eta's PermissionHealthScreen groups device permission checks. Theta adds a
searchable delivery category under Device permissions. A passive check
distinguishes app notifications, the five existing task channels, blocked
groups and Live Updates on Android 16 and later. Each task uses the same
channel definitions as its settings link. Only delivery or an explicit tap
creates a missing channel. Returning from Android refreshes the badges.
Reading other apps' notifications remains a separate opt-in capability.

## Floating assistant interactions, 2026-12-17

The assistant keeps the independent model and reasoning preferences
inspired by Eta's AssistantOverlaySettingsScreen. A Miuix sheet previews
size and opacity, lets a tap open quick ask or a particular saved workflow,
and can reset the dock. A long press always opens the menu. The small
variant retains a 48 dp touch target. Selecting a workflow here does not
change the home widget or submit a message. Removed workflows fall back to
the menu. Editing, capture and permission loss cancel pending gestures.

## Shared folders for manual terminals, 2026-12-17

Eta 4.0.1 provides named folders, missing source detection and session-local
mounts in SharedFoldersScreen and SharedFolderMounts. Theta's terminal can
start in a saved directory, a project or the workspace. Up to 32 local
shortcuts support Unicode aliases, search, editing and independent Linux
mount switches. Paths stay in noBackupFilesDir and use existing Android
access. Removing a shortcut leaves its source and running sessions alone.

Only manual launches receive a snapshot of enabled aliases under /shared.
The regular /workspace binding is unchanged. PRoot uses per-process binds.
Chroot requires a private mount namespace and a temporary mount tree.
Re-running a command checks the original folder and mounts again. Terminal
tools and the plugin SDK receive no extra mounts. Tests cover UI selection,
stale edits, inaccessible directories and a real two-folder transfer using
the Linux launch commands with BusyBox and THETA_TEST_PROOT set.

## Back gestures on settings and tools pages, 2026-12-16

Eta 4.0.1 exposes swipe-to-dismiss and predictive back separately in
AppearanceSettingsScreen. Theta applies both preferences to its shared
SettingsPage and ToolsPage, including Miuix and Material layouts. Defaults
are enabled and the theme backup retains both switches. Chat drawer and
plugin routes retain their own navigation.

The active page owns one back action for toolbar, system and rightward swipe.
The page keeps its existing busy state and draft handling. Child horizontal
controls get first use of movement. Short, vertical, long-press, multi-touch
and cancelled gestures do not navigate. The system back dispatcher supplies
predictive progress on supported devices. Turning off predictive animation
keeps ordinary system back available.

## Palette styles and preview, 2026-12-16

Eta 4.0.1 exposes ten palette styles in AppearanceSettingsScreen. Theta
keeps its original brand and wallpaper rendering by default. The color
dialog offers a compact grid with live swatches, a local light or dark
preview, and explicit save, cancel and reset actions. Narrow displays and
large fonts switch to one column. The saved accent survives monochrome
mode. The same theme serializer is used for storage and backup.

Theta uses the MaterialKolor engine already included with Miuix 0.9.5-rc08 for
nine HCT schemes. The CMF treatment is specific to Theta, combining neutral
surfaces and a high-chroma primary. The Android app uses shared color roles
for Miuix and Material 3, preserves error colors and applies night background
overrides after generation. Plugin rendering stays on its own theme path.
This design does not require switching to Eta's Miuix release candidate.

## Assistant wake screen

The interaction reference is [EtaVoicePanel](https://github.com/Mangi-11/Eta/blob/114ef8bd37534a30023d1cf698df48eb69abbb5a/app/src/main/kotlin/io/github/mangi/eta/agent/voice/ui/EtaVoicePanel.kt).
Theta implements the translucent backdrop, brief edge glow, suggestions and separate
reply card with its own activity, voice input, shared composer and reading timeline.
Screen actions stage a draft. Normal wake does not capture the foreground app.

## Android shortcuts and selected text, 2026-12-16

Eta 4.0.1 (437ffbd) routes shared text and attachments through
MainActivityLaunchRequests and provides the assistant entry point through
EtaAssistantOverlayService. Theta keeps the existing private quick activity,
its draft receipts and its own Miuix settings cards. A plain-text selection
uses the public share alias and adds only the selected string to the current
draft. The source text stays intact. There is no automatic send, screen
capture or attachment import from this action.

The floating assistant settings can request a Quick Settings tile or a home
widget through Android. These actions require a tap and system confirmation.
Launchers may decline, so manual instructions and retry remain available.
The widget uses Android RemoteViews, scales its controls with the available
space and refreshes when the app locale changes. A second workflow on taller
widgets must be selected explicitly. Pinning or deleting that workflow clears
the extra slot. The plugin SDK and manufacturer-specific integrations are
unchanged.

## System access, floating assistant and reply history, 2026-12-16

The interaction references are Eta 4.0.1 (437ffbd), particularly
PermissionHealthScreen, PermissionHealthStore, AssistantOverlaySettingsScreen
and EtaAssistantOverlayService. Theta uses its own Android activity, Miuix
and Material shells, provider selection, SQLite history and task lifecycle.
The existing plugin SDK, marketplace and manufacturer integrations are outside
this work.

The settings hub and common permissions page share a count for overlays,
digital assistant, microphone, notifications and battery optimization. These
are optional. The separate control status covers Root and accessibility.
Search can open a single group, including Shizuku and virtual display or
notification access. A vertical directory switches groups. Returning from
Android settings refreshes system state without prompting for permission.

The manual shortcut opens the assistant without overlay permission. The
draggable ball remains opt-in. The assistant can follow
the current chat or pin a model. Its reasoning preference can use a configured
level, the protocol default or a supported explicit value. Each queued item
retains its routing identifiers. Admission writes those identifiers with the
user message and draft receipt. Recovery resolves the connection again and
does not silently switch to the default chat model when the saved one is gone.

Schema 21 adds chat_reply_models, indexed by session and absolute message
position. The effective request model is recorded with each committed reply
or pending assistant tool step. Paging and forks keep the attribution.
Earlier replies without a record show only the assistant name. This is the
requested model ID, which a remote service may route internally. It does not
change the protocol messages, their history hashes or the main chat binding.
Opening an upgraded database with an older binary is unsupported.

## World entry chance, 2026-12-16

Each supported entry can specify an integer probability from 0 through 100.
The task chain and entry index keep the decision stable through retries and
recursive matching. A new task draws again. Offline previews allow another
draw and identify skipped entries. Unrecognized extensions survive export.

## Local and external tool activity, 2026-12-16

Eta 4.0.1 (437ffbd) provides a 24-hour, in-memory view of MCP server calls.
Theta groups host tool invocations from external control and outbound MCP
tool calls on one searchable page, available from both settings entries.
A proxied call can have both a host entry and an outbound entry. Discovery,
connection setup and requests that never enter the tool dispatcher are excluded.

The activity view keeps up to 200 metadata rows in process memory. It expires
old entries on activity and while visible. Completion updates an existing row
by sequence number, so clearing the view never restores old entries or cancels
operations. Connection deletion and endpoint changes discard the corresponding
outbound entries. The only names recorded are registered tool identifiers.
Durations use a monotonic clock. Exceptions propagate as before and are shown
as unknown results. Arguments, returned content, URL, headers and exception
text are excluded. This is separate from the existing conversation ledger.

## Terminal sessions and output, 2026-12-16

Eta 4.0.1 (437ffbd) offers a session picker, restart and a console key row.
Theta uses its own searchable Miuix sheet with live and completed counts.
Labels are optional. The directory shows session IDs to distinguish repeated
runs. A completed command launched from this screen can be edited and run
again in its original directory. This starts a separate session. Commands and
input drafts remain in memory only for the lifetime of the screen. No SDK or
agent-provided commands are offered for replay.

The UI follows the last 64 KiB of combined output, using a circular buffer
only when needed. Dragging back or pausing holds the visible text while the
process continues. SDK offset readers keep their original bounded prefix.
Escape, Tab and cursor keys use raw stdin sequences. A line send appends LF.
This is a pipe-based console with no PTY, job control or full-screen emulation.
Only supervisor cleanup diagnostics are suppressed after command completion.

The Android 13 check reached line 100000, edited the command to emit 12 lines,
found the old result by a partial ID, then switched away from a pending draft
and resumed live output. The default storage alias is resolved on first launch
and the canonical folder is rechecked on each subsequent run.

## Project welcome and guide discovery, 2026-12-16

Eta 4.0.1 (437ffbd) shows a working folder and a detected guide on the empty
project screen. Theta shows the folder name and offers a shortcut to preview
both AGENTS.md and CLAUDE.md. The full path remains in Project settings.
Only configured projects are checked. Returning to the foreground or leaving
the editor refreshes the two direct file names and metadata on the IO dispatcher.
Compact mode skips the scan. No recursive discovery or automatic import occurs.

The explicit preview rechecks the folder and opens the latest file contents.
Both tabs share a draft. A concurrent project change hides the old preview
and keeps the draft available for conflict resolution. The Android 13 check
created two files from the project terminal, appended only the second guide,
saved, restarted, and verified that the existing paragraph was disabled.

## Accent and night background, 2026-12-16

Eta 4.0.1 (437ffbd) offers accent choices and pure black in the appearance
screen. Theta adds a local light/dark chat preview, eight built-in accents and
three night surfaces shared by Miuix and Material. The default respects the
original surface for each style. Night changes leave light backgrounds alone.
Wallpaper colors take precedence over the saved accent without erasing it.
An active external theme keeps its existing colors and behavior. The preview
uses the same color resolution as chat and does not write until Save.

Tests cover 96 combinations of style, day/night, surface and accent. They
check text, primary controls, containers and user bubbles at a 4.5 minimum
contrast ratio and cover a backup restore with non-default sizes and colors.
Android 13 checks include upgrade, process restart, a retained draft and dark
chat with charcoal and black backgrounds.

## Interface size and message text, 2026-12-16

Eta 4.0.1 (437ffbd) provides a density setting in AppearanceSettingsScreen.
Theta offers a preview of the built-in chat and separate controls for interface
size (90–120%) and message text (85–150%). The latter applies to user messages
and assistant Markdown. It leaves the composer and action buttons unchanged.
Previews start from the device density even when the current theme has an
active scale. Both percentages default to 100 and use the appearance backup
codec. Older settings without percentages continue to load at their original
size. Moving a slider or cancelling a preview leaves saved values intact.

## Conversation titles, 2026-12-16

Eta 4.0.1 (437ffbd) exposes model selection and reasoning effort in
ConversationTitleSettingsScreen. Theta offers these separately from chat and
adds title length, reply excerpt control and an opt-in first-turn request.
Only the original foreground text conversation may receive the suggestion.
The title request contains up to 1200 question characters and optionally 800
reply characters. No chat tools are registered. The existing memory sensitivity
check skips flagged excerpts and generated titles. It is a heuristic.

An unavailable model, invalid response or timeout leaves the first-question
fallback in place. Switching chats keeps the job attached to its original
session. Rename, deletion and a new turn cancel it. Configuration identity
and a ledger revision check guard the final write. Old, delegated, scheduled,
role and attachment-first sessions are excluded. The existing project editor
now switches to file preview in the same sheet and keeps unsaved text through
repeated imports and cancellations.

When a generated title exceeds its limit, prefer a complete word before
a space-delimited cut. Use character boundaries for unspaced text and long
words. An Android 13 test with the 12-character limit kept “Lakeside”
from “Lakeside Walk” through a cold restart and left older titles intact.

## Batch actions in the drawer, 2026-12-16

The conversation pane in Eta 4.0.1 (437ffbd) provides batch move and delete.
Theta places pin, move and delete in the bottom action row. If every chosen
chat is pinned, the pin action unpins them. Mixed selections pin all. Cancel
keeps the selection. The dialog shows the count and scrollable chat titles.
The owner checks availability, active runs and pending steps for the whole
selection. A single SQLite transaction removes the chosen histories and
linked child histories while retaining content referenced by other chats.
Tests inject failures both before and after commit and exercise an active
run in a mixed selection. Pin changes use a separate atomic metadata update.

## Search across conversations, 2026-12-16

Eta 4.0.1 (437ffbd) combines metadata and body matches in its conversation
pane. Theta keeps the existing chat filter and adds a Messages tab in the
same drawer, scoped to the selected group. It shows the newest matching
excerpt per conversation in drawer order, for up to 100 conversations.
The reader checks committed history in batches without attaching a writer,
building a second index or updating summaries. Only user and assistant text
is eligible. Delegated sessions, unfinished output and tool results stay out.
Changing the query or group cancels the scan. Opening a result checks the
original conversation, target membership, revision and message position
before selecting the target. The outline retains the query for other matches.
No database migration or plugin changes are needed for this feature.

## In-conversation search, 2026-12-16

The conversation navigation in Eta 4.0.1 (437ffbd) informed the outline and
search interaction. In Theta the outline can now search committed user and
assistant text across history pages. It scans the verified chain in reverse
and retains at most 100 excerpts and cursors. A jump validates the session,
revision and message position, then opens a separate reading window. The
current draft, active stream, queue and the live page stay with their owner.
A character greeting is outside the message numbering. Changing the query
cancels work, and Latest returns to the current conversation. No schema
change, additional text index or plugin API is required.

## Voice input and reply playback, 2026-12-16

Eta 4.0.1 (437ffbd) informed the separate recognition and synthesis
settings, the voice preview and the automatic playback option. Theta uses
its own Miuix settings cards and sheets and its existing Android and OpenAI
compatible voice engines. A shared version 1 voice record supplies the
initial connection for both engines. Saving either service upgrades the
encrypted record and changes only that service. A saved key cannot follow
a changed endpoint without explicit replacement. Credentials remain outside
portable backups. Older releases cannot read the new voice service record.

Automatic playback starts disabled. It acts on a matching successful chat
completion observed while the full chat is visible, and playback stops
when the activity pauses. History, scheduled runs and quick entry do not
trigger it. The opt-in and reading speed are preserved in portable backups.
Vendor-specific speech protocols and production microphone and audio
validation remain outside this change.

## Built-in delegation and restoring the selected chat, 2026-12-15

Eta 4.0.1 (437ffbd) informed the settings controls, queue states and the
expandable task inspector. Theta implements these with its own model picker,
run hooks, journal and theme components. The default is four running tasks
across chats and 24 steps per ordinary task. The batch limit is 64. The
settings keep a provider/model reference, never a copy of its credentials.
Built-in children inherit the parent run's tool scope, intersected with any
requested and template limits. They cannot use the built-in delegation tool
again. The SDK and direct template entry points keep their existing behavior.

Only active task summaries live in memory. Completed cards use their own
parent call's receipt, with an on-demand archive read up to 2 MiB when the
inline summary is truncated. The inspector shows the current operation,
steps and reported token counts. It does not replay private reasoning or
resume an earlier child run. The ordinary raw tool record remains available.

Schema 20 records links for new built-in children atomically with history
creation. Cold start, paging, search and memory maintenance exclude linked
children. Deleting a chat checks all children for pending work and removes
their histories in the same transaction. Existing chats keep their identity,
including older SDK sessions with the same naming convention as children.
An explicit selection is stored separately from activity time. A background
task cannot replace that selection. Very short buffered replies keep reported
usage without deriving a throughput estimate from a sub-50 ms delivery burst.

## Reading web sources, 2026-12-15

Eta 4.0.1 (437ffbd) informed address editing, navigation and closing a page
in the shared browser. Theta uses its existing WebView and theme components.
The manual address bar interprets keywords only on submission. Reply links
are absolute HTTP(S) addresses. Returning to the source list restores its
filter, query and position. In-page search highlights matching text without
submitting it to a search engine. Closing the page clears its navigation
history. Clearing shared site data is a separate, confirmed action.

## Character library and separate stories, 2026-12-15

Eta 4.0.1 (437ffbd) informed the library grid, editor, alternate greetings,
role identity, character cards and world entries. Theta uses its own Miuix
and Material shells. Search combines terms across names, authors, tags and
descriptions. Import opens a draft. JSON and PNG exports omit the session
identity and story notes. Portraits are resized and encoded locally.

Schema 19 stores the library and each session's story separately. Editing a
card updates its linked profiles for future runs. Deleting a card keeps the
latest snapshot in existing chats. Forks copy the story into an independent
session. Personal memory reads, writes and extraction stay out of story runs.
The integration uses the existing tool catalog and leaves plugins unchanged.
Message actions can merge visible excerpts into an editable notes draft.
The same local world-entry evaluator runs in the editor and the chat path.
The editor can try a dialogue before saving and reports direct and linked
matches, budget exclusions and approximate token use. The preview assumes
a 16k window. Real requests use the selected window when available.
Entries support additional keys, case and whole-word matching, scan depth,
recursive links, ordering, priority, before/after sections and an estimated
budget capped at 6,000 tokens. At most 64 recent dialogue messages are
considered, up to 2,048 trailing characters per message. Unsupported scripts
and timed triggers are retained in the file and skipped.
Macro expansion is bounded, unknown names remain literal. Automatic story
memory tools and arbitrary card scripting are outside this implementation.

## Importing project guidance, 2026-12-15

Eta 4.0.1 (`437ffbd`) discovers project guidance in `ProjectRunContext`.
Theta offers a local preview in the project editor after the user chooses
a folder and opens Import instructions. It looks for `AGENTS.md` and
`CLAUDE.md` at the selected root, reads up to 64 KiB of UTF-8 from each
regular file and skips links. Ordinary file previews keep their 16 KiB limit.

The two file tabs share the selection. Filtering and changing tabs preserve
checked paragraphs. Existing paragraphs are marked and duplicates are
skipped. Appending edits the draft using the previewed text. Only saving
the project changes the instructions used by subsequent messages. The
existing 4,000 code point limit, conflict checks and schema 18 still apply.

## Project folders and launch icon, 2026-12-15

The reference for optional folders is Eta 4.0.1 (`437ffbd`), in
`ProjectWorkingDirSection`, `ProjectRunContext` and `ProjectEmptyChatState`.
Theta lets a group use the shared workspace or choose a readable folder.
Only a configured project shows file and terminal shortcuts on its welcome
screen. The picker supports search, new folders, manual paths and restoring
the default. The brief and directory save together with a conflict check.

Schema 18 stores the optional directory and a per-run selection for tool
recovery. Interactive runs keep their original directory when a chat moves.
Relative file operations and terminal launches use that selection. Missing
directories fail explicitly, as do Linux launches outside the shared mount.
This setting changes the working directory and leaves absolute path access
rules intact. Unattended runs keep their existing workspace behavior.

Both Android splash themes reference the app's rounded vector mark with
a 22% inset. Android 13 cold starts in light and dark mode confirmed the
original approximate footprint and larger corners. Launcher masks stay
system-owned.

## Project instructions, 2026-12-15

Eta 4.0.1 (`437ffbd`) associates conversations with projects and supplies
project guidance to a run. Theta adds an editable brief to each existing
session group. Open it from group management, the conversation menu or
the project welcome screen. Version 17 adds the brief to existing groups
with an empty default. Concurrent edits use the last saved text as a
precondition and keep the local draft on conflict.

Each interactive run takes its instructions from stored session membership.
The drawer filter only controls browsing and the destination for new chats.
Moving a chat affects subsequent requests. The same context participates in
manual compression and checkpoint checks. Unattended requests and scheduled
tasks use their own prompts. The session name and group label stay local.

## Context, request usage and summaries, 2026-12-15

Eta 4.0.1 (`437ffbd`) groups model statistics in `ChatStatsPopover` and
opens a summary from `ContextCompactionSheet`. Theta uses a single sheet
with Overview, Requests and Summary tabs in both themes. The context ring
opens Overview. A successful manual compaction links directly to Summary.

- Use the final usage snapshot for each completed journal attempt. Only
  retained chat requests supply the context estimate. Other requests still
  count toward reported consumption. Page in batches of 20, identify partial
  totals and show missing data explicitly. Model time and decode speed are
  measured during the live run and exclude time between calls.
- Read the current summary on demand after checking the session and verifying
  the history prefix. Copy only the summary text. Save manual estimates with
  the view in one transaction, using a separate value to preserve the existing
  strict checkpoint format. Replacing the view clears outdated estimates.
- A manual summary that does not reduce the estimated request size is skipped
  unless it resolves a request memory limit. The attempted call can still incur
  usage. Original messages and the previous summary remain intact on a skip.
- Tests cover reopening SQLite, stale readers, missing reports, cumulative
  streaming events, time spent waiting on tools, pagination, copying and retry,
  large text, and keeping the summary action clear of floating navigation.

## Reply sources and links, 2026-12-15

Eta 4.0.1 (`437ffbd`) shows web results under an answer through
`MessageSourcesPill` and `MessageSourcesSheetContent`. Its agent loop collects
fetched and searched pages. Theta projects existing message and tool history
into a filterable directory without changing the provider request or database.

- Keep separate labels for links included in the answer, pages read by the
  built-in web reader, and search results. A URL can have all three labels.
  Deduplicate equivalent URI host and scheme spellings while retaining distinct
  queries and fragments. A label describes origin and does not verify a claim.
- Reuse the completed Markdown parse. Code, image targets, unrelated tools and
  earlier questions cannot contribute web results. Validate browser links again
  on click. Listing links loads no remote previews or website icons.
- Only successful first-party web calls on the same page and session qualify.
  Read up to 32 recent calls and show up to 100 distinct addresses. Fetch
  metadata can survive truncation. If needed, recover structured output from
  the original run's archive up to 512 KiB. Skip unavailable records.
- The sheet offers origin filters, multi-word search, full URL inspection,
  external browser opening, individual copying and copying all filtered URLs.
  Tests include the actual host ledger and a local simulated web result. Android
  emulator checks covered duplicate links, offline reopen, search and copy.

## Conversation queues, 2026-12-15

Eta 4.0.1 (`437ffbd`) informs the inline count and preview in
`AgentChatQueueStrip` and the order, interruption and recall interactions in
`AgentMessageQueueReducer`. Theta uses its own session coordinator and SQLite ledger.

- During a reply, move up to eight messages per conversation from the ordinary
  composer into the queue. Each can include images or documents. Only the entry
  at the front loads its attachment bytes when dispatched. A dedicated sheet
  supports editing the text, reordering, removing or moving an entry back to
  the current draft. Conflicting edits preserve the user's text for recovery.
- Store the order and attachment parts separately from the ordinary draft. Use
  the existing composer tables. Moving a draft retires its original receipts.
  Recording a user message removes the matching pending entry and attachment
  chunks in the same transaction. SDK submissions keep their existing lifecycle.
- After a normal reply, advance only the matching session and execution.
  Stopping, recovery, a tool decision or process restart pauses the queue.
  The user can send just one message or resume the list after the task clears.
  Interrupting uses Theta's stop-and-send flow. It cancels the current reply
  before admitting the selected message.
- Tests cover attached messages, file chunks, stale changes, recall limits,
  cold reopen, switching sessions during delivery, manual stop, queue order,
  and the Miuix and Material layouts. Android 13 emulator checks used a local
  streaming fixture. Live provider and physical device testing remain open.

## Provider and model directories, 2026-12-15

Eta 4.0.1 (`437ffbd`) informs search and batch selection in
`ModelProviderListScreen`, `RemoteModelImportSheet` and `ModelSearchQuery`.
Theta applies the same search rules to configured models, the provider list,
chat and image pickers, and IDs returned by the provider. Exact names rank
first. Search accepts multiple fields, punctuation differences and abbreviations
such as `v4flash`. Model identity still uses the unmodified provider and model IDs.

- Show up to five providers as wrapping choices. Larger sets open a vertical,
  searchable directory. Changing the provider leaves the model query intact.
- Keep short lists of configured models inline. Above eight, keep the defaults
  accessible on the page and put all models in a lazy, searchable sheet.
- Track a selection across queries, review the entire selection, and distinguish
  clearing the selection from deselecting only matches. Confirm removal with
  the hidden count and the impact on defaults. Only saving the provider persists edits.
- Enforce the existing 256-model storage limit during manual and remote adds.
  When the filtered set exceeds the remaining capacity, keep individual choices
  available and disable selecting the entire set. Preserve the order supplied by
  the model client and never duplicate an existing model.

Tests exercise 2,048 candidates, 120 configured models, 30 providers and a
320 dp Material screen with enlarged text. On an Android 13 emulator a local
HTTP fixture returned 304 model IDs. After both import passes and a cold restart
the provider had 135 models with both default bindings unchanged.

## Long-term memory, 2026-12-15

Eta 4.0.1 (`437ffbd`) provides the interaction reference in
`AgentMemoryScreen` for editing, Markdown preview, clearing and budget feedback.
Theta retains its three profile blocks, episodic memories and local retrieval.

- Compare the original block with the stored value inside the database lock on
  each save. An update during editing leaves the draft available for review.
- Preview a sample question locally through the same selection and formatting
  path as ordinary chats. The view reports the actual clipped profile and selected
  memories within 1,600 profile and 4,000 total characters including formatting.
  It neither starts a model request nor records a memory access. Scheduled runs
  retain their existing retrieval policy.
- Keep manual editing available while memory is off. Disable extraction and
  restore its previous preference when the master switch is turned on again.
- Keep a searchable directory for more than five categories and preserve the
  previous filter and position after editing. No schema change in this batch.

Tests cover concurrent changes, clipping, local retrieval, both UI styles and
large text. Android 13 emulator checks used synthetic profile data.

## Scheduled tasks, 2026-12-15

Reference interactions come from Mangi-11/Eta 4.0.1 at `437ffbd`, specifically
`ScheduledTasksScreen`, `ScheduledTaskEditorScreen`, `ScheduledTaskDetailScreen` and
`ScheduledTaskScheduleCalculator`. Theta uses its own task book, WorkManager
admission rules and settings components in both Miuix and Material 3.

- Search up to 100 tasks by name, prompt, model, time zone, schedule or summary.
  Filter by active, paused or needs review. Opening details preserves the list
  position and search. A saved new task opens even when the search excludes it.
- Templates prefill an editor. Saving is required before a schedule is created.
  It offers enabled chat models, personas, a time zone and up to three previews.
- Once and daily keep the original calendar rules. Weekly accepts several days.
  Intervals run every 5 to 10080 minutes from activation or the previous scheduled
  start. Numeric five-field Cron supports lists, steps, ranges and Sunday 0 or 7.
  Cron skips missing minutes and runs a repeated local minute once. Android may
  delay scheduled work. A test run leaves the next scheduled time unchanged.
- Optional quiet hours use the saved time zone and may cross midnight. Both
  previews and worker admission observe them for recurring tasks. Manual tests
  and one-time dates are exempt. A delayed work item can be skipped, caught up
  once within 5 to 1440 minutes, or caught up once without a limit. New tasks
  default to 180 minutes. Older definitions retain their unlimited policy.
  Skip mode tolerates two minutes of scheduler jitter. A missed occurrence is
  recorded without starting a model or creating a session.
- The timeline distinguishes tests from scheduled runs. Each row links to its own
  session where available. Up to 50 results per task share the existing 2 MB
  file limit. Older rows are trimmed first. History contains a short preview,
  never the work token. Configuration exports omit the new timeline. An earlier
  book can supply its latest result without an invented duration or model.
- Result notifications default to every run. Users may choose changed results,
  review only or in-app only. Change detection compares status and trimmed saved
  summaries, limited to 2000 characters. Foreground stop actions stay available.
- Older builds cannot read Cron or interval schedule kinds. They can also drop
  secondary weekdays. Keep a backup made before upgrading when testing locally.
- The Android 13 emulator exercised WorkManager dispatch against a local fixture
  and restored an edited quiet period and delay limit after a cold restart.
  Vendor power management, real model output and Eta's task notebook remain
  outside this verification.

## Generated images, 2026-12-15

The reference is Mangi-11/Eta 4.0.1 at `437ffbd`. The relevant screens are
`ImageGenGalleryScreen` and `ChatImageViewer`. Theta uses its own SQLite image
store, chat ledger and Miuix settings components. The gallery opens from the
composer or Settings. It keeps the original session and prompt, filters by
multiple search terms, and enables reuse without sending a new message.

- Two to four columns show successful original generations. User attachments,
  unfinished attempts and replay copies stay outside the gallery.
- Preview supports swiping, pinch zoom, double tap, saving to Pictures/Theta,
  and sharing one temporary read-only PNG. The share expires after an hour.
- A filtered deletion covers only the displayed result set at the time the
  dialog opens. Removing bytes keeps the billable attempt and tool history.
- Database schema 16 adds optional generation time and model. Old entries have
  no invented metadata. A schema 15 build cannot open the upgraded database.
- The Android 13 emulator used a local OpenAI-compatible test service with a
  fixed PNG. Live generation by external providers still needs validation.

## Daily chat and navigation, 2026-12-14

This pass uses Mangi-11/Eta 4.0.1 at `437ffbd0c34a101f1dcfbee8e5e05de16d46d9d6`
and starts from Theta `369fdaa`. Earlier sections below describe previous passes.

| Reference interaction | Theta implementation |
| --- | --- |
| `AgentChatBody`, `AgentChatInputBar` and `ProjectEmptyChatState` | Both shells share the conversation state, a compact composer and an empty state that gives way to the draft. |
| `AgentModelPicker` and `AgentChatModelControls` | Search enabled chat models by provider, alias and model ID. Keep the provider ID in the selection key. |
| `ChatImageViewer` and `AgentChatFileAttachments` | Attach a previous image to the current draft using a fresh identity. Keep drafts isolated across sessions. |
| `AgentWorkProcess` and `AgentToolActivity` | Keep ordinary tool events compact. Sample text and reasoning together for the active session and execution. |

Theta defaults to Miuix and preserves an explicit appearance choice. The host uses
full automation and keeps explicit per-tool rules when restoring older backups.
The searchable group directory, collapsible sections and transactional batch moves
address Theta's own session workflow. They reuse the existing database schema.
See [the UI guide](../UI_DESIGN.md) for the interaction details.

## Reference and boundaries

- Correct upstream reference: https://github.com/Mangi-11/Eta at
  `0e8657e69e88df2730c8698c819a635d98fabd1c` (main), checked out separately
  in `/workspace/Eta-upstream`.
- Correction: batch 1 initially inspected the user's fork, ByteJuno/Eta at
  `c86d5cd`, not its upstream. GitHub repository metadata confirms both parent
  and source are Mangi-11/Eta. Keep that fork checkout only as historical context;
  it is not the reference for subsequent refactoring.
- Theta starting point: `07ea7a9` (main).
- Eta is a single Android module. Theta already separates `sdk`, `agent-core`,
  host/plugin execution and application UI. Preserve these stronger boundaries;
  do not replace Theta with Eta or migrate users' databases as a side effect.
- The actual upstream checkout has a GNU GPL v3 LICENSE; the previously inspected
  fork has PolyForm Noncommercial 1.0.0. Theta uses MIT. This work compares
  responsibilities, not source text transplantation. No Eta implementation is
  copied. Any future source reuse needs a separate license/notice review.

## Observations

Eta's `agent/runtime/AgentRuntimeSession.kt` gives one run explicit ownership of
its runtime state and guards terminal publication. Its
`agent/model/AgentContextSession.kt` separates replaceable model context from
append-only transcript and commits a context snapshot before swapping it.
These are useful architectural references, not drop-in implementations for
Theta's ledger, journal, checkpoint and uncertain-effect recovery protocols.

Theta's `ChatSessionOwner.kt` started at 1,226 lines, combining UI projections,
stream buffers, run resources, history selection, approvals and finalization.
Its existing per-session execution maps and application-owned coroutine scope
must remain intact. Moving names alone is not a full runtime redesign.

### Recheck against actual upstream

The two reference classes were compared directly, normalizing package names only.
They are not equivalent to the user's fork:

- Runtime separates IPC/archive packages and exposes a committing state. Terminal
  publication includes a host callback outside the session lock, before result
  subscribers are notified, so session ownership can be released before a client
  submits another turn. This makes finalization/reentrancy a concrete next review
  target, not a claim that batch 1 already implements it.
- Context management uses typed `AgentMessage` lists rather than JSON arrays,
  accepts tool/projection/cache/subagent context inputs, and reports compaction
  usage/archive outcomes. It still persists a candidate before replacing context.
- Fork-specific enqueue and display flags are not present in that runtime class;
  do not attribute those additions to upstream or remove Theta features to match.

Batch 1 remains a Theta-local state/stream extraction. Its implementation has not
been replaced with upstream code. Hold merge pending review against the corrected
reference and CI; the correction is not a full architecture audit.

## Batch 1: runtime/presentation boundary

Implemented:

- `ChatState`: immutable UI projection in its own file; no serialized format change.
- `ChatSessionRun`: run-owned history reference, job, timing, scheduled context
  and stream. The owner still serializes admission and resource hand-off.
- `ChatRunStream`: synchronized, bounded text preview/live tail, request changes,
  retired-request rejection and irreversible close. A new request clears the
  live tail even if its first event contains no text; previously the separate
  cached live-thought value could retain the preceding request's tail.
- Owner delegates stream updates and final cleanup; no changes to provider
  selection, SDK interfaces, tool permissions, history schemas or durable
  recovery. Late-event filtering applies to presentation buffers only; it does
  not claim to redesign entry-channel delivery or durable result publication.

Regression coverage: text/reasoning projection, whitespace, request transitions,
retired events, finish/failure, idempotent close, independent sessions, bounds,
and concurrent callbacks/close. Existing `ChatMultiSessionParallelTest`,
`ChatSessionOwnerTest`, scheduled-run and SDK tests remain integration coverage.

Validation: use Theta's existing GitHub Actions PR Check (compile, unit tests,
lint). No local Gradle or device installation is part of this batch. Test source
presence is not evidence of a passing run; consult the PR's check results.

## Next batches (not implemented here)

1. **Run finalization coordinator:** isolate final outcome, notification delivery,
   history hand-off and queue continuation; inject failures at each boundary.
   Do not let a notification/plugin exception strand active UI state.
2. **Context lifecycle:** isolate proactive compaction, mandatory request limits,
   durable checkpoint commit and retry decisions while preserving ledger/journal
   evidence. Never automatically replay an uncertain side effect.
3. **Timeline projection:** derive UI sections from stable message/call identity,
   keep streaming updates local, preserve tool approval and recovery actions.
4. **Presence routing:** use one foreground/background policy for in-app status,
   floating window and fluid cloud, retaining execution identity for actions.

Keep each batch independently reviewable. Existing model-per-session and chat
readability PRs are not folded into this branch; recheck integration on merge.

## Batch 2: chat completion resilience (implemented, validation pending)

Actual upstream reference remains Mangi-11/Eta `0e8657e`: release session
ownership before terminal consumers act, and keep host callbacks out of the
runtime lock where possible. This is independently implemented against Theta's
existing ledger and per-session writer gate, not copied upstream code.

- Extracted `finishRun` from admission/execution. Read durable state even if host
  cleanup fails; release active projections before notifying completion listeners.
- Queue hand-off and SDK/scheduled output extraction stay under the writer gate,
  before any history handle can be closed/reused. Close background history in a
  finally block unless it was transferred to a queued successor.
- `ChatRunPublication` carries only a snapshot/IDs to result presentation outside
  the gate, bounded to five seconds of cooperative suspension, with no retries.
- Presence finish remains ordered under the gate (before successor admission),
  now cooperatively bounded and explicitly non-reentrant. Its display failure
  and result display failure are diagnostic-only, not model failure/retry evidence.
- Diagnostic observer exceptions no longer interrupt cleanup. Durable/history
  failures still surface an error and hold automatic queue continuation.
- Five integration regressions exercise notification/logger failures with queued
  follow-up, reentrant SDK follow-up from result, SDK/scheduled completion, and
  stop-and-send. Tests use actual SQLite history and a deterministic model.

No layout, model-selection, compaction or permission-policy change in this batch.
A cooperative timeout cannot preempt blocking native/custom callbacks. The other
existing PRs remain separate; CI and real-device acceptance are still required.

## Batch 3: scheduled task notebook

Eta 4.0.1 reference points include `ScheduledTaskDetailScreen`,
`ScheduledTaskRunContext`, and the scheduled task tool executor. Theta now gives
each scheduled task an optional private note and an opt-in progress marker. The
note is attached to that task occurrence only. A completed scheduled run may
save the last valid marker or a short reply excerpt. Trial runs can read it but
cannot replace it. Failed, interrupted, and empty runs leave the previous
progress intact.

The Miuix notebook view supports editing, clearing, undoing a clear, and reviewing
stale state after a concurrent run. Progress tools are built into the host and
are granted only to eligible scheduled runs. No plugin SDK surface was changed.
Existing task JSON keeps working because the notebook fields are optional. The
model receives the note as task-scoped context, not as global memory.

Validation covers storage, trial and failure behavior, concurrent edits, result
limits, backup, and the progress tool boundary. The emulator cold-start check
used its stored sample task. Real model execution and physical-device scheduling
remain unverified.

## Batch 4: continue a saved built-in subagent session

Eta's subagent session store scopes durable child history to its parent and can
reopen that history for a follow-up. Theta now accepts an optional
`resume_session_id` on the built-in delegation tool. It opens the existing child
history, checks the immutable parent link while acquiring the database handle,
validates the complete transcript, and appends a new user turn before starting
another run. Tool definitions are still intersected with the current parent
catalog. Plugin SDK and template APIs are unchanged.

The regression starts and continues a child in the same SQLite-backed session,
checks the full prior transcript in the second model request, and rejects an
attempt to continue it from another parent. This is explicit continuation of a
saved conversation. An interrupted model execution is not automatically resumed
from an in-flight server request.
