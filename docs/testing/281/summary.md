# Issue 281 validation

- Implementation commit: `2b9412676d0315f5899603b3252bf4cf33ab7fe2`
- Tested Git tree: `279018519b7cf6798315dcc6e4f7fc6891a1a57d`
- Integrated origin/main: `3a2c3e6dd38e98e1d738b4360c87ba127920954c`
- Previous published PR head: `cb58be23b323c47dfa45c92a4aa8f10fb4df546e`
- Source archive SHA-256: `222cdd771f8aff2ce589686587b3508f45cbd3a58cd442bf863fd2fc3addc9a7`
- APK: 未生成；APK SHA-256: 不适用。

## 本轮完成

响应 RETURN `IC_kwDOVkrS_s8AAAABuzYlQA`：同一工具并行单子任务/混合批量派生按租约共享容量，插件续体（含取消清理）重新取得容量后才能恢复；保持现有槽数、嵌套上限和实际退出屏障。默认插件聊天和显式子任务选择继承独立图片快照并沿用运行清理。模型单字段覆盖使用当前目录身份补齐，非法组合明确失败。宿主仅单行接线，API 文档说明字段规则。

## 验证与失败记录

- 旧实现 + 新回归：8 项中 4 项失败，捕获图片快照缺失、模型覆盖静默忽略、并发派生及并发取消路径；保留 baseline.log 和归档树。
- 首次修复：16 项中 1 项失败；并发取消测试误将两个未接纳调用当作已有实例，补全未执行实例与两个实际退出屏障的独立断言，未删除退出约束或扩大超时。原 fixed.log 保留。
- 最终 theta-gpu-test：29/29，通过，141.1 秒；覆盖 SubagentRuntimeRegressionTest、SubagentModelSelectionTest、PluginExecutionBudgetTest、SdkCapacityRegressionTest、SdkV2RegressionTest。初次过滤中的 SdkHookIsolationTest 无对应类，不声称覆盖。
- 完整 `python3 scripts/preflight.py`：通过，564.7 秒；严格 configuration cache 已存储。
- app：1502/1502，0 失败、0 错误、0 跳过，本轮新执行。
- agent-core：795/795，0 失败、0 错误、0 跳过；FROM-CACHE 复用未变输入。
- storage fixture 源码检查通过，编译 FROM-CACHE；双语资源 1394 对；lint 0 错误、203 警告、1 hint。
- 本地提交前 `python scripts/preflight.py --static-only` 对真实 origin/main 的 88 个差异路径检查通过；Linux 快照仅提供 Gradle/运行验证，不替代真实分支差异门禁。
- 最终检查前及提交后 fetch，PR 分支与 main 均为实现祖先；提交树与验证归档完全一致。未提交 docs/testing/281/summary.md 或原始产物。
- 审核原始失败（含首次图片探针脚手架失败）保留 review-raw.log；此前轮次证据仍保留于 `event-runs/3282c7a4-de5a-4619-84d6-dbef96438340`，其结果不转移到新提交。

## 限制与接续

未生成当前 APK，未操作手机或模拟器，未做本轮视觉验收。本轮无界面布局/文案改动；不能将源码单测当作 APK、API33 设备或真机验收。未重跑 R8、SDK Maven 发布、API 1 旧插件免重编链接、verify-plugins.sh、paired-keep-size；新 head 的 CI、独立审核和正式最终模拟器回归待发布器及审核端接续。agent-core 795 项为未变输入的 FROM-CACHE 复用。

证据目录：`E:\Desktop\AI研究\theta-auto-loop\event-runs\f9588481-73b6-4dc5-9bbf-5df70d0c1281`。发布器负责更新唯一摘要和推送，独立审核端负责审核、回归与合并。
