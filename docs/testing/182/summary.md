# Issue 182 validation

Implementation: `1c584070641e67f6fe4e8ad5ed5fcc5cf360ddfd`
Tested tree: `d97f6976c445c155426ccad5cab94db897eef471`
Branch: `auto/182-scheduled-automation`; PR #205 RETURN `IC_kwDOVkrS_s8AAAABsGbpMg`.
Trusted reviewer cumulative code-return count: **3**.

- Fixed plugin metadata timeout reporting: publish the host diagnostic before marking the initial registration failed and completing its startup barrier. This orders the diagnostic before both normal startup waiters and concurrent registration reconciliation. The callback remains outside the bridge lock; the production callback is the existing nonthrowing host logger. Background actual-exit waiting and pending registration resumption are unchanged.
- Retrieved and preserved the original reviewer run `20261129-102421` log and PluginToolBridgeTest XML at remote head `9b4f7e35dca588be468bcc220719ef1958b27166`. The failed assertion is precisely PluginToolBridgeTest.kt:1290 (timeout diagnostic absent immediately after attachCatalog returned). Original reviewer result: 14 plugin tests, 1 failed; VERIFY_S1_EXIT=1, signatures skipped. This is retained as a failure, not reclassified as a pass.
- Added one deterministic regression covering both startup attachCatalog and later plugin enable/awaitInitialPass. A gated diagnostic callback plus an Unconfined waiter exposes early completion without probabilistic reruns. Baseline production code failed the new assertion in the targeted red run (1 test / 1 failure, 69.9s). After the fix, both scenarios verify the diagnostic is visible before returning while the hung metadata worker is still running, and the queued registration resumes only after actual exit. Original assertions and 200ms/2s/1s timeouts remain unchanged.
- Specified GPU entry `/opt/homelab-report/theta-gpu-test`, TEST_HOST=gpu, GRADLE_EXIT=0: **25 tests, 0 failures**, 107.7s. Covers PluginToolBridgeTest (including the original failure and new regression), PluginExecutionBudgetTest, PluginWorkerBudgetTest and FrozenToolCatalogPersistenceTest. Candidate archive tree equals the committed tree above.
- Full `python scripts/preflight.py` passed in **252.1s**: app **1095 tests / 9 skipped**, core **743 tests / 1 skipped**, zero failures/errors; all XML copied fresh from this run. Storage fixture verification/compile, paired UI resources, lint (0 errors / 119 warnings), strict configuration cache and no build cache passed. The existing external ASCII Windows JVM temp-directory workaround was used without test exclusions.
- Fetched and incorporated all reviewer commits through `9b4f7e35dca588be468bcc220719ef1958b27166`, including scheduled edit-state repair `6ed200d64844f9fc4e7152c1d19781551c2ab206`. Latest main `a7a42a85f44418be33b7e77635f38f28d6e47a7d` is included. Fetch before final checks and before commit found both refs included; final GitHub check found the same head, RETURN cursor, no reviews/inline comments and two open tracked PRs (#205/#207). No protected files, shared strings or host entry files changed in this repair.
- Only the two plugin Kotlin implementation/test files were committed. The writer did not edit or commit this repository summary, push, create/update a PR or merge to main. PR207 tracking remains byte-for-byte equivalent as parsed JSON. Publisher owns summary recording and publication; independent reviewer owns CI, prescribed regression and merge.
- Evidence directory: `E:\Desktop\AI研究\theta-auto-loop\event-runs\37376ebc-7bce-421d-84cd-edb170355eb0`. Original reviewer failure, deterministic red log/XML, GPU log/report, final preflight log/XML/report, commit log and validated-implementation.json are preserved. Initial PowerShell display truncation/encoding was corrected by reading UTF-8; rg was unavailable, so git grep/Python were used. These command issues did not modify repository code.

未生成 APK（APK SHA 未生成），未操作手机或模拟器，当前构建视觉未验证。本轮只修复插件桥接诊断的并发顺序，不新增界面。定时任务的当前 APK 通知/管理/恢复界面、厂商后台限制、WorkManager 系统交付、真实服务商、API33 设备、R8/签名及新 head CI 和正式最终回归仍待发布器与独立审核端；GPU JVM 测试不替代设备验收。原有 UNKNOWN 隔离、无人值守授权和实际退出前资源占用边界不变。

Publisher must fetch/recheck remote PR branch and main, record this unique summary and publish; a changed ref requires alignment and affected validation before publication.

---

Historical validation and reviewer evidence (original SHA bindings retained):

# Issue 182 validation

Implementation: `996ddfa84502fc4f8da3b4ed808e513ce13e1815`
Tested tree: `6298108b18dedff82d50fd80511efffe08f109a2`
Branch: `auto/182-scheduled-automation`; PR #205 conflict RETURN `IC_kwDOVkrS_s8AAAABsF9THA`.
Reviewer code-return counter remains **2**; this additional conflict RETURN is recorded separately, not substituted for the trusted reviewer counter.

- Fetched and incorporated reviewer implementation `858a9fa4e21507a99e5a76d7bb7932a1e7f5426c` and its summary head `66d3873380cff201062343b11f269e18d91fc3c8` before merging latest main `a7a42a85f44418be33b7e77635f38f28d6e47a7d`. Read all PR comments/reviews/inline comments and confirmed the same head and waiting_writer state from the trusted reviewer. A second fetch before commit found unchanged refs and no new comments.
- Resolved three conflict regions in ChatComposer.kt and ChatSessionOwner.kt. Preserve main's queued sends/fork controls and the reviewer's stopped unattended recovery restrictions. Keep both scheduled recovery projection and fork blocking, scheduled context overrides and single-line controls wiring. No new strings, dependency versions, permissions or protected files were changed by the resolution.
- Added three regressions: successful scheduled completion hands a queued user request to ordinary foreground presence and the old stop token cannot cancel it; cancellation and terminal failure retain the queued request behind unattended recovery, including explicit send-held attempts. Canceling the queue does not re-enable the stopped session composer. Original assertions and 10-second timeouts remain intact.
- Required GPU entry, host gpu: **118 tests, 0 failures**, 143.6s. Covers ChatScheduled*, ChatSessionOwnerTest, ChatCompactLayoutTest, ChatControlSurfacesTest, ScheduledTasksTest, WorkTaskSchedulerTest and Automation*Test. Includes existing English/Chinese small-screen and large-font semantic/interaction checks; no current APK visual claim.
- Full `python scripts/preflight.py` passed in 217.8s: app **1092 tests / 9 skipped**, core **743 tests / 1 skipped**, zero failures/errors. Storage fixture verification/compile, paired UI resource verification, lint (0 errors / 119 warnings), strict configuration cache and no build cache passed. App XML is fresh from preflight-r2; core was UP-TO-DATE in r2 and its fresh preflight-final XML is reused because the only intervening change was the app test fixture. No core source or inputs changed. Existing external ASCII Windows test-temp workaround retained without exclusions.
- Failure history this round: initial main merge stopped before changes for missing committer identity; retried with the required per-command ByteJuno identity. First candidate GPU ran 118 with one failure, and first full preflight ran app 1092 with the same one failure: the new failing-model fixture threw a transport exception whose retry entered the successor wait and timed out. The corrected fixture emits terminal INVALID_REQUEST, preserving the single-request, queue-hold, presence and timeout assertions. Final GPU and preflight pass. Raw first-attempt logs/XML remain in this directory. The main-imported ChatFork.kt trailing blank line is unchanged from main; whitespace checks relative to main pass.
- Exact committed tree matches the final GPU archive and local checked candidate. This merge retains upstream docs from existing commits; the writer did not edit or stage a new docs/testing/182/summary.md. Publisher owns recording this replacement summary and pushing. No device access, PR creation/update, push or merge-to-main was performed by the writer.
- Evidence: `E:\Desktop\AI研究\theta-auto-loop\event-runs\0838dd8e-2af7-437c-8fb0-8cb211120f2d` (gpu-final/r2 JSON/logs, preflight-final/r2 JSON/log/XML, final-ref checks, reviewer-state.json, validated-implementation.json and commit.log). All earlier failure history and evidence bindings are retained below, not reassigned to the current implementation.

未生成 APK（APK SHA 未生成），未操作手机或模拟器，当前构建视觉未验证。仍需在当前 APK 核对聊天排队/恢复控件、定时结果通知、人工核对入口在中英文、小屏、大字体与明暗主题下的显示；Compose/Robolectric 的语义与交互测试不替代当前 APK 截图及设备验收。厂商锁屏后台限制、WorkManager 系统交付、真实服务商、API33 设备、R8/签名、远端新 head CI 与规定最终回归仍待发布器及独立审核端。WorkManager 非精确定时，UNKNOWN 隔离与无人值守授权保持原有边界，不保证外部副作用 exactly-once。

Publisher must recheck remote branch/main, record this single summary and publish; independent reviewer owns new-head CI, prescribed regression and merge.

---

Historical validation and reviewer evidence (original SHA bindings retained):

# Issue 182 validation

Implementation: `1e92cb8159516977aea919fdc5b0f9d70fa06a10`
Tested tree: `503ac760472a9ff142ee32e910ef6e8e739694ee`
Branch: `auto/182-scheduled-automation`; PR #205 RETURN `IC_kwDOVkrS_s8AAAABsFbhRQ`, cumulative return count: **2**.
Aligned remote PR head `27dfa351c7e3e6ddd9ca0525527d1739168bd31f` and main `3e4e03e4d18a360870d27ac526b6affb7204611d` before final validation. Both are ancestors; no merge required. Nine implementation/test/resource files committed; no summary, protected files or probes committed.

- Fixed periodic status refresh to use the admitted scheduled presence, matching initial/tool updates and completion/cancellation/failure cleanup. Scheduled runs no longer start an unowned ordinary chat foreground service. Subsequent interactive runs still use ordinary presence. Existing stale stop-action regression remains intact.
- Added explicit stopped unattended-call recovery cards in the result session, based on all durable pending recoveries rather than the current message page. Late-exit updates refresh the recovery projection; no resolution is offered before actual exit. Selected-session/call identity and current recovery request revision are checked before the existing host ledger persists the decision.
- Verified-clear releases the existing resource barrier; accepting uncertainty retains exclusive isolation and displays that state. The original effect, invocation identity and exit evidence remain unchanged. Neither action replays a call, starts a model request, enables recurrence nor grants permission. Unattended continuation/approval restrictions remain intact.
- GPU final candidate: 24 tests, 0 failures, 110.8s via `/opt/homelab-report/theta-gpu-test` (host gpu). Covers normal completion/cancellation/failure and repeated timer refresh; old stop token isolation; UNKNOWN exclusive-resource blocking before confirmation and after accepting uncertainty; wrong-session/stale-request rejection; persistence/reopen; new explicit request after verified-clear; recovery outside history paging; English and Chinese small-screen/2x-font dark-theme confirmation interactions. No original assertions or timeouts weakened.
- Full `python scripts/preflight.py` passed in 320.2s. app 1074 tests / 9 skipped; agent-core 738 / 1 skipped; 0 failures/errors. Storage fixture verification/compile, paired UI resources, lint (0 errors / 119 warnings), strict configuration cache and no build cache passed. Existing external ASCII Windows test-temp workaround used without exclusions. Committed tree equals tested GPU archive; worktree/index unchanged through final checks.
- New failure history: gpu-r1 stopped before tests because the new fixture called suspend initialization outside a coroutine; fixed using the existing runBlocking test pattern. gpu-r2 passed 24 tests. Final UI placement/acknowledgment feedback changes were retested by final GPU and preflight. A read-only JVM thread attachment attempt was denied by Windows while preflight was running; preflight subsequently completed normally. Logs retained.
- Reviewer round-2 history retained: initial 2 probes had 1 additional recovery assertion failure due to a leftover paused step yielding BUSY; after explicitly stopping that step, 3 probes passed and confirmed the defects; 1 license probe passed. These probes were not submitted. Reviewer verdict and raw log copied to this output directory.
- Prior round-1 evidence remains bound to implementation `29b679a8ab68abc66b1571f1a8ac4ec619237dbe`, not transferred to this commit. Its four fixes and final 17-test GPU / 1067-app / 738-core preflight passed. Earlier gpu-r1 used baseline index after a staging-count assertion and is not candidate evidence; gpu-r2 and navigation-r1..r3 had a synchronization timeout; navigation-r4 diagnostic was rejected by the UI scanner; navigation-r5 corrected host request-key/composed-page synchronization without increasing timeouts. Earlier JVM-exit evidence remains in event-runs/e4344ff4-b4f6-4928-9cf0-50b6f26107cf; full prior summary is retained locally as previous-summary.md.
- Current evidence: `E:\Desktop\AI研究\theta-auto-loop\event-runs\9db87286-e3cd-44e5-9e19-277d16adb6d2` (gpu-final.json/log, preflight-final.json/log/XML, validated-implementation.json, commit.log, review-verdict.json/log). Prior evidence: event-runs/eda41593-80fb-4984-99df-d448f072e1cc.

未生成 APK（APK SHA 未生成）；未操作手机或模拟器。当前构建视觉未验证，仍需核对实际系统通知的结束清理，以及结果会话中人工核对入口在中英文、小屏/大字体和明暗主题下的实际显示。Compose/Robolectric 仅验证语义和交互，不替代当前 APK 截图与设备验收。厂商锁屏后台限制、设备冷启动/WorkManager 系统交付、真实服务商、API33 真机、R8/签名、当前实现远端 CI 与正式最终回归仍待发布器及独立审核端。WorkManager 非精确定时；人工核对不重放任务、不恢复周期、不更改历史 UNKNOWN 结果或放宽无人值守授权。

Publisher must record this single summary, fetch/recheck both remote refs, then publish. Independent reviewer owns CI, final regression, acceptance and merge.

## 独立审核第 3 轮（2026-11-29）

- 审核输入 `93fe7565939ce05d678fea4d10bd02a79e717990`；与上方已验证实现 `1e92cb8` 的差异仅为本摘要，测试树哈希一致。因此采信已有测试及上一轮许可证探针结论；新增的 WorkManager 两项依赖仍为 2.12.0（Apache-2.0），本轮没有升级依赖。累计退回仍为 **2**，本轮直接修复。
- 探针确认两个同源界面缺陷：无人值守任务因截断暂停后仍能编辑和点击发送，但内核拒绝请求；独占资源受阻留下待处理工具步骤时仍显示“继续保存的工具步骤”，点击同样被拒绝。修复输入可用性与待处理步骤展示，增加中英文停止/新建会话指引，不改无人值守准入、恢复权限、隔离或重放规则。实现提交：`858a9fa4e21507a99e5a76d7bb7932a1e7f5426c`。
- 失败历史：首跑 2 项探针中 1 项失败，原因是审核探针错误假定成功完成后的任务链仍禁止新请求，并在异步请求结束前观察状态；迟到退出核对探针通过。改为区分完成和暂停、等待执行结束后，2 项探针通过：完成后的显式新请求成功，暂停后的发送确实被拒绝。另一个界面探针首跑因测试夹具公开成员暴露 internal 类型而编译失败（0 项执行）；限定夹具可见性后 1 项通过，确认无效继续按钮。未放宽超时或删除原有断言。
- 修复后使用指定 `/opt/homelab-report/theta-gpu-test :app:testDebugUnitTest` 运行 `ChatScheduledBoundaryProbe`、`ChatScheduledPendingProbe`、`ChatScheduledPresenceTest`、`ChatScheduledRecoveryTest`、`ChatCompactLayoutTest` 和 `ChatRecoveryTest`：`TEST_HOST=gpu`，`GRADLE_EXIT=0`，**16 项、0 失败**。覆盖两处控件修复、完成后新请求、停止后新建会话、实际退出前禁止核对及迟到退出自动展示核对、普通聊天和冷恢复。探针输出与结论一致；Probe 文件未暂存或提交。
- 中英文定时任务资源各 60 项且键一致，`git diff --check` 通过。固定 API 扫描已通过（minSdk=33，0 命中）。原有全量测试结果不转记为审核修复后的全量结果；本轮没有生成 APK 或取得当前构建截图，视觉仍未验证。最终提交的规定回归由外层脚本执行，厂商锁屏调度和真实服务商行为留给真机试用。

## 当前 head 独立复核（2026-11-29）

- 审核输入 `248d34f19ba353edabbb1353f2d7d5c2855952f7`，base `a7a42a85f44418be33b7e77635f38f28d6e47a7d`。已读全部生产代码差异、相关协议与设计章节及新增测试。输入与已测实现 `996ddfa84502fc4f8da3b4ed808e513ce13e1815` 仅摘要不同，已核对其树为 `6298108b18dedff82d50fd80511efffe08f109a2`；采信上方 118 项受影响测试及完整预检，不重复执行。累计代码退回仍为 **2**，本次直接修复。
- GPU 探针 `ScheduledEditProbe` 确认保存竞态：旧编辑快照在一次运行结束后保存，会清空新结果会话和最近运行时间；结束状态为 ATTENTION 时还把 `enabled=false` 改为 `true`，重新安排后续执行。首跑 `TEST_HOST=gpu`、`GRADLE_EXIT=0`，1 项通过；断言及 PROBE 输出共同确认缺陷，并非正确行为的通过证据。
- 修复提交 `6ed200d64844f9fc4e7152c1d19781551c2ab206`：保存只从编辑器取名称、提示词、计划、模型和人设，保留门锁内读取到的最新启用状态、结果状态、会话、摘要和运行标识。已停用任务保持无下次调度；运行中仍拒绝编辑。新增两项持久化回归，覆盖五种结束状态、手动停用、冷恢复、旧请求拒绝及显式重新启用。原有断言与超时未改动。
- 修复后指定入口 `/opt/homelab-report/theta-gpu-test :app:testDebugUnitTest` 运行 `ScheduledEditProbe`、`ScheduledTasksTest`、`AutomationEditorTest`、`WorkTaskSchedulerTest`：`TEST_HOST=gpu`、`GRADLE_EXIT=0`，**15 项、0 失败**。探针确认 COMPLETE 保留结果，ATTENTION 保持 `enabled=false`、`nextAt=null` 且保留新结果。本轮 GPU 无失败；上方历史失败记录保持原样。探针未暂存或提交。
- 固定 API 扫描通过（minSdk=33，0 命中）；中英文资源各 60 项，键一致；`git diff --check` 通过。新增的两个 WorkManager 依赖仍为 2.12.0，复用上一轮 Apache-2.0 许可证探针证据；存储使用现有 DataStore。本次未生成 APK，当前构建视觉仍未验证；旧全量结果未转记为修复后的全量结果，最终提交的规定回归由外层脚本执行。
