# Issue 196 testing summary

Implementation SHA: `a1fc656b067f67ff9c0c746de9f3650ae29c2f69`
Tested tree: `c62160b39bfee373d71d81a76e939f4a7a9dbca6`
Base/final fetched main: `64c71d05068ea06ddb955ebcef8e9c319bde0e59` (included).
Branch: `auto/196-settings-integration`. APK SHA: not generated.

## Scope
Settings full-screen Web search migration and passive device permissions/control diagnostics; Root detection is explicit user action only. Reuses SettingsPage, WebSearchSettingsStore, RootBridge and existing system-settings helpers. Adds paired feature resources; no protected files or shared host entrypoint modifications.

## Results
- Final preflight passed in 248.3s, strict configuration cache stored, --configuration-cache-problems=fail and --no-build-cache.
- app: 1107 tests, 0 failures/errors, 9 skipped; agent-core: 743 tests, 0 failures/errors, 1 skipped. Counts derive from fresh XML for this run.
- Resources, lint (0 errors, 120 warnings), storage-fixture source validation and compilation passed.
- Windows targeted: 39/39, 70.4s. Linux/GPU via existing theta-gpu-test: 39/39, 114.7s. Both target the committed implementation tree.
- 12 new permanent tests cover permission state combinations, explicit Root execution and cancellation cleanup, duplicate prevention, service connection/disconnection, system settings fallback, no Root on page entry/recomposition, hub routes, full-screen credential persistence and clear confirmation, small-screen English/Chinese large-font light/dark control layout, and removal of plugin search entry.
- Existing navigation test iterates all destinations, including both new routes. Plugin label/uniqueness tests retained; acceptance script dependency inspection found no Web search references.

## Failure history retained
- Initial compile: failed49.4s with exposed internal return type and protected service callback access; no tests ran.
- Second compile: failed27.5s on remaining protected callback access; no tests ran.
- Corrected test-only Unit return and Robolectric reflection invocation; third targeted run passed39/39. Assertions/timeouts retained.
- Precommit observation gate stopped before commit on a new PR207 RETURN; raw remote comment and note retained. No OWNER marker. It is unrelated to issue196, remains unconsumed for scheduler; PR207 cursor/head/validation were not rebound.

## Evidence and limits
Evidence directory: `E:\Desktop\AI研究\theta-auto-loop\event-runs\966994e6-635a-453f-8866-d2c90917b06a`. Logs and XML are outside Git. Commit tree equals tested tree; writer did not commit this summary, push or create a PR.

未生成 APK（APK SHA 未生成）；未操作手机或模拟器；当前构建视觉未验证。Compose/Robolectric 覆盖中英文360dp小屏、1.6倍字体、明暗主题下相关控件布局和语义交互，不替代 APK 截图验收。Root 后端测试使用受控进程夹具，未验证实际 su/Root 管理器授权、真实无障碍设置往返、悬浮窗授权/OEM差异、API33实体设备、R8及签名。S1/S2三份验收脚本已检查依赖节点且未修改，插件节点定向测试通过，实际设备脚本由独立审核端执行。CI尚未触发，发布器及独立审核仍须检查最新远端、CI与正式回归。

Reviewer focus: actual Settings → Web search save/clear/back; Settings → Device permissions, zero unsolicited Root prompt on entry/recreation; explicit Root grant/deny; accessibility connection and overlay permission refresh after returning from system settings; small-screen/large-font English/Chinese light/dark screenshots with exact APK identity.
