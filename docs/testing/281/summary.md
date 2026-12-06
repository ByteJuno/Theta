# Issue #281 / PR #295 validation

- Implementation commit: `47c4767fe7beeb4aa5e28cf9d49ddc602e09bcae`
- Tested tree: `c0da6287a454069c65823e522ad7627384954d11`
- Main: `3a2c3e6dd38e98e1d738b4360c87ba127920954c`; returned head: `d848653bd38eed8997928341a6cddd5771f54e4b`; RETURN cursor: `IC_kwDOVkrS_s8AAAABvDI19w`.
- Remote reviewer branch and main verified as ancestors before final checks and again before commit. No protected file changes; existing reviewer additions retained.
- Hook sorting and attribution use registered identity plus priority captured inside the existing bounded hook worker. Callback patch/decision/result conversion, nested SDK interfaces, JSON and media copying are included in the same callback deadline. Faulty metadata/results skip only that hook; parent cancellation propagates. Existing ancestry and child-capacity handoff remain intact.
- Template registration freezes all SubagentTemplate fields and its allowlist during existing bounded metadata capture. Publication, activeTemplates and templateLookup share the frozen host value; identity/revocation checks and collision handling remain. No plugin getter runs during lookup/default completion.
- Added a suspendable execution-mode admission method to the internal agent-core protocol; normal runs and compaction both use it. SDK callback and conversion execute on existing bounded enable workers with a 5-second deadline and independent cleanup. Timeout/cancellation retain the actual worker slot and never accept its late result. No SDK ABI/signature/dependency change or new production worker pool.
- Four formal regressions fail on original production at returned head: patch getter timeout, priority exception isolation, raw template lookup, provider-mode cancellation. Reviewer diagnostic and raw logs retained outside Git; no Probe files copied into the checkout.
- GPU focused tests: 29 passed, 0 failed, 151.5 seconds through /opt/homelab-report/theta-gpu-test. Seven new regressions cover those four cases plus parent cancellation during metadata capture, blocked nested tool decision, and timeout retaining worker capacity/rejecting late results. Existing SDK integration, regression and HookSubagentRegressionTest assertions/timeouts retained unchanged.
- Complete Linux preflight: app 1533 tests and agent-core 803 tests; zero failures/errors, app skipped 0, core skipped 0. Fresh execution app=True, core=True; cached tasks are not claimed as fresh. UI resource check, storage fixture checks and lint passed; lint severities {'Warning': 203, 'Hint': 1}. Strict configuration cache. Duration 583.1 seconds.
- Source archive SHA256: `845e6833bb2ca3fd30dac8115a091573f90261de7df2ad906c468fdf2de59234`. Linux archive tree and committed tree match exactly. Local actual-origin/main static preflight and diff check passed immediately before commit. Publisher owns the unique docs/testing/281/summary.md; writer committed implementation/tests only.
- APK SHA: 未生成。
- 限制：未生成新 APK，未操作手机或模拟器，视觉未验证；本轮无界面布局或文案改动。本轮源码/单测结果不替代新提交 CI、独立审核及正式最终模拟器回归。未重跑 R8、SDK Maven 发布、API 1 旧插件免重编链接、verify-plugins.sh、paired-keep-size 或签名矩阵，未做 API33/真机验收。返回 head 的远端 CI build 为 CANCELLED、paired-keep-size 为 SUCCESS，不能视为完整 CI 通过；历史导航失败仍须审核端在最终构建重验。
- Evidence: `E:\Desktop\AI研究\theta-auto-loop\event-runs\572b4d2d-2ed6-46d1-9995-f0b445dd7e0d`. Earlier historical evidence remains in its original run directories with original SHA bindings.

- 第 14 轮独立审核保留此前 13 次退回记录。审核输入为 `27baef41314d38ff034c22fddb0802461eb4e891`；其生产代码与上列实现提交一致。固定 API 扫描通过（minSdk=33，hits=0）。
- 新发现并实测：重开带回放载荷的 SQLite 会话时，`canReplay` 同步阻塞运行线程，未进入回调超时边界。原实现 GPU 探针 `SdkReplayCancellationProbe` 1 项失败：回调预算 50ms，等待 300ms 未完成，取消后再等 300ms 仍未退出，模型请求数为 0。探针仅留未跟踪文件，失败输出保留在审核工具记录中。
- 审核修复提交：`6f7f502d5db6d649923662e26b2590d47ba7442d`；对应已跟踪源码树：`5cd6883ad8d56c9b36ad13ae0a4db98a1289124d`。普通请求和恢复重试经可取消的入口完成整个请求的回放兼容检查，复用现有有界 worker；超时不能接纳迟到结果，实际返回前保留槽位。新增两项正式回归，无 SDK 公开 ABI 或依赖改动。
- 修复后经 `/opt/homelab-report/theta-gpu-test` 执行 app 的 `SdkReplayCancellationProbe`、`SdkReplayAdmissionTest`、`SdkCallbackBoundaryTest`，以及 agent-core 的 `RunRecoveryTest`、`ToolResultReplayTest`：34 项通过，0 失败，GRADLE_EXIT=0。探针显示回调线程为 `theta-provider-replay`，300ms 内完成且可取消，模型请求数仍为 0。正式取消回归在 5 秒回调时限到达前取消，并验证阻塞 worker 仍占用容量。此后仅更新本摘要，未重跑已采信的完整测试。
- 本轮审核未生成 APK、未执行视觉或设备验收；最终提交的 CI 与模拟器回归仍由外层脚本执行，上述历史限制及失败证据继续保留。
