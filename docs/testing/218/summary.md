# Issue 218 验证摘要

初版实现提交 `b58bf9ebb0a3736bc27434273939a3239335e3ff`。下列 5 项专项与完整 preflight 结果对应初版。

在 noBackupFilesDir 记录此前明确确认过 Root。已获批的屏幕调用按需合并并发复查，固定读取 UID，成功后继续原操作。无人值守冷复查经过现有 ROOT 审批策略。身份检查拒绝、不可用或超时后沿用无障碍回退和权限提示。UI 树读取失败时分别说明无障碍和截屏选项。

完整 preflight 通过，含严格配置缓存、双语资源、lint、核心及应用测试。应用测试 1165 项，跳过 9 项，失败 0 项。5 项冷启动专项测试均通过。

本轮验证屏幕调用路由与进程处理。无回执拒绝及再次调用包含 Windows 真实桌面子进程用例，授权、超时与取消使用受控后端。未生成验收 APK；未操作手机。Android Root 管理器、PLK110 强停重开后的实际截图、UI 树退出码 137 和中英文视觉未验证。已进入通用屏幕命令后的撤权竞态仍受原有退出回执规则约束。

## 审核复验

修订提交 `efe3177d807efb5e980ab69b5ef4b3310a04b8a3` 在 Windows 上运行 `ColdScreenRootTest`，6 项均通过。相同提交通过指定入口 `theta-gpu-test --offline :app:testDebugUnitTest --tests '*ColdScreenRootTest'` 复验，输出为 `TEST_HOST=gpu`、`GRADLE_EXIT=0`、`TESTS total=6 failed=0`。

- 拒绝 Root 复查时，有人值守和无人值守两种模式均向宿主请求一次 `ToolRisk.ROOT`，两种模式启动身份检查的次数均为零。
- 超时和取消用例让受控客户端在收到终止请求后继续存活。身份检查会等待客户端退出才结束，随后清理临时文件。超时限制针对身份检查，系统实际终止进程所需时间另计。

复验时 `phone.py devices` 返回空列表。PLK110 的 Root 管理器授权和冷启动后首次截图仍待真机验证。
