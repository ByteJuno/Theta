# Quick entry and assistant integration

Theta accepts Android `ACTION_SEND` and `ACTION_SEND_MULTIPLE` at
`io.github.bytejuno.thetacore.entry.ShareActivity`. Use `EXTRA_TEXT`, `EXTRA_STREAM`
and/or URI ClipData and grant read access. Only `content:` URIs from external
providers are accepted; file/network/self-provider/user-qualified URIs are rejected.
No persistent grants are requested. Contents are copied through the bounded,
one-shot attachment parser into the shared session composer, never sent automatically.
Unsupported, empty, unreadable or oversized attachments leave the existing draft intact.

The share alias also handles `ACTION_PROCESS_TEXT` for selected text. Sharing and
private shortcuts stage content in the composer. Expanding the quick window uses the
same chat owner and draft. The quick window targets 60% of the available window
height with a 360 dp minimum.

## Assistant and shortcut behavior

| Entry | Behavior |
|---|---|
| Quick Settings tile | Opens quick chat. The tile requests an unlock on the lock screen. |
| Android assistant (`ACTION_ASSIST`) | Follows the user's quick-window or full-chat preference. The launch can carry initial text or a voice-start request. |
| Floating ball and widget shortcuts | A private shortcut may prefill a prompt or request a screenshot. The shortcut path clears auto-send and automatic voice start. |
| Vendor assistant (`QUICK_ASK`) | Opens the visible UI after caller checks. The assistant-specific wakeup extras below do not apply. |

For `ACTION_ASSIST`, [QuickEntryContract](../app/src/main/kotlin/io/github/bytejuno/thetacore/entry/QuickEntryContract.kt)
reads `EXTRA_INITIAL_TEXT` with Android `Intent.EXTRA_TEXT` as a fallback.
An `EXTRA_AUTO_SEND` request still depends on the chat being unlocked for input,
a ready model and composer acceptance. If no message was sent, `EXTRA_AUTO_START_VOICE`
or the user's voice preference can request dictation. See
[QuickAskActivity](../app/src/main/kotlin/io/github/bytejuno/thetacore/entry/QuickAskActivity.kt)
and [ChatRouteSurface](../app/src/main/kotlin/io/github/bytejuno/thetacore/chat/ChatRouteSurface.kt).

The floating ball supports 36, 48 and 60 dp diameters with a minimum 48 dp touch
target, 35–100% opacity, and a tap action that opens the menu, asks a question or
invokes a preset. The default is a 48 dp ball at full opacity with a menu.
The preview and overlay share the solid-color startup mascot. A missing preset falls
back to the menu. The overlay hides during recovery or when overlay access is lost.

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

The screen chip is explicit one-shot user consent for `host/screen_capture`. It hides
the quick window before capture, uses the existing durable tool/approval/resource gates,
and copies the validated image to the draft. It does not read the UI tree or send a model
request. Permission failures and resource/recovery blocks preserve the draft. The Activity
never enables show-when-locked or dismiss-keyguard.
