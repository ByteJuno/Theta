# Issue 281 / PR 295 测试摘要

实现提交：`b24bfec19879b6362ed5b49218a102e320f7e148`

实现树：`ea230e051a174692a9010d84ca12dc43d870408b`。本轮从已核实 RETURN head `ebf24186e1cc241ed6faa3f10bcedec7a75e0101` 修复；最终 fetch 的 `origin/main=1ddded4b162ed9dba6582def365b29b1cc5655eb` 及远端 PR 分支均为实现提交祖先。作者 ByteJuno。

## 修复内容

逐项处理九项独立审核缺陷：保留 PartEnd.complete、不透明内容和 replay；Hook 消息补丁配对校验与异常隔离；区分 Hook 自身超时与父任务取消；撤销后子模板登记与旧模型刷新不再发布；子运行对普通独占资源可取消等待且保留真实退出门禁；SDK Blob 接入现有 AndroidX SQLite；SessionBridge 复用聊天所有者与发送队列。工具结果保持原始 Blob 身份，并补齐 SessionBridge 返回的工具输出引用。数据库 v12→v13 增加 SDK Blob 根，沿用既有分块、内容校验和损坏隔离，无新增存储库。

## 实际验证

- GPU 入口 `theta-gpu-test`：91 项定向测试全部通过，源码树 `328248888d5907482b08b402a31f055a1bcb575f`，涵盖九项退回缺陷、迁移、资源竞争和 SDK 测试。之后仅 ChatSdkSessions 与 ChatSessionOwnerTest 两个文件变化。
- 完整 Linux `python3 scripts/preflight.py`：同一基础树通过；app 1465/1465、agent-core 795/795，零失败、零跳过。耗时 604.4 秒（调用日志）。
- 最终实现树差异验证：`preflight.py --quick` 及 ChatSessionOwnerTest / ChatControlsTest 共 93/93 通过，零跳过；覆盖新增长输出原始引用返回、空闲会话、排队、取消和暂停保留。其余完整 preflight 输入未变，复用对应证据。该阶段 175.3 秒。
- 逐文件比较 Linux 副本与最终 Git archive，共 1116 个文件在 CRLF→LF 归一化后无内容差异；临时 Linux Git 索引的行尾哈希差异另留证据，不冒用临时提交 SHA。
- 本机实际 `origin/main` 差异上的静态 preflight 在提交前通过（70 个路径）；`git diff --check` 通过。未提交测试摘要、原始日志、XML、APK 或探针；保留原有 scripts/__pycache__/。
- UI 资源校验：1292 个英中文 key 通过。最终 lint：0 errors、190 warnings、1 hint。
- `:app:assembleRelease` R8 构建通过；`scripts/verify-plugins.sh` 全部通过，包括 hello debug/release 清单、R8 宿主对 hello/probe 和 12 类 API 1 夹具的 `check-plugin-links.py`、扫描器 21/21、三项样例扫描以及 SDK Maven 本地发布校验。SDK 坐标 `io.github.bytejuno.theta:theta-sdk:0.1.0-SNAPSHOT`，MIT / API scopes / sources / AAR 检查通过。门禁阶段 138.0 秒。
- 固定 GPU API 扫描：`API_SCAN pass minSdk=33 hits=0`，agent-core 输入与最终实现一致，48.8 秒。普通 Gradle 检查均启用严格 configuration cache；固定扫描器自身内部使用既有 `--no-configuration-cache`，未修改该入口。

## 构建身份

当前 R8 宿主 APK：`app-release.apk`，SHA-256 `b15e94e20bafd658159a79a79ee829a418654990e0be4e9a5512cc04fabc9b9e`，26732344 字节。位于 GPU 隔离验证目录 `/home/dell/Bai/theta-emu/work/writer-3a5b2758-preflight/app/build/outputs/apk/release/app-release.apk`。未传入 THETA_RELEASE_*，使用项目既有测试签名回退，未发布或安装；不是正式签名发版验收。

## 失败及修正

保留本轮全部原始失败证据。早期编译缺少调用方/穷举分支、测试夹具期待不符已修复。Windows 完整 preflight 的十项旧迁移夹具遗漏新表已修复，并在 Linux 全量通过；另三项 AtomicFile Windows 失败在未修改相关实现和断言的 Linux 全量中通过。GPU 初始归档曾因执行位/CRLF 启动失败，修正为 Git archive 后通过。补充输出回归先使用不会产生 Blob 的短文本，后误按纯文本读取原始 JSON；已改为长输出并按既有 RawToolOutput 格式解码核对，最终 93 项通过。未删断言、扩大超时或使用旧 APK 冒充当前验收。

## 限制与交接

视觉未验证：斜杠补全、消息渲染、ComposerAction、自定义 ChatSurface 与故障恢复回退尚无当前 APK 的渲染或设备验收。未操作手机或模拟器；R8 构建及静态链接通过不等于设备运行通过。新 head 的远端 CI、paired-keep-size、独立审核与正式模拟器回归待审核端完成。API 1 链接验证使用本次构建的示例和夹具，未另取历史发布 APK 做免重编运行验收。

写手仅提交实现，未 push、创建/更新 PR 或合并。由原发布器提交本摘要并发布已有分支，再交独立审核端。日志、XML、源归档和每阶段 JSON 均保留在本轮输出目录 `E:\Desktop\AI研究\theta-auto-loop\event-runs\3a5b2758-f7e2-4914-a4b7-aad3dc722530`。
