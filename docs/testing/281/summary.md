# Issue #281 / PR #295 validation

## Writer validation before review round 9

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

## 审核第 9 轮修复与验证

- 审核起点：`210955375aab426ae82a99a55c16b64c2de0a19d`；此前累计退回 8 次。本轮读完生产代码差异及相关协议，核对测试用例和脚手架；采信上方与原实现树匹配的证据。
- 修复提交：`12205b80d5ccf8bc33b140b1b6b585dd64a7003b`，树 `9f64378ebefd9cab769e5af446a4fb5d7bd654cc`。沿用图片 8 MiB、其他消息媒体 16 MiB 的现有历史限制，在媒体构造、模型事件接纳和历史编码时提前校验；超限模型输出转为协议错误，避免写入无法重开的历史或日志。共享 BlobStore 仍可存取原始对象。
- 修复前实证：GPU `:app:testDebugUnitTest --tests '*SdkLargeImageProbe*'`，2 项均失败。9,437,238 字节的有效 BMP 可存入共享 BlobStore；作为子任务输入或插件模型输出时，会话即时读取及数据库重开均报 `Invalid history media size`。
- 修复后 GPU 核心定向：`HistoryMediaSizeTest`、`AgentHooksAndSubagentsTest`、`SessionDocumentBlobsTest`，13/13 通过。
- 修复后 GPU 应用定向：`SdkMediaPersistenceTest`、原两项探针、`SdkV2IntegrationTest`、`SdkV2RegressionTest`，以及 `ChatSessionOwnerTest` 的 SDK 图片重开、排队发送、原始输出 Blob 三项回归，共 24 项，首次 23 通过、1 失败。原两项探针均通过：输入拒绝后历史为空且可重开；输出返回 FAILED，用户消息与历史可重开。
- 上述唯一失败是新增测试误期望只有一条协议错误日志；核对既有 `RunRecovery` 的一次重试策略后，改为精确断言两条日志且逐条检查协议错误与空媒体内容。GPU 重跑 `SdkMediaPersistenceTest`，3/3 通过；未改生产重试策略或放宽限制。共新增 4 项正式回归，覆盖媒体边界、子任务输入、模型输出日志和现有会话保护。
- 保留本轮 2 项原始探针失败及新增测试首次失败记录；原始结果留在审核执行记录中，Probe 与日志均未提交。未生成 APK、未做视觉或设备验收；最终提交的模拟器回归由外层脚本执行。
