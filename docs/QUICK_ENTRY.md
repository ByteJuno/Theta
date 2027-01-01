# Quick entry and assistant integration

Theta accepts Android `ACTION_SEND` and `ACTION_SEND_MULTIPLE` at
`io.github.bytejuno.thetacore.entry.ShareActivity`. Use `EXTRA_TEXT`, `EXTRA_STREAM`
and/or URI ClipData and grant read access. Only `content:` URIs from external
providers are accepted; file/network/self-provider/user-qualified URIs are rejected.
No persistent grants are requested. Contents are copied through the bounded,
one-shot attachment parser into a new composer for this request. Sending requires confirmation.
Unsupported, empty, unreadable or oversized attachments leave the existing draft intact.

The share alias also handles `ACTION_PROCESS_TEXT` for selected text. Sharing and
private shortcuts stage content in the composer. A translucent assistant screen keeps
the current app visible. The bottom composer sits above the keyboard. Tap the model
name above the composer to choose a model and its reasoning effort in one sheet.
Models without adjustable effort show only their name. The assistant can follow
the main chat model or use its own selection. Changing the assistant's effort
leaves the main chat setting intact. Tap the expand icon to continue the same
conversation in full chat.
Choosing a suggestion prepares a prompt and one screenshot for review before sending.

Choose **Open on wakeup** in the floating assistant settings. **Main page** opens a
new chat in Theta. **Transparent assistant screen** starts a new chat over the
current app. The voice settings control automatic dictation.

New chat, wakeups, preset workflows, screenshots, shares, selected text and the
plugin script helper start with separate drafts. An untouched composer has an
in-memory ID for asynchronous callbacks. Saving text, attachments or a goal can
create private draft storage. A new character story also keeps its card and greeting
in a private draft. Only the first committed message publishes the chat
to history, search and recent conversations. Older saved chats are unchanged.

Automation shortcuts using the Android `SEND_MESSAGE` action without a
`sessionId` get an independent in-memory draft for each request. A provider,
model or system prompt override uses the same draft ID as the returned receipt.
If admission fails before the first message is written, nothing appears in
history. The open chat and its unsent text stay in place. An explicit session
ID keeps its existing routing. Explicit session creation through the SDK or
`POST /v1/sessions` still returns a saved session.

Expanding an assistant keeps its draft and attachments. Follow-ups stay in the
same chat. A second invocation creates a new draft even when Android reuses the
same assistant window. Rotation and share retries keep their original target, and task
notifications return to the specified task. Normal app launches retain the
previous selection. Choosing New chat inside a project keeps that project.

Only a fresh invocation can start voice, send automatically or request a screenshot.
After recreation an unhandled prompt can prefill its own draft once. A full chat
records an opaque delivery ID before opening the draft. Within the running app,
a window recreated between selection and prefill can reuse that draft. A later
invocation with identical text still gets a separate draft. If Android
returns an older launch intent after process death, unmatched text leaves a blank
new chat. An unfinished share needs matching content, attachment URIs and source
metadata. A completed share reopens its recorded destination without importing
again. A deleted destination stays deleted. The saved request markers contain
identifiers and digests only, with no duplicate prompt or URI list.

Replies appear in a separate scrollable card capped at 56% of the screen. Drag its
header down or tap the backdrop to dismiss. Open full chat to continue there.

## Assistant and shortcut behavior

| Entry | Behavior |
|---|---|
| Quick Settings tile | Follows the wakeup preference. The tile requests an unlock on the lock screen. |
| Android assistant (`ACTION_ASSIST`) | Follows the wakeup preference. The launch can carry initial text or a voice-start request. |
| Floating ball and widget shortcuts | Plain wakeups honor the preference. Preset prompts and screenshots open the review screen. The shortcut path clears auto-send and automatic voice start. |
| Vendor assistant (`QUICK_ASK`) | Opens the selected destination after caller checks. The assistant-specific wakeup extras below do not apply. |

For `ACTION_ASSIST`, [QuickEntryContract](../app/src/main/kotlin/io/github/bytejuno/thetacore/entry/QuickEntryContract.kt)
reads `EXTRA_INITIAL_TEXT` with Android `Intent.EXTRA_TEXT` as a fallback.
An `EXTRA_AUTO_SEND` request still depends on the chat being unlocked for input,
a ready model and composer acceptance. If no message was sent, `EXTRA_AUTO_START_VOICE`
or the user's voice preference can request dictation. See
[QuickAskActivity](../app/src/main/kotlin/io/github/bytejuno/thetacore/entry/QuickAskActivity.kt)
and [ChatRouteSurface](../app/src/main/kotlin/io/github/bytejuno/thetacore/chat/ChatRouteSurface.kt).

## Floating ball

The settings preview and ball share a transparent Theta mascot. Choose 36, 48 or
60 dp and 35–100% opacity. The touch target stays at least 48 dp while the mascot
moves. Turn off motion in settings to keep it still. Power saving and disabled
system animations also pause the mascot.

- Tap to open the menu by default. You can assign a question, screenshot or preset
  instead. A missing preset falls back to the menu.
- **New chat** on the wheel opens a separate, ungrouped draft, even if a project
  is selected. The request travels with the window launch and survives panel dismissal.
  The in-app **New chat** action still keeps the selected project.
- Double-tap to return to chat. Current requests take priority, followed by active
  executions and background monitors.
- Hold and slide toward a wheel action, then release to choose. Slide back to the
  center to cancel. Release without sliding to keep the wheel open for eight seconds.
  Tight spaces and large text use a scrollable list. The wheel offers new chat,
  screenshot, ask, pinned workflow, switch chat, stop task, hide today and settings
  when available. Stop only applies to the execution shown when the wheel opened.
- Drag to either edge to dock. Drop on the bottom × to hide until tomorrow or use
  **Show now** in settings to bring the ball back sooner.

After ten seconds the ball dims to 60% of its usual opacity by default. Set idle
opacity to 100% to skip dimming. Optional half-tuck starts after 30 seconds and
reverses on touch. The ball steps aside during screen capture, the assistant screen, task
progress overlays and recovery, and disappears when overlay access is lost.

## Vendor assistant integration

External vendor-assistant Hook integrations can launch the explicit alias
`io.github.bytejuno.thetacore.entry.AssistActivity` with action
`io.github.bytejuno.thetacore.action.QUICK_ASK`, using `Activity.startActivityForResult`
(or the Activity Result API) so Android supplies `callingPackage`. The host rejects a
missing platform caller, resolves that caller's installed application and rejects the
platform/SystemUI/settings/phone callers. Extras and referrer strings cannot establish identity. This grants only a
visible UI wakeup: it provides no callback IPC, data readback, tool dispatch, approval,
session selection or privileged capability. Background launch restrictions remain in force.
Hook installation and scope selection are separate from opening the visible UI.

## One-shot screen capture

The screen button and suggestions request a single `host/screen_capture`. Theta hides
the keyboard and assistant before capture, uses the existing durable tool/approval/resource gates,
and copies the validated image to the draft. It does not read the UI tree or send a model
request. Permission failures and resource/recovery blocks preserve the draft.

For a blank window, looking up the capture tool does not save a conversation. The
first accepted tool call and its private recovery target commit together. If that
write rolls back, the window can still use its original draft ID. After a committed
capture, recovery can find the call without adding an empty conversation to history.
The Activity never enables show-when-locked or dismiss-keyguard.
