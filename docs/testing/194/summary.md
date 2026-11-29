# Issue 194 validation

Implementation SHA: `33c6437491b0ee55fda0dd003b84005b1cabb88a`
Tested tree: `afbf4d14173f71c26edfd66644196f9c7c7030ea`. PR #206 RETURN comment: https://github.com/ByteJuno/Theta/pull/206#issuecomment-7253140538

The fork imports a read-through prefix as one message or a complete tool-call/result pair per batch. All history batches, call indexes, context and recovery identity commit in one SQLite transaction. Serialized UTF-8/framing is counted without allocating the encoded batch and the existing 8 MiB runtime ceiling remains unchanged. Attachment roots are copied incrementally; only referenced invocation records are read. Original history, invocation records and replay payloads remain intact.

Validation on this implementation: `python scripts/preflight.py` passed in 251.99s. App: 1062 tests, 9 skips, 0 failures/errors. Agent-core: 743 tests, 1 skip, 0 failures/errors. Five new regression tests pass. Lint: 0 errors, 115 warnings. UI resources: 812 paired keys. Storage-fixture verification/compilation passed. Strict configuration cache stored; no build cache. Existing external ASCII temporary-directory configuration used for Windows native loader; no test exclusions. Candidate files and tree were unchanged throughout final validation and match the implementation commit.

Coverage: >8 MiB history forks and pages, database reopen restores recovery identity, bounded summary resumes model generation, source digest/revision unchanged; actual chat regenerate/edit entry paths; complete tool pairs and opaque replay; interruption during batch write, before commit and after commit; oversized escaped pair, duplicate call IDs and unpaired calls rejected with no partial history. Existing content/ledger and chat owner regressions also passed.

Failure evidence retained outside Git in this run directory: red-large reproduces HistoryViewLimitException on original code; targeted-r2 has test API compilation errors; targeted-r3 has custom test object equality failure; corrected targeted-r4 passes all 8 targeted tests. Earlier issue evidence remains in prior run directories; historical results do not validate this SHA.

Before final validation, fetched origin and verified remote branch `6ae6b9b8be26f774f2f3037208d5e9705fd45b1a` and main `3e4e03e4d18a360870d27ac526b6affb7204611d` are ancestors. No incoming commits or merge conflicts. Existing unique docs/testing/194/summary.md is left for publisher replacement; this writer committed implementation only.

未生成 APK（APK SHA 未生成）；未操作手机或模拟器，当前构建视觉未验证。本轮修改存储与分叉逻辑，没有布局或文案变更。JVM/Robolectric 验证长历史分叉、分页、重开、摘要续接、原子回滚和源历史不变；故障注入不是实体断电验收。真实服务商、Android/API33 设备、R8/签名、当前实现远端 CI 与正式最终回归仍由独立审核端验证。单个不可拆分的工具调用/结果对超过现有 8 MiB 上限仍拒绝，不提高读取限制。队列仍每会话单条、进程重启不自动发送；模型新调用仍走原审批，不能保证外部副作用 exactly-once。
