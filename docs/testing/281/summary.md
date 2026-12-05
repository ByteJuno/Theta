# Issue #281 / PR #295 validation

- Implementation commit: `133735a748bfe575f882d9aec080e7fb1ebcc0b5`
- Tested tree: `e74307be2535e44154678253ef581b409ba6a392`
- Main: `3a2c3e6dd38e98e1d738b4360c87ba127920954c`; returned head: `8678704cb1d825f9d7e5ff92a7b5811e3ee1fbb4`.
- RETURN cursor: `IC_kwDOVkrS_s8AAAABu3OVew`.
- Integrated reviewer additions 3b68b76d and 8678704c before repair; preserved replay admission fixes and tests. Both fetched remote refs are ancestors. No protected files changed.
- Fixed emulator/lifecycle acceptance navigation after chat_plugins changed to Extensions and plugins. Detect destination title plus Import plugin before looking for the same-label drawer entry. Navigate only an enabled clickable text/ancestor, use visible clipped bounds, preserve legacy labels, reject ambiguous entries and require observed destination arrival. No timeout increase or acceptance bypass.
- Real failed review run 20261205-143022 retained outside Git: source 8678704cb1d825f9d7e5ff92a7b5811e3ee1fbb4, timeout after opening the drawer, screenshot showing current label, empty crash buffer. It is diagnostic evidence for the returned source, not acceptance of this implementation.
- Baseline existing ChatNavigation tests: 12 tests, 5 failing assertion/subtest results. Candidate observation suite: 58 passed on both Windows and Linux, including three additional formal tests for clickable-parent/clipping, non-action title/disabled/empty bounds, and all supported labels. Local preflight tests: 9 passed.
- Initial full preflight failed 1/1521 app tests: cancelledHookChildRetainsActualExitAndParentAdmission closed SQLite after tool slots drained but before the isolated hook finished child-run history cleanup. Retained failure XML/log. The test now awaits the child bridge return in finally and reopens all child sessions; existing slot/exit/cancel assertions and timeouts remain unchanged. No production lifecycle change. Focused theta-gpu-test validation: six HookSubagentRegressionTest cases passed.
- Full Linux preflight: app 1521 tests, agent-core 803 tests; zero failures/errors, app skipped 0, core skipped 0. Fresh execution: app=True, core=False. Strict configuration cache; lint {'Warning': 203, 'Hint': 1}; resource and storage fixture checks passed. Duration 592.0 seconds.
- Local actual-origin/main static preflight and diff check passed immediately before commit; committed tree exactly equals validated archive. Only acceptance script and formal tests committed; publisher owns the unique testing summary.
- APK SHA: 未生成。
- Limits: 本轮只修改验收导航脚本及回归测试（含 Hook 子运行的测试清理顺序），未生成新 APK，未操作手机或模拟器，视觉未验证。原始截图仅用于诊断退回 head，不能作为新提交视觉通过。正式最终模拟器导航、插件生命周期、签名矩阵以及新提交 CI 仍由独立审核端验收；未重跑 R8、SDK 发布、API 1 旧插件链接或 paired-keep-size。
- Evidence: `E:\Desktop\AI研究\theta-auto-loop\event-runs\f458b65b-caff-4d66-851f-fcc008e5c25a`.
