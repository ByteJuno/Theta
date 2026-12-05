# Issue #281 / PR #295 validation

- Implementation commit: `61c002a4f4d68f5e53baeb447b85e83ebc442cc0`
- Tested tree: `36273e0dc5d15392c0ee6361821236e36ecca38d`
- Base: `3a2c3e6dd38e98e1d738b4360c87ba127920954c`; returned PR head: `6468468ac12067a690b8b117e02d9c7e05723b17`.
- RETURN cursor: `IC_kwDOVkrS_s8AAAABu0eHeA`.
- Scope: carry immutable host tool ancestry into isolated Hook workers; hand off the caller's execution permit while awaiting a Hook and reacquire it before resuming/unwinding. Preserve independent Hook Job/dispatcher/pool, timeout isolation, cancellation and actual-exit barriers; no added dependency or changed capacity/timeouts.
- Six formal regressions: before/after Hook child conflicts return PAUSED; before/after Hook children complete at one process/plugin execution slot; cancelled parent and timed-out Hook retain the held child's actual-exit barrier and block parent admission until exit.
- GPU focused validation via theta-gpu-test: 42 tests, 0 failures; 151.2 seconds, strict configuration cache.
- Complete Linux preflight: app 1512 tests freshly executed; agent-core 795 tests restored FROM-CACHE with unchanged inputs. Zero failures/errors/skips. No fresh core execution claimed. Strict configuration cache stored; 1394 bilingual resource keys; lint 0 errors, 203 warnings. Storage fixture source verification passed, compilation FROM-CACHE. Preflight 569.1 seconds.
- Local static preflight against actual origin/main and diff checks passed immediately before commit. Commit tree matches archived/tested tree. Writer committed only the two implementation/test files; publisher owns this unique testing summary.
- Failure history retained outside Git: reviewer two probe failures and raw log; old implementation 4 formal regressions/4 failures (missing Hook ancestry, default timeout); prior head CI dependency-resolution failure. No Probe or raw evidence committed.
- APK SHA: 未生成。
- Limits: 未生成当前 APK，未操作手机或模拟器，视觉未验证；本轮无布局或文案改动。未重跑 R8、SDK Maven 发布、API 1 旧插件免重编链接、verify-plugins.sh、paired-keep-size，未做 API33 设备/真机验收。旧 head 的 paired-keep-size 因无法解析 Kotlin 2.4.0 BOM 失败，原始 CI 日志已保留；新 head 的 CI、独立审核和正式最终模拟器回归由发布器及审核端接续。
- Evidence directory: `E:\Desktop\AI研究\theta-auto-loop\event-runs\68a39f4c-d24c-44ab-8f71-4ef20da7bc6e`.
