实现提交：73976cbcb7c6188bdd5f5ccd250a481f8d777c74
验证树：43d17c3e92f6475044e45269a806666e5901e18e
合入主线：b36565735bbaa2b4180bee293495614a230cb913
审核基线：0371eb244f59aab4e7f883311efc0a5a2380527c；RETURN 游标 IC_kwDOVkrS_s8AAAABtwZcmA。

设置首页分组、统一空状态、工具审批规则和主题预览沿用本 Issue 实现；保留审核员修复及主线市场下载取消修复。本轮将 ChatReadingDesignTest 迁移到已有 Compose 1.12.1 v2 测试入口，新增受控 IO 完成后 UI 线程断言，保留原有 7 项交互测试、所有断言和超时。没有新增依赖或修改生产代码。主线文档政策原样合入。

验证：完整 python3 scripts/preflight.py 在 Linux 的精确候选树运行，通过 --configuration-cache --configuration-cache-problems=fail。用时 468.9 秒。应用 1312 项，零失败、零错误、零跳过；agent-core 788 项从缓存复用，零失败、零跳过。资源检查 1153 对键通过；lint 零错误、153 警告、1 提示；storage-fixture 源码检查通过、编译 FROM-CACHE。最终聊天类 8 项、设置集成 17 项、工具授权管理 4 项、记忆界面 3 项、市场下载 7 项通过，以本轮 XML 为准。

失败与对照：原始审核 LayoutNode 异常保留；本轮带标记的冷启动聊天类及原始完整图均未复现。受控 IO 回归使用旧入口时 8 项中 1 项失败，记录 DefaultDispatcher-worker-1 / main=false；使用 v2 入口时 8 项全通过。这证明并修复测试调度缺陷，不能独立证明原始偶发布局异常已消失。完整原始图 1311 项通过仅为诊断，不转移到新版本。首次归档脚本 CRLF 失败和样例模块测试过滤器不匹配失败均保留日志并纠正执行方式，没有删断言或扩大超时。

APK：当前候选未生成宿主 APK，SHA 未生成；先前诊断构建的 APK 不作为本次验收。视觉未验证，未操作手机或模拟器；本轮仅测试基础设施修改。当前实现 CI、正式模拟器回归、签名与合并由独立审核端完成。原始异常需其最终回归确认。

本轮证据目录：E:\Desktop\AI研究\theta-auto-loop\event-runs\9a7fe1c9-82f8-449c-a7ed-59313333d62a
