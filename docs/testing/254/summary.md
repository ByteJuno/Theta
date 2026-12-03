# Issue 254 validation

Implementation SHA: `8cf7372b25354dfad6d6d08cec86ac629546bcfb`
Tested tree: `89047f0291594d3cec6e4b67dd703313fec23460`
Base: `66361dd3fe6c63b7f7ecce8952547340b1024588`
Preserved remote PR head: `bb0be39dec26d9d2ce7f094917f2fe2132b65511`
Branch: `auto/254-compose-motion`

Resolved RETURN `IC_kwDOVkrS_s8AAAABt-vluA`: outgoing animated pages immediately dispose their independent Dialog, ModalBottomSheet and DropdownMenu roots through ThetaPageWindow. All explicit windows below animated host routes adopt the boundary. Top-level MainActivity/HostToolDialog windows remain independently owned. Outgoing history collection stops when the page becomes inactive. No new dependencies, resources or protected-file edits.

- Full `python3 scripts/preflight.py` passed on a Linux GPU-host checkout with the exact committed tree: 543.0 seconds; strict configuration cache stored.
- App: 1,362 tests, no failures/errors/skips, fresh execution. Includes 4 new ThetaWindowMotionTest and 11 ThetaMotionTest cases. Agent-core: 792 tests, no failures/errors/skips, FROM-CACHE on unchanged inputs; no new-execution claim.
- New tests use actual Compose touch dispatch: active outline and regeneration positive controls, session switch paused at 48 ms, absent outgoing window/semantics and no stale older/fork callbacks, new-session menu still works, and focused Dialog removed while its host page still draws. English and Chinese outline scenes are covered.
- Related history/motion/reading focused tests passed 21/21 before final preflight. UI resource verification: 1,215 paired keys. Lint: 0 errors, 168 warnings, 1 hint. Storage source check passed; compile FROM-CACHE. Windows static preflight passed immediately before commit; tested/committed tree equality verified.
- Inspected native Robolectric API33 screenshots of active outline and 48 ms session exit in English light 360dp and Chinese Hyper dark 320dp. Search and earlier-history actions readable, outline window absent on exit. Final-tree screenshots are byte-identical to inspected renders. Host Chinese content uses fontScale=1.6; separate dialog inherits platform density, so full-app large-font window acceptance remains unverified.
- Host APK: not generated; SHA not applicable. No phone/emulator, API33-device, R8 or release validation. No full-app visual or physical smoothness claim. New-head CI, paired-keep-size and final emulator review remain required.

## Retained failures and scope

Reviewer original `bb0be39dec26d9d2ce7f094917f2fe2132b65511` evidence records oldOutlineActions=1, oldOutlineTouchLoadedSessions=[two], oldRegenerateActions=1 and staleForkCallbacks=1. Full reviewer log/verdict and both failed GPU commands retained in this run. No Probe file committed.

This round's initial history fixture incorrectly called internal storage APIs (compile failure), then used one append transaction with no older cursor (2 failed assertions). Corrected to AndroidAgentStore and separate append transactions. The extra Dialog fixture used an unbounded AlertDialog within a short animated host and failed default idling; replaced with a fixed-size Compose Dialog opened by real touch. Original logs/XML retained. No assertion deletion, timeout increase, protected-file bypass or device-success substitution.

Prior conflict, focus/download-cancel and original implementation failure history remain in `previous-summary.md`, with original evidence under runs edac08f7-0e90-4479-8574-9b39ad1eb54e and c28ae0c2-41d6-4221-a3fa-a46198b5cf5c. Existing reviewer corrections remain in ancestry.

Raw evidence: `E:\Desktop\AI研究\theta-auto-loop\event-runs\8076452b-ef57-42b5-a0f1-b471aed78045`. Final XML/lint/screenshots: `preflight-evidence-motion254-windows-preflight-irlfdB`. Binding/counts/inspection: preflight-binding.json, preflight-counts.json, validation.json, visual-inspection.json. Raw artifacts remain outside Git; publisher owns this unique summary.

## Independent review, round 2

Reviewed head `51584a6f9fefdaae935c918c6c773a4c5d802ae5`, base `aa3a4c777c2a9088d3a2eb13f18a17b39b4bf5ea`; one previous return. The writer's tested tree matches implementation commit `8cf7372b`, and the motion implementation/tests were unchanged by the main merge. The supplied API33 scan passed.

- A real touch held across page/session retirement bypassed the newly inserted pointer interceptor. Initial GPU probes reported `hostGesture callbacks=1 oldPageStillLive=true` and `historyGesture loadedSessions=[two]`. The interceptor now participates in hit testing from pointer-down and reads the current page activity for every event. Fixed probes reported zero callbacks and an empty loaded-session list.
- Long-pressing a message then switching sessions left two live selection-handle Popup windows at 48 ms. A real drag moved the retired handle from x=0 to x=23.5. Forced focus clearing removed both windows, establishing that focus inside the scroll container survived the previous page-level property. Each motion target now tracks a focus group and clears focus only while its own retired subtree still owns it. The fixed selection probe reported two active popups and zero outgoing popups.
- Added five permanent regressions covering held host/history touches, focus below a settings scroll container, incoming autofocus with actual keyboard input, and selection-window removal. Existing window, motion and compact attachment checks passed with the repair. GPU execution of `ThetaMotionTest`, `ThetaWindowMotionTest`, `ThetaGestureMotionTest`, `DocumentComposerLayoutTest` and the selection probe passed 23/23. After promoting the selection regression, the final `ThetaWindowMotionTest` passed 5/5. Together these cover 23 distinct permanent tests plus the selection probe.
- Initial selection fixtures failed in Robolectric platform magnifier rendering (`Surface.destroy`, then `Bitmap.setHasAlpha` in legacy graphics). The final selection test uses a method-scoped Magnifier shadow for drawing only; selection windows, focus and touch dispatch execute normally. Original failure output remains in the reviewer run, and the Probe file remains untracked. Existing assertions and timeouts are preserved.
- Visual coverage remains the writer's component renders. The reviewer checks establish input/window behavior and preserve the previously stated full-app, device, release and physical-smoothness limits. Final emulator regression remains with the outer runner.
