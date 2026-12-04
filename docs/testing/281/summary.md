# Issue 281 validation

Implementation commit: `f22c5c432f26423427f670ec92997bd157d81808`
Tested Git tree: `4cbf4dd08890924a424c947efc8cb4d8569754ef`
Base: `684b0cfa0177b08481dda7f8b0f0fb496989f743`
RETURN: https://github.com/ByteJuno/Theta/pull/295#issuecomment-7410414281

本轮修复：自定义工具委派子任务时临时归还执行许可并保留实际退出屏障；固定工作线程和有界祖先等待；完整模型参数继承；图片模型快照绑定与延迟释放；持久化模型日志/用量/结果且失败回复不进入回放。

- theta-gpu-test 当前树 115/115 通过，覆盖固定两槽的嵌套并发扇出、单槽父子取消、非协作子工具退出、完成回调退出顺序、参数覆盖、图片快照保留和 SQLite 重开失败日志/用量。
- 完整 preflight：app 1498/1498；agent-core 795/795；1394 对资源；lint 0 error / 202 warning / 1 hint；storage fixture 源码验证和编译通过。严格 configuration cache。完整最终调用 563.7 秒。
- agent-core 的本轮新执行证据来自第一次完整 preflight，最终调用复用未变输入缓存。实现提交前再次通过本地 python scripts/preflight.py --static-only，按实际 origin/main 校验受保护范围与文件卫生。
- 真实失败保留：初次新测试接口编译错误（0 测试）；用量断言误读分帧 SQLite 的夹具错误（16 项中 1 失败）；第一次完整 preflight 的完成回调实际退出错误（1498 项中 2 失败）。修正调度片段退出计数后，原断言未改，115 项定向及完整 preflight 全部通过。未延长产品超时、未增加执行槽。
- 复用 kotlinx.coroutines Executor.asCoroutineDispatcher；固定线程池仅处理已接纳任务，全部实际退出后才 shutdown。参考 https://github.com/Kotlin/kotlinx.coroutines/blob/1.10.2/kotlinx-coroutines-core/jvm/src/Executors.kt 。

APK: 未生成，SHA256 不适用。

未生成当前 APK，未操作手机或模拟器；本轮无界面改动，视觉未验证。本轮未重跑 API33 设备、R8、SDK 发布、旧插件免重编链接或 paired-keep-size。远端旧 head 的 build 因 Maven Central 下载 Robolectric 返回 HTTP 429 失败，日志已保留；新 head 的 CI、独立审核与正式最终模拟器回归待发布器及审核端执行。agent-core 795 项在本轮第一次完整 preflight 新执行通过，最终 preflight 对未变输入 FROM-CACHE 复用。

原始证据保留在本地 event-runs/404e6dec-5473-47b2-945a-1a48c10aafe0/，未提交 Git。仅本摘要由发布器写入每 issue 唯一摘要位置。
