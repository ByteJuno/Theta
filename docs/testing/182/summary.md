# Issue 182 validation

Implementation: `29b679a8ab68abc66b1571f1a8ac4ec619237dbe`
Tested tree: `b32a477315830faf52b133069c8a8cbfa9a5bde5`
Branch: `auto/182-scheduled-automation`; PR #205 RETURN `IC_kwDOVkrS_s8AAAABsEyaig`.
Aligned remote branch `4473992aebb5e60f19f48ac97e89647c7560b72a` and main `3e4e03e4d18a360870d27ac526b6affb7204611d` before final validation; both already included.

- Four RETURN repairs: complete durable run-scoped safety aggregation before releasing execution identity; explicit WorkManager retry for valid colliding trial/scheduled occurrences; consumed result-navigation requests; immutable per-execution stop actions shared with the existing receiver.
- Exact candidate GPU entry `/opt/homelab-report/theta-gpu-test`: 17 tests, 0 failures, host gpu, 126.6 seconds. Both 26-turn early-denial/UNKNOWN regressions retain one durable unsafe record outside the visible page and now return ATTENTION and disable recurrence. Both collision orders, cold-start invalidation, consumed navigation/new request and stale-stop isolation pass.
- `python scripts/preflight.py` passed in 242.7s with strict configuration cache, no build cache, and existing external ASCII Windows test temp workaround (no exclusions). app: 1067 tests, 0 failures/errors, 9 skips; agent-core: 738 tests, 0 failures/errors, 1 skip. Storage fixture verification/compile, paired UI resources and lint passed; lint 0 errors / 119 warnings.
- Source and index remained unchanged during final validation; committed tree matches GPU archive exactly. Added 6 regression tests. No protected file edits; writer did not modify or commit docs/testing/182/summary.md.
- Failure history retained: original reviewer findings and log; gpu-r1 used baseline index after pre-staging count assertion and is NOT candidate validation; gpu-r2 had 16/17 passes with navigation fixture synchronization timeout. navigation-r1..r3 retained the same timeout; r4 diagnostic text was rejected by UI resource scanner and removed; r5 passed with actual host request key and composed-page synchronization. Final GPU and full preflight passed without weakening assertions or timeouts. Earlier issue182 JVM-exit evidence remains in event-runs/e4344ff4-b4f6-4928-9cf0-50b6f26107cf.
- Evidence: `E:\Desktop\AI研究\theta-auto-loop\event-runs\eda41593-80fb-4984-99df-d448f072e1cc`. Files include gpu-r3.json/log, preflight-final.json/log/XML, validated-implementation.json and commit.log.

未生成 APK（APK SHA 未生成）；未操作手机或模拟器。Compose/Robolectric 与 GPU JVM 测试验证导航行为和通知对象/执行 ID 路由，不能作为当前 APK 的系统通知外观、实际通知点击或视觉验收。当前构建视觉未验证；厂商锁屏后台限制、设备冷启动/WorkManager 系统交付、API33 真机、R8/签名、真实服务商和正式最终回归仍待独立审核端。WorkManager 重试遵守系统退避，非精确定时。

Remote CI for this implementation has not run. Publisher must record this unique summary, fetch and recheck both refs, then publish; independent reviewer owns acceptance and merge.
