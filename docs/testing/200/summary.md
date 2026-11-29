实现提交 60c4fb46452ad860d2eac5b015ad44c949a004d2

补齐 agent-core 的 PROTOCOL §7 回归断言，改动限于六个 JVM 测试文件。

- 两个独立会话共享账本并收到相同 call_1，分别核对失败重试前后的内部 ID、OpenAI 请求中的 wireId 与各自的工具结果。
- 对空 content 加合法、超限或非法 structured 对象，验证模型历史中 JSON 信封的消息、字节上限及真实 APPLIED 副作用。
- 将恰好 70 KiB 的 Gemini 参数按事件分片，核对每个事件不超过 64 KiB，独立编码每个分片后逐字节比对。
- LENGTH 与 CONTEXT_EXCEEDED 混合截断均丢弃完整兄弟调用和文本。服务端工具模式收到部分响应后断流或超时会暂停，且恢复策略调用数为零。
- 当前运行单独超窗时，第二段摘要失败会暂停并保留原工具结果。动态提权后超时的同一操作须重新确认。连续两次冷启动尝试续接时保留计数、未知副作用与资源隔离。

沿用 ResponsesReplayCheckpointTest、AnthropicRunTest、GeminiRunTest、ContextPolicyTest 和 InvocationLedgerTest 的完整截断配对、跨提供商回放、预算与检查点、租约及定义刷新用例。此次运行未发现需要修改生产代码的协议缺陷。

本地完整 preflight 通过，启用严格配置缓存。agent-core 共 780 项，779 通过、1 跳过。应用单测本轮首次执行 1136 项，1127 通过、9 跳过，最终预检为 UP-TO-DATE。940 对双语资源、Lint 和 storage-fixture 编译通过。

本轮只执行本地 JVM 与静态检查，未生成 APK，未操作手机或模拟器。真实提供商网络、远端 CI 与独立审核未验证。

首轮预检的两处失败源于测试对 JSON 信封及未获准领取的返回类型预期错误。定向测试发现隔离门禁在创建检查点之前生效，测试改为显式保存既有检查点后两次重开再续接。原始日志保留于本轮输出目录。
