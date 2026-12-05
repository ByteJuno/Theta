# Issue #281 / PR #295 validation

- Implementation commit: `eedf9c699d1cd976e19e783e3d6c4457bbec4086`
- Tested tree: `fe1f9246e598b34aecec3a19e0223a4b3247a080`
- Base: `3a2c3e6dd38e98e1d738b4360c87ba127920954c`; returned PR head: `8994957470fade9843bf438d2398461a2a266f64`.
- RETURN cursor: `IC_kwDOVkrS_s8AAAABu15vXQ`.
- Scope: read existing SQLite user-image roots through SDK BlobStore, chat media, SessionBridge and host/blob_read without rewriting IDs/history or weakening hash-bound ledger references. Preserve image ownership/deletion, chunk/full-hash verification and reject ambiguous/damaged references; verify each full image once per SDK open. No new library or database migration.
- Formal end-to-end regressions: ChatSessionOwner upload; ModelProvider reads via real HostPluginContext.blobs byte-for-byte; database reopen and continued chat; saved legacy attachment; forwarding the original ref to a subagent; host/blob_read and metadata mismatch. Storage coverage: chunk boundaries, detached bytes, forks and deletion, corruption, duplicate ID conflicts, private attempts, PNG/JPEG/WebP detection.
- GPU focused validation through theta-gpu-test: 16 tests, zero failures; 162.7 seconds.
- Complete final Linux preflight: app 1517 tests, agent-core 799 tests; no failures/errors; app skips 0, core skips 0. Fresh execution: app=True, core=True. Strict configuration cache; 1394 bilingual keys; lint zero errors, 203 warnings. Preflight 587.5 seconds.
- Local static preflight against actual origin/main and diff check passed immediately before commit. The commit tree matches the archive and validation tree. Writer committed implementation/tests/API documentation only; publisher owns docs/testing/281/summary.md.
- Failures retained outside Git: reviewer one failed GPU probe/raw log; baseline two formal tests both failed; first fixed run hit unsupported schema pattern (9 tests/7 failed), repaired using the existing schema profile with ID checks retained in storage. Intermediate 15/15 pass and first preflight keep their original tree binding. No Probe or raw evidence committed.
- APK SHA: 未生成。
- Limits: 未生成当前 APK，未操作手机或模拟器，视觉未验证；本轮无布局或界面文案改动。Robolectric API33 测试不等于 API33 设备验收。未重跑 R8、SDK Maven 发布、API 1 旧插件免重编链接、verify-plugins.sh 或 paired-keep-size；新提交的 CI、独立审核和正式最终模拟器回归仍由发布器及审核端接续。旧附件保留会话所有权，转交引用不延长存储寿命；本轮无数据库迁移。
- Evidence directory: `E:\Desktop\AI研究\theta-auto-loop\event-runs\85edaffd-dab1-49fc-b330-a52c18f2bff1`.
