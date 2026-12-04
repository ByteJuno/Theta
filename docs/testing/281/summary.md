# Issue 281 validation — PR 295 RETURN

Implementation commit: `e093a1fd15343336e3d5884ea721308ac09d37b3`
Source tree: `3ea286fabdb1aff617ba512a82b8edd41611e25f`
Merged main: `684b0cfa0177b08481dda7f8b0f0fb496989f743`
Retained PR parent: `da1c9308c7756f313e2d96438272a01a4d20f0c3`
Handled review: https://github.com/ByteJuno/Theta/pull/295#issuecomment-7408194723

本轮合入最新主干，解决 PluginManager 的同位置新增冲突，同时保留 SDK API 2 扩展和主干 registeredTools 登记信息。根据主干已合并的紧凑工具显示规则更新测试，保持并扩展审批、未知副作用、恢复和输入的强制展开断言；入口恢复测试准确区分插件页标题与同名侧栏入口。未修改受保护文件，未操作设备，未更改发布与审核流程。

## 实际验证

- 初次 GPU 定向：137 项、1 项失败，保留原始日志；旧强制展开预期与主干规则不一致。调整后 theta-gpu-test 策略与 SDK 聊天交互 11/11 通过。
- 完整 Linux preflight，树 `3e25e31a27db0bbdc00ae8d66079ccb3e51e6dd3`：app 1486 项，1485 通过、1 失败、0 跳过；agent-core 795/795。唯一失败节点是关闭侧栏内的同名 Role.Tab，位置位于屏幕左侧外，原始 XML 已保留。
- 最终树 `3ea286fabdb1aff617ba512a82b8edd41611e25f` 仅再修改 QuickEntryActivityTest 的节点选择器。最终 `python3 scripts/preflight.py` 以严格配置缓存运行，重跑受影响入口活动 18/18 通过，lint/资源门禁通过；agent-core 为 UP-TO-DATE。其余 1468 个 app 测试复用输入不变的通过结果，不宣称最终树完成了新的全量执行。
- 1394 对中英文资源；lint 0 错误、202 警告、1 提示。提交前本机 `python scripts/preflight.py --static-only` 针对真实 origin/main 通过。
- 完整 preflight 耗时 553.6 秒；最终受影响 preflight 101.8 秒，均来自执行日志。
- 检查了四张源码测试渲染图：英文亮色 360dp、中文暗色 320dp/1.6 倍字体，覆盖侧栏和模型选择器；所测文字与主操作可见，未见截断。截图绑定原树 `3e25e31a27db0bbdc00ae8d66079ccb3e51e6dd3`；最终树仅改测试选择器，生产输入不变。

## 限制

未生成当前 APK，未操作手机或模拟器；当前 APK 视觉、API33 设备、R8、插件链接/SDK 发布、paired-keep-size、远端 CI 与独立最终回归本轮未验。四张截图为 Robolectric/Compose 源码测试渲染，使用测试 MaterialTheme，不作为生产主题或 APK 验收。最终树只改变 QuickEntryActivityTest；未宣称在该树重跑全部 1486 项。

原始失败与通过记录保存在本轮 event-runs，未提交日志、XML、图片或测试摘要。发布器负责更新唯一 docs/testing/281/summary.md、推送现有分支并交独立审核端；写手没有 push、创建 PR 或合并 PR。
