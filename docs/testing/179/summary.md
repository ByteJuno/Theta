# Issue 179 validation

Writer-tested implementation SHA: `e7d4e0ae37dc5933effd12ea2cbda47402181b7f`
Writer-tested HEAD tree: `aa68fee8d16ef842f400a010348fa904f3103bfc`
Current reviewed implementation SHA: `24f22359146018c7f15047bb4c09d06c312828e2`
Branch: `auto/179-floating-progress`; PR #193; base main `ff36db923493a523ce5f3936b4846af99fea783e`.
RETURN: https://github.com/ByteJuno/Theta/pull/193#issuecomment-7246161270

## Implemented behavior

- Optional floating task capsule, emergency stop, approval/recovery return entry, permission fallback and capture visibility hook.
- Runtime observes the real selected ChatSessionOwner from installation. Cold saved approvals and late-exit recoveries appear without model/tool replay; resolving or switching sessions clears the entry according to ledger semantics.
- Reviewer commit `e7d4e0ae37dc5933effd12ea2cbda47402181b7f` binds queued saved-stop operations to the exact pending request ID and revalidates it inside the chat operation gate. Old delayed clicks cannot cancel a successor request; current stop remains effective.
- This round fast-forwarded the full reviewer commit, verified main ancestry, and made no further implementation changes.

## Writer RETURN diagnosis and checks (before round 3 review)

- CI run 46191705563 attempt 1 failed in `:app:generateDebugUnitTestLintModel`: Maven Central returned HTTP 429 for `org.robolectric:nativeruntime-dist-compat:1.0.20`. The complete original failure log is retained. It did not report a source compilation or assertion failure.
- Retried only failed jobs on the same SHA. Attempt 2 is currently `in_progress`; no CI success is claimed. URL: https://github.com/ByteJuno/Theta/actions/runs/46191705563
- Full `python scripts/preflight.py`: passed in 192.4s with strict configuration cache and no build cache. Configuration cache was regenerated after JAVA_HOME changed and stored successfully.
- App: 952 tests, 943 passed, 9 skipped, 0 failures/errors; all 109 suites fresh this round.
- Agent-core: 734 tests, 733 passed, 1 skipped, 0 failures/errors; UP-TO-DATE with unchanged inputs, not rerun this round.
- UI resources: 778 English/Chinese keys. Lint: 0 errors, 113 warnings. Storage fixture source checks and Kotlin compilation passed.
- Reused reviewer GPU evidence: 16 tests, 0 failures, including the stale queued-stop regression and existing overlay/runtime checks. Reviewer verdict explicitly binds this result to `e7d4e0ae37dc5933effd12ea2cbda47402181b7f`. Reconstructed the recorded tested tree `d3b6a857d7ddfc58fd7de57d40cd9e7102349e43` by substituting only the pre-review-summary blob in an isolated index; exact match. No GPU or device rerun in this round.
- Final fetch: remote PR head and origin/main are ancestors of HEAD. Both open PRs remain independently tracked; no third task was selected.

## Preserved earlier counterexamples

- Original runtime test setup failures (Robolectric API call, duplicate open history and recovery semantics) were corrected without weakening assertions or increasing timeouts; their logs remain in the previous event run.
- Reviewer first probe fixture duplicated an open session. After correcting that fixture, the old code reproduced cancellation of a replacement approval; the committed request-ID guard preserved WAITING_APPROVAL and allowed the current stop. Tool/model counts stayed zero. Capture cancellation restored the window. Probes were not committed.
- Direct lookup of the reviewer's temporary tree was unavailable; exact reconstruction above resolved identity rather than assuming earlier evidence applied.

## Evidence limits

未生成 APK（APK SHA 未生成），未操作手机或模拟器，视觉未验证。本轮未改布局、文案或产品代码。GitHub 同一 head 的 CI attempt 2 尚在运行，不能记为通过；独立审核端仍须完成最终 CI、规定回归和 head/main 门禁。GPU 16 项为审核端既有、已核对源码树的定向结果，不是本轮重跑，也不是当前 APK 的像素/触摸/合成器验收。agent-core 734 项为输入未变的 UP-TO-DATE 既有 XML。中英文、小屏、大字体、明暗主题、OEM 悬浮权限、截屏残影、停止延迟、签名及 R8/API33 设备验收尚未在本轮验证。

Evidence directory: `E:\Desktop\AI研究\theta-auto-loop\event-runs\49c270e1-c67d-45fa-b454-5cca413adc68`.
Only this issue summary is committed; raw logs, JUnit XML, APKs and temporary probes are excluded.

## Independent review round 3 (2026-11-28)

- Input head `52722149500a7cca24db849c29e5166640571081`; two prior returns remain recorded. Its implementation matches the writer-tested commit above; only the summary differs. Historical suite results apply to those unchanged inputs, not to the new fixes below. The supplied API scan passed with minSdk 33 and zero hits.
- GPU `FloatingStopGestureProbe` failed before the fix: pressing Stop for `first`, rebinding the attached window to `replacement`, then releasing produced `stopped=[replacement]`. Commit `b9b6267` cancels pending input and clears the pressed state when task identity changes. The same probe then produced `stopped=[]`; the probe plus view/runtime suites passed 9/9. The committed regression covers held presses, posted clicks, fresh clicks, same-execution phase changes and direct accessibility clicks.
- GPU `FloatingInputRoutingProbe` failed before the second fix: after hiding the capsule for capture, an injected tap at the capsule's restored Stop position produced `captureHidden=true tapOverlayVisible=true targetClicks=0 stops=1`. Commit `24f2235` applies the existing visibility hook to taps, long presses and swipes, restoring the capsule only after backend exit. Both language descriptions explain this temporary hiding and the task notification's Stop action.
- After that fix, the input probe produced `captureHidden=true tapOverlayVisible=false targetClicks=1 stops=0`. The probe, overlay state and screen controller suites passed 13/13, covering success, failure, cancellation and waiting for actual backend exit. The separately committed `FloatingProgressInputTest` then passed 1/1, including assertions that the target receives the tap and the capsule returns afterward. No assertions were weakened and no timeouts increased.
- Final reviewed code/test tree before this summary update: `1b78cc62bcb448818bc9ec99aaca89a661553f3c`. Overlay resources have 12 paired, nonempty English/Chinese keys. Probes remain untracked and are not included in this tree.
- No APK or device run was produced. Visual appearance, OEM compositor timing and OEM background behavior remain unverified. The prior pending CI attempt is not claimed as successful; final CI, emulator regression and head/main gates remain outstanding for the outer review process on the final commit.
