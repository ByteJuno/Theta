# Quick entry contract (v1)

Theta accepts Android `ACTION_SEND` and `ACTION_SEND_MULTIPLE` at
`io.github.bytejuno.thetacore.entry.ShareActivity`. Use `EXTRA_TEXT`, `EXTRA_STREAM`
and/or URI ClipData and grant read access. Only `content:` URIs from external
providers are accepted; file/network/self-provider/user-qualified URIs are rejected.
No persistent grants are requested. Contents are copied through the bounded,
one-shot attachment parser into the shared session composer, never sent automatically.
Unsupported, empty, unreadable or oversized attachments leave the existing draft intact.

The Quick Settings tile and Android default assistant (`ACTION_ASSIST`) open the
same half-height chat surface. Expand uses the application's existing chat owner and
composer; there is no second model or session writer. Android assistant context extras,
automatic screenshots, caller session IDs and auto-send flags are never consumed.

External vendor-assistant Hook integrations can launch the explicit alias
`io.github.bytejuno.thetacore.entry.AssistActivity` with action
`io.github.bytejuno.thetacore.action.QUICK_ASK`, using `Activity.startActivityForResult`
(or the Activity Result API) so Android supplies `callingPackage`. The host rejects a
missing platform caller, resolves that caller's installed application and rejects the
platform/SystemUI/settings/phone callers. Extras and referrer strings cannot establish identity. This grants only a
visible UI wakeup: it provides no callback IPC, data readback, tool dispatch, approval,
session selection or privileged capability. Background launch restrictions remain in force.
It neither installs a Hook nor relaxes DESIGN section 9; any future callback/capability
channel needs separate authenticated admission and scope verification.

The screen chip is explicit one-shot user consent for `host/screen_capture`. It hides
the quick window before capture, uses the existing durable tool/approval/resource gates,
and copies the validated image to the draft. It does not read the UI tree or send a model
request. Permission failures and resource/recovery blocks preserve the draft. Lock-screen
tile launch requests unlock; the Activity never enables show-when-locked or dismiss-keyguard.
