# Screen tools

Theta registers `screen_observe`, `screen_capture`, `screen_ui_tree`, `screen_zoom`,
`screen_wait`, `app_list`, `app_search`, `screen_tap`, `screen_tap_element`,
`screen_long_press`, `screen_long_press_element`, `screen_swipe`, `screen_scroll`,
`screen_key`, `app_launch`, and `screen_input_text` alongside the unchanged `screen_info`
tool. Existing host tool permission rules apply. Every tool shares the `screen` resource
across sessions. Reads (`screen_observe`, `screen_capture`, `screen_ui_tree`,
`screen_zoom`, `screen_wait`, `app_list`, `app_search`) use `READ`; mutating actions use
`DEVICE_CONTROL`. Discovery does not run `su` or prompt for Accessibility. Enable
**Theta screen control** in Android's Accessibility settings, or explicitly authorize a
Root tool invocation first.

## Backends, safety & observation loop

- An already confirmed Root environment is preferred for raw coordinate gestures and
  screen capture; Accessibility is preferred for in-memory UI tree observation,
  node-targeted element actions (`ACTION_CLICK`, `ACTION_LONG_CLICK`, `ACTION_SCROLL_*`,
  `ACTION_SET_TEXT`), and lightweight after-action observation.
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
- Images are JPEG, at most 1600 pixels on the long edge and 768 KiB. The host stores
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
