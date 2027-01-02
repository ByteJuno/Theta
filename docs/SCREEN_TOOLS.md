# Screen tools

Theta registers `screen_observe`, `screen_capture`, `screen_ui_tree`, `screen_zoom`,
`screen_wait`, `app_list`, `app_search`, `screen_tap`, `screen_tap_element`,
`screen_long_press`, `screen_long_press_element`, `screen_swipe`, `screen_scroll`,
`screen_key`, `app_launch`, `screen_input_text`, `screen_actions`, and `present_to_user` alongside
the unchanged `screen_info` tool. Existing host tool permission rules apply. Every
tool shares the `screen` resource across sessions. Reads (`screen_observe`,
`screen_capture`, `screen_ui_tree`, `screen_zoom`, `screen_wait`, `app_list`,
`app_search`) use `READ`; mutating actions and `present_to_user` use
`DEVICE_CONTROL`. Discovery does not run `su` or prompt for Accessibility. Enable
**Theta screen control** in Android's Accessibility settings, or explicitly authorize a
Root / Shizuku capability first.

## Backends, safety & observation loop

- Main-display screenshots prefer Accessibility. Explicit requests can fall back to
  Root raw capture and then PNG. Virtual displays reuse the daemon JPEG when no
  annotation, crop or resizing is needed.
- Root can issue gestures. Accessibility supplies live trees, native editor actions
  and gesture fallback. Indexed actions recheck the display size, package, window,
  label, state and bounds after any approval prompt. A moved target needs a unique
  match and a vacant former position. Stale targets require a fresh observation.
- Interactive vision runs can attach a screenshot to an empty, complete
  `screen_observe` tree when `includeScreenshot` is omitted. The image may go to
  the active model. Explicit `false`, unattended runs, missing or partial trees and
  password nodes disable this fallback. Protected frames are withheld from automatic
  results. Waits and routine after-action reads never request images.
- When Accessibility is connected, `screen_observe` and after-action reads deliberately
  avoid falling back to `uiautomator dump` so active accessibility services are not
  disrupted and Android 17+ `uiautomator` kills are avoided.
- Failed or interrupted writes report `UNKNOWN` and are never automatically replayed on
  the other backend. Root process-group receipts and Accessibility completion callbacks
  keep the worker and screen lease alive until actual exit, independently of the host's
  logical timeout/cancellation.
- Successful mutating screen actions wait briefly for UI settle and attach a compact
  `after` observation (`observationId`, `package`, `screenChanged`, `packageChanged`,
  `stagnantCount`, `nodes`, and reflection guidance when the screen stops changing).
- The controller watches events on the target display and reads once after a quiet
  period or a hard deadline. Without an event source it uses bounded polling.
  A missing `screenChanged` means that comparison was inconclusive. Matching
  prefixes of differently truncated lists do not prove movement.
- `scrollEvidence` distinguishes `moved`, `opposite`, `unchanged` and `unverified`.
  Direction comes from a matching scroll event on a single list or consistent
  displacement of at least two unique labels. A stationary view does not prove
  that the list ended.

## Batches

`screen_actions` validates one to five steps up front and holds one display for
the batch. Only the first step may launch an app or use an observation index.
Use `screen_wait` to check the exact package and/or visible text before a dependent
action. A text condition immediately after a launch also checks the target package
unless an explicit package is supplied. Dependent writes stay in the same app
unless a package wait verifies a transition. Untargeted typing and Enter require a
focused non-password editor. Indexed typing refuses password fields. An unmet wait,
rejected submission, unknown write or error stops the batch. Inspect `failedStep`
(zero-based), `completedSteps` and the reported effect before deciding what to do.
Never replay the entire batch after a partial write. Explicit scheduled tool
scopes must include screen read, screen input and device actions.

## Optional screen features

In **Settings → Device permissions → Screen control and Root**, local OCR and
skill replay start disabled. The screen model initially follows the conversation.

- **Local OCR** uses bundled ML Kit on the device for Chinese and Latin text when
  an interactive observation has fewer than three labeled nodes. It requires a
  complete Accessibility tree, no password nodes and an omitted `includeScreenshot`.
  The controller checks the page again after capture. On success, `ocrLines`
  includes up to 32 lines with bounds in original display pixels. These are
  untrusted labels, never node indices. The model receives recognized text.
  OCR takes precedence over automatic image attachment. The OCR frame stays
  local even on a four-second recognition timeout. Explicit screenshots still
  send images. Use `includeScreenshot=false` to suppress both implicit paths.
