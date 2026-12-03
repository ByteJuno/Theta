# Issue 254 validation

Implementation SHA: `f2d9bb1e74ea5df0a12ec9f2f28f760610fbbc69`
Tested tree: `3a77791da41f34e330b0d0ae1da989b96274fff7`
Base: `223aac45a8b514b30c36d83b526dc65aa631f2c4`
Branch: `auto/254-compose-motion`

Added bounded Compose page, session, disclosure and send/stop motion. Plugin pages remain outside the host transition and dispose immediately when revoked. No new dependencies, strings or protected-file edits.

- Full `python3 scripts/preflight.py` passed on an isolated Linux checkout whose Git tree was checked equal to the local staged/committed tree; 489.0 seconds. Strict configuration cache enabled.
- App: 1,341 tests, 0 failures/errors/skips, fresh execution. This includes 7 ThetaMotion tests and 18 QuickEntryActivity tests. Agent-core: 788 tests, 0 failures/errors/skips, FROM-CACHE on unchanged inputs (not fresh execution).
- UI resources: 1,191 English/Chinese keys. Lint: 0 errors, 164 warnings, 1 hint. Storage fixture source verifier and Kotlin compilation passed. Windows static preflight and diff checks passed before commit.
- Native Robolectric API 33 frames: Material 3 English/light and Hyper Chinese/dark, 320dp/1.6 font for Hyper, push/pop at transition time plus settled states. Six PNGs are bound to this tested tree in validation.json. Visually inspected navigation frames; final captures match inspected frame bytes. No device smoothness or full-app visual acceptance is claimed.
- Host APK: not generated; APK SHA: not applicable. No phone/emulator/device/R8/release validation. Independent CI and final emulator regression remain pending.

Failures were preserved, including optional animation label resource-scan rejection, initial brace error, new-test fixture/clock/shader corrections, and the first full preflight lifecycle-thread failure. QuickEntryActivityTest now uses the existing Compose v2 dispatcher with frame pumping only for measured visible views; camera/revocation tests retain their assertions and five-second deadlines. Its focused 18/18 passed before the final full run. One interim v2 run hit ShadowTrace heap exhaustion on an unmeasured Activity; the test frame pump was corrected, with no heap or timeout increase.

Raw evidence: `E:\Desktop\AI研究\theta-auto-loop\event-runs\c28ae0c2-41d6-4221-a3fa-a46198b5cf5c`; final XML/lint/screenshots: `preflight-evidence-motion254-preflight-oGnTAJ`. The publisher owns this unique summary; raw logs/XML/PNGs are not committed.

## PR 285 review, round 1

- Reviewed head `8b965b2f67b0d09db1830eb245c81931b143716f`. Two GPU probes failed before correction. In Discover during staging, the list overlapped the cancel button and a touch produced zero cancellations. After navigation to settings, the outgoing text field retained focus and a key changed `draft` to `drafta`.
- Restored a vertical layout around Discover content and disabled focus for inactive motion targets. Added both interaction regressions to `ThetaMotionTest`.
- GPU verification passed 46/46 tests across `ThetaMotionTest`, `PluginsScreenTest`, `QuickEntryActivityTest` and two untracked `ComposeMotionReviewProbe` cases. Cancel now receives one touch callback, and outgoing focus is released with `draft` preserved. Both probe failures remain recorded above. Probe files and raw evidence are excluded from Git.
- Verified tracked implementation tree before this summary update is `0b38f27661e20fe8680972bf3795f63db209ff5e`, with the two untracked probes also included in the GPU run. This focused verification covers the reviewer patch. The earlier full preflight applies to the original implementation tree recorded above.
