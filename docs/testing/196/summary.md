# Issue 196 validation

Implementation commit: `ab956c1b4b50997342d0df835243624fda61db81`
Tested tree: `cc48df78c32f209d3e0c71559f115c82faa61330`
Prior reviewed head: `05585cb2620a5224aec9ff0a8e9cb990ebe344b4`
Main included at final validation: `64c71d05068ea06ddb955ebcef8e9c319bde0e59`
APK / APK SHA-256: 未生成。

## Implemented

Settings retains the full-screen Web search and device permission routes. This RETURN separates Root check outcome from cleanup ownership: timeout/cancellation is visible during cleanup; page reentry preserves result and guard; only confirmed cleanup restores the check button. The page explains the blocking reason and safe recovery in English and Chinese. No protected files or shared host entrypoints changed in this repair.

## Checks on this implementation

- `python scripts/preflight.py` passed in 276.4s: app 1112 tests / 9 skipped; agent-core 743 / 1 skipped; zero failures/errors. `:app:verifyUiResources` (904 English/Chinese keys), `:app:lintDebug` (0 errors/120 warnings), storage fixture source check/compile passed. Strict configuration cache stored, no build cache.
- GPU `/opt/homelab-report/theta-gpu-test`: 38/38 affected tests passed in 150.5s on the tested tree. Includes production 30-second timeout with exited client/no receipts, duplicate guard, page cancellation/reentry, late cleanup, Root bridge/supervisor/tool regressions and Compose layout/semantics.
- New layout checks cover English/light and Chinese/dark at 360dp and 1.6 font scale. They verify scroll reachability and action availability; visual acceptance is not claimed.

## Failure history retained

- Prior implementation a1fc656: initial test compilation attempts failed (49.4s and 27.5s, zero tests); fixed return typing/protected lifecycle test invocation, then prior preflight/GPU passed. Those results remain bound to that older SHA.
- Reviewer on 05585cb: GPU diagnostic fixture1/1 confirmed the defect: client exited1 with Permission denied/no receipts, still checking with no answer at31s; page cancellation retained guard without visible recovery. Original verdict, metadata and complete execution log archived in this run. The diagnostic success demonstrated the defect, not functional acceptance.
- This round initial targeted run38 tests,1 failure,6 skips in101.0s: page-removal test did not await recomposition. Added explicit idle synchronization, kept all assertions/timeouts/cleanup conditions. Isolated regression1/1 passed27.3s; final full preflight and GPU passed.

## Limits and continuation

未生成 APK（APK SHA 未生成）；未操作手机或模拟器；当前构建视觉未验证。Compose/Robolectric 覆盖中英文360dp小屏、1.6倍字体、明暗主题下新增阻塞提示可达性和页面取消/重进/迟到清理交互，不替代当前 APK 截图或真实 Root 管理器授权验收。无回执用例使用已退出的受控 su 客户端与真实 SuRootProcess 回执判断，验证未改动的生产30秒期限；并未调用实际 su。进程内状态跨页面保持，不宣称跨应用进程持久化或以重开应用证明清理；持续阻塞提示重启设备后再试。API33设备/OEM行为、R8/签名、S1/S2正式设备回归与新head CI仍由发布器/独立审核端继续。

Evidence directory: `E:\Desktop\AI研究\theta-auto-loop\event-runs\c1c1e4d9-4043-41ae-971a-412230031edc`. Raw logs/XML/archive are outside Git. The writer did not change docs/testing/196/summary.md, push, update PR or merge. Publisher must recheck remote branch/main before publishing; independent reviewer owns CI, formal regression and merge. PR207 new RETURN is a separate pending event and its cursor was not consumed.