- **Fast screen control model** applies a separate model and reasoning preference
  to one main-chat task starting with `/screen `, for example `/screen 打开设置`.
  The selected provider receives the conversation context, attachments and tool
  outputs. A missing pinned model blocks that send. Ordinary chat and the
  transparent assistant keep their existing model choices.
- **Skill replay** is for explicit requests in an interactive chat. The host
  checks device-control approval for saving, replaying and deleting. Pass
  `saveAs` with three to five `steps`. Start with a package launch or package
  wait. Use only unique exact button labels, scrolling and waits in that app.
  A final wait must match an exact visible label in the same package. Only
  verified flows are saved. Example arguments for `screen_actions` follow.

```json
{
  "saveAs": "Open preferences",
  "steps": [
    {"action": "screen_wait", "waitForPackage": "com.example.shop"},
    {"action": "screen_tap_text", "label": "Settings"},
    {"action": "screen_wait", "waitForText": "Preferences"}
  ]
}
```

Request `screen_observe(listSkills=true)` alone to see names without reading the display. Pass only
`{"replay":"Open preferences"}` or `{"forget":"Open preferences"}` to
`screen_actions` to replay or remove a flow. Each replay locates buttons again.
Ambiguous targets, incomplete trees and password pages stop execution. Skills
store names, packages, labels and step options in private app storage per chat,
up to 64 flows across chats. Avoid sensitive labels. Raw gestures, input text,
screenshots and old observation indices cannot be recorded in a skill. Disabling
replay clears all saved flows. Tool calls and results remain in chat history.

## Coordinates, Set-of-Mark & tool media

- Coordinate tools (`screen_tap`, `screen_long_press`, `screen_swipe`, `screen_zoom`)
  accept `coordinateSpace`: `"normalized"` (`0..999` mapped to device display pixels,
  recommended when grounding from screenshots) or `"screen"` (original display pixels
  from UI tree bounds).
- `screen_observe(includeTree=true, includeScreenshot=true, annotate=true)` draws
  role-colored Set-of-Mark bounding boxes and numeric index tags (`0`, `1`, ...) onto
  the encoded screenshot matching the returned node `index` values.
- `screen_zoom` crops and upscales a region of the current display for inspecting small
  icons or dense text.
- JPEG output is limited to 384 KiB with a long edge of up to 1200 pixels for
  screenshots or 1440 pixels for zoom. The host stores
  them in the calling session's `BlobStore`.
- All four built-in model adapters support tool-result images: Anthropic (`tool_result`),
  OpenAI Responses (`function_call_output`), Gemini (`functionResponse.parts`), and
  OpenAI Chat Completions (a transient multimodal `user` observation message immediately
  following the tool batch when `supportsImageInput` is enabled).
- Outbound request projection retains only the latest 2 active tool-result images
  (`DEFAULT_ACTIVE_TOOL_IMAGE_WINDOW = 2`) and degrades older tool screenshots to concise
  placeholders without mutating durable history or user attachments.

## UI trees, text input & system prompt

- Trees retain visible actionable/text/description/hint nodes with sequential `index`,
  bounds, center, class, `resourceId`, `checked`, `selected`, `longClickable`, `focused`,
  `enabled`, and clickable/scrollable ancestor bounds. `isShowingHintText` is exposed as
  `hint` instead of `text`. Password text/descriptions/hints are omitted. Traversal is
  capped at 2000 nodes; output at 160 nodes and 24 KiB, with a truncation flag.
- `screen_input_text` supports optional `index` + `observationId`, `mode="replace"|"append"`,
  and `submit=true` (IME enter / `KEYCODE_ENTER`). Root fallback writes UTF-8 to a private
  temporary file via `ScreenClipboardMain` and sends `KEYCODE_PASTE`.
- When any screen control tool is present in a run's frozen tool catalog, `ScreenPrompt`
  appends concise screen-automation guidance to the system prompt.

## Background virtual display, routing & touch takeover

