# Issue 281 validation

Implementation commit: `63ba87c2ef0d71de9cf4bc5c683f3cbb625e6e66`
Tested source tree: `62f8ace8ce9e7bde502cf559255cd6b018d85359`
Base: `684b0cfa0177b08481dda7f8b0f0fb496989f743`
Reviewed input head: `c75215e69d8f9e580bb1746746057d4d79d22bca`
RETURN: https://github.com/ByteJuno/Theta/pull/295#issuecomment-7409355629

本轮修复：子 Agent 模板在保留 subagent/<templateId> 路径的前提下实行全局唯一登记；冲突拒绝并记录错误，发布与撤销核对插件、上下文及登记身份，迟到旧任务不能删除新登记。SDK 模板查找只使用实际发布的模板，不可用模板明确失败。提供商目录先同步移除停用/替换的登记再异步加载模型列表，新运行解析复核登记身份；同一对象重新登记也不能复用旧刷新。默认聊天媒体读取共享 Blob，并保留原会话图片路径。

验证：
- 允许的 theta-gpu-test 入口：125/125 定向回归，覆盖同名模板冲突、替换、停用、迟到 metadata、阻塞提供商、登记身份、SDK 图片和会话重开，以及原容量/协议回归。
- python3 scripts/preflight.py：通过，用时 555.1 秒。app 1493/1493（本轮执行）；agent-core 795/795（FROM-CACHE）。严格 configuration cache 通过；1394 对双语资源通过；lint 0 错误、202 警告、1 提示。storage fixture 源码/编译任务通过。
- 提交前 python scripts/preflight.py --static-only 对真实 origin/main 通过；实现提交树与验证归档树一致。
- SharedChatImageUiTest 在生产 ThetaTheme 下验证实际 PNG 解码、预览打开/关闭；人工检查英文亮色 360dp 与中文暗色 320dp/font1.6 两张当前源码截图，图片与关闭按钮可见，无观察到的截断。图片 fixture 为确定性图形，未使用模拟截图替代渲染。

首次失败：focused 运行完成 122 项无断言失败，但新测试夹具在 StandardTestDispatcher 上等待未继续调度的任务而挂起，整次 exit 1，不计通过。保留 JVM 线程栈并仅停止验证过归属的本轮 worker；改为有界等待中推进测试调度器后 focused2 125/125 及完整 preflight 均通过，产品超时/断言未放宽。初次 GitHub EOF 也保留，随后远端复查成功。

APK: 未生成；SHA: 不适用。
限制：未生成当前 APK；未操作手机或模拟器。图片视觉证据为当前源码 Robolectric API33 native graphics + 生产 ThetaTheme 渲染，不代表 APK 或真实 API33 设备验收。本轮未重跑 R8、SDK 发布、旧插件免重编链接、paired-keep-size 或远端 CI；新 head 的独立审核和最终模拟器回归仍待审核端完成。agent-core 795 项为 Gradle FROM-CACHE 复用，未宣称本轮重新执行。

证据保存在 Git 外：`E:\Desktop\AI研究\theta-auto-loop\event-runs\3e8f9928-97d6-451c-8144-e01b66a8eb4e`。本轮未提交本摘要、原始日志、XML 或截图；由既有发布器登记唯一摘要。未推送、创建 PR 或合并。