- During screen control, the floating capsule identifies the main screen, Theta itself,
  or the virtual display. A physical screen operation takes priority over a concurrent
  virtual session. Only physical control lights the screen edges. The app hides its
  overlays during automated input and capture, then restores the same task's controls.
- Tap the capsule to reveal actions. The pencil adds an instruction to the current chat,
  the diagonal arrow opens the controlling chat, the inward arrows dock the capsule,
  and the main-screen action switches between pause and resume. Other tasks have
  a red × to stop. Tap a docked capsule and use the up arrow to return it
  to the top. Approval and recovery titles open the relevant chat directly.
- After a successful main-screen action, a completed interactive conversation tries to return
  to its original chat on the primary display. A queued follow-up or goal continuation
  defers this until the last turn. Screenshots alone, virtual display work, explicit
  handoff to the user, unresolved effects, paused and unattended tasks never
  request a return. Use `present_to_user` to leave the page open for the user even
  if it is already on the main display. A locked device or a change of session
  prevents automatic navigation. Android can block a background launch even when
  the request returns normally. On Android 16, allowing Theta to display over
  other apps can help even with the floating bar off. When enabled, the result
  notification and floating card still open the same conversation by tapping.
- If the capsule is disabled or unavailable, Theta shows a hint in the foreground.
  In the background it requests a system Live Update and falls back to a standard
  notification when promotion is unavailable. Ordinary background tasks still prefer
  Live Updates. When you go Home from chat or the quick assistant during an ordinary
  run, Theta requests the system indicator before the activity stops. Returning cancels
  the early request. Opening the full chat, photo picker, camera or document picker
  does not issue an early request. The Home gesture checks current screen ownership
  and the active run’s approval and recovery records, even if the progress window
  still shows the previous status. Android decides whether to promote the notification
  and animate it.

- **Background virtual display (Root / Shizuku)**: Runs target apps on an isolated
  background virtual display so automated tasks do not interrupt the user on Display 0.
  An interactive live preview panel (available inside chat and the floating progress
  overlay) streams frames at up to 3 fps with direct tap/swipe forwarding, and stops
  capturing immediately whenever collapsed, hidden, or asleep.
- **Per-action `display` routing**: Screen tools accept an optional `display` parameter:
  `"auto"` (default), `"virtual"`, or `"main"`. Explicit `"main"` always routes to
  Display 0. Theta itself, SystemUI, and launchers always stay on Display 0. In `"auto"`
  mode, routing stays on Display 0 when virtual display is disabled, when the target app
  is already visible in the foreground on Display 0, or after the current run has switched
  to Display 0; otherwise it executes on the background virtual display.
- **Handoff to main screen (`host/present_to_user`)**: Tries to move the active app task
  from the background virtual display onto physical Display 0 via
  `ActivityTaskManager.moveRootTaskToDisplay` and switches the run's active canvas
  to `main`. If the task cannot be moved, launching the package instead may not
  restore the same page. Use it for checkout,
  QR codes, login, OTP/CAPTCHA, `FLAG_SECURE` screens, or pages requiring direct user
  viewing/takeover. Unavailable during unattended scheduled runs (`UNATTENDED_FORBIDDEN`).
- **Manual pause on the main screen**. The current conversation shows a progress row
  above the editor, including in quick entry. Tap **Pause** there or in the expanded
  capsule before taking over. Wait for **Screen control paused** while any in-flight
  action finishes. **Resume** keeps the same run and leaves unsent drafts untouched.
  Tap the status and chevron to open **Stop task**. With a draft, the send arrow
  offers **Queue message** or **Steer**. Queuing adds the message to the end of
  the list. Steering delivers compatible text after the current tool batch or
  gives the message priority after this turn finishes. Neither choice stops
  the current tool. A change of conversation or turn closes the menu.
  Without the overlay, the status at the top of Theta is also available.
  The agent must obtain a new screen observation before sending further input. A batch
  reports any steps already applied and does not automatically replay them. **Stop**
  still ends the run. Taps outside the capsule and cancelled accessibility gestures
  (including interactions with ad skippers) do not signal a takeover. Gesture failure
  is still reported to the caller. During a pause, other tasks cannot use the physical
  display or move an app onto it. Separate virtual display tasks can keep running.
