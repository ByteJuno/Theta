# Issue 195 validation

第 9 轮审核（此前退回 8 次），复现基线 `423a4c7ac9ab82fcbf1aaaf53909f228692b8358`。两个合法自定义标题的区别在第 60 个码点之后；指定 GPU 入口的探针在修复前得到相同的 Markdown 一级标题，1 项失败（25 秒）。修复后两个标题分别保留 Monday 和 Tuesday 后缀。自定义标题使用 120 个码点的上限；自动标题仍使用 60 个码点的预览上限，两者均先脱敏。

本轮指定 GPU 入口运行导出测试、预览测试及临时探针，36 项、零失败，退出码 0。新增正式用例检查含补充平面字符的 120 码点标题及自动预览。未生成 APK，当前构建视觉未验证；最终提交的 CI 与模拟器回归由外层脚本执行。

实现 c24d2e73bcb6f0c48cb6eb02ce390ecc8e1da07e，源码树 79dc36d95540ecc2b23167598519b880fa19c89b。

会话导出延迟到首次写入才打开目标。系统选择器目标保留，只有调用方确认本次新建并提供删除回调时才自动清理；中英文错误提示请用户检查文件。抽屉搜索在提交时编号，过期请求取得操作锁后直接退出。

本机 preflight 通过（344.6 秒），agent-core 773 项，跳过 1 项；app 1124 项，跳过 9 项，零失败与错误。严格配置缓存。指定 theta-gpu-test 9/9 通过（164.0 秒）。

审核端在 66a41fb67d8e923000d49b5f75bb6b206bc7cb66 复现旧请求覆盖新结果；在审核端本地修正后，相关 9 项通过。导出首次复现因夹具目录缺失而中止，修正夹具后确认输出流未打开时原文件仍被删除。

未生成 APK，未操作手机或模拟器。系统文件选择器、实际文件提供方的覆盖及中断行为、API 33 设备与当前构建双语提示视觉未验证。开始写入后，提供方可能保留部分内容。新 head CI 与最终回归待独立审核。

## Historical evidence

# Issue 195 validation

修复 Markdown 会话导出中两种可复现的标题和正文凭据泄露。按原始字符识别字段、引号、代码跨度及 URL，配置密钥只标记待遮盖的位置。单行掩码受原有 65,536 字符上限约束。跨度外识别奇偶反斜杠，跨度内按字面处理。新增三项正式回归，覆盖整段与逐字符输入、自动和自定义标题、正文及闭合后的普通文字。

实现 f1ef44c72dfc9fe73386c8e6fa69dc1042329f8f，验证树 48728a179e8d50bd08919845c2d0635184bc8726，已纳入 main 4a09e4ccb2150f90166cb28f6157c118c3365b41 和原 PR head 8c15a9f81c5599b32163dfee51c4e46aafc0c791。完整 preflight 通过（139.4 秒），agent-core 773 项 / 跳过 1，app 1122 项 / 跳过 9，均零失败和错误。最终 preflight 将输入相同的 app 任务标为 UP-TO-DATE。严格配置缓存，禁用构建缓存。916 个双语键通过，lint 0 错误 / 122 警告。指定 theta-gpu-test 在同树通过 32/32（142.9 秒）。

本次审核证据绑定 8c15a9f81c5599b32163dfee51c4e46aafc0c791：转义反引号用例 1 项失败 / 25 秒，审核端本地修复后 27 项通过；随后在审核端本地修复版上，配置密钥与标签重合用例 1 项失败 / 25 秒。本地和 GPU 初次验证分别出现 1 项失败，新用例末尾 se 命中 secret 的前缀。测试分别明确完整普通句和未完成前缀的预期，后者必须保守遮盖。原日志保存在 E:\Desktop\AI研究\theta-auto-loop\event-runs\3438bac1-a6b4-4b17-809f-833e2d20d3ad。

本轮未生成 APK，未操作设备，当前构建视觉未验证。系统文件选择器、API 33 设备行为、R8/签名、发布后 CI 与最终回归待独立审核。

## Historical evidence (original commits)

# Issue 195 validation

Current implementation: `9514b137d903414cc2235fa9b95abe8a467d4303`
Validated tree: `ec9eb843b09d2e905611b4b59f7b4eb6b3bb0fc4`
Branch: `auto/195-session-management`
APK SHA: not generated.

Repaired the verified sixth privacy RETURN. ExportRedactor now tracks an open backtick span independently of the 128-character credential window, preserving its original length across ordinary text, newlines and adjacent parts before a credential label. Label suffix recognition waits for a complete backtick run and ends the span only on an exact length match; a longer run is not split into a close and another opener. An exact label-only span still permits a separate quoted or fenced value.

Added three permanent tests covering both reported leaks, single/double backticks, English/Chinese/decorated labels, whole and character parts, automatic and legal custom titles, body redaction, missing/mismatched delimiters, correct endings followed by ordinary text, and lazy 16 MiB input with an oversized delimiter run. The added state is two saturating integer counters; existing 65,536-character output cap, 128-character context windows, 8-character URL window and all privacy assertions remain unchanged. Only two agent-core source/test files changed; no dependency, UI, host wiring or protected-file edits.

Implementation `9514b137d903414cc2235fa9b95abe8a467d4303`; validated tree `ec9eb843b09d2e905611b4b59f7b4eb6b3bb0fc4`. Final fetch included main `64c71d05068ea06ddb955ebcef8e9c319bde0e59` and remote PR head `04c4d0fa0d7f7dc8ad670143d5d04f0c8fcc6a72`. Both were already ancestors; no merge was needed. Commit tree exactly matches final validation inputs.

Full `python scripts/preflight.py` passed in 366.7s: agent-core: 770 tests / 1 skips, app: 1105 tests / 9 skips, zero failures/errors. Strict configuration cache and no build cache. Storage fixture source/compile, paired UI resources and lint passed (0 errors / 121 warnings). Specified `/opt/homelab-report/theta-gpu-test` passed 29/29 in 182.8s on the same tree (SessionMarkdownExportTest and ChatSessionManagementTest; TEST_HOST=gpu, GRADLE_EXIT=0).

Failure history this round (original evidence retained locally):
- Independent reviewer at `04c4d0fa0d7f7dc8ad670143d5d04f0c8fcc6a72`: 2 tests / 2 failures / 24 seconds. Matching verdict, raw log and metadata were retrieved; both title/body leaks are supported by the recorded inputs.
- Permanent local red on the unchanged implementation: 24 tests / 3 failures in 44.96s, including the bounded oversized-delimiter case. After production fix: 24/24 passed in 39.07s. No assertion was removed and no timeout increased.
- Initial broad rules/state display had encoding/truncation; complete rules were reread as UTF-8 and the full latest state parsed before taking the lock. rg was unavailable; used Git and Python for file searches. No source change occurred during final validation.

未生成 APK（APK SHA 未生成）；未操作手机或模拟器，当前构建视觉未验证。本轮仅修复 agent-core 导出脱敏逻辑，无界面改动。GPU 为 JVM/Robolectric 回归，不替代当前 APK 的系统保存选择器、文件提供方失败/进程重建、小屏/大字体/中英文/明暗主题及 API33 设备验收。8 MiB 单批次安全拒绝、超长行/附件/原始工具数据省略保持；无法确认结束的敏感上下文保守省略，不宣称识别任意无标记未知秘密。新 head CI、R8/签名和正式最终回归由发布器及独立审核端继续。

Raw evidence: `E:\Desktop\AI研究\theta-auto-loop\event-runs\8a846c29-75b4-4c7e-b4f4-eedebef39199`. Writer committed implementation/tests only.

## Preserved previous evidence and failure history (historical SHAs only)

# Issue 195 validation

Current implementation: `2ea1239f948d2ef5eb00247b7064ed7f47d903bc`
Validated tree: `4b7dfeab7329ecb4899b996ec04e837e3adabb0b`
Branch: `auto/195-session-management`
APK SHA: not generated.

Repaired the verified fifth privacy RETURN. Inline code containing both a credential label and its value retains the original backtick length until a matching end; incomplete spans remain private. URL recognition now uses a separate bounded streaming prefix/state, so discarding an oversized output segment cannot expose later URL parameters. Real URL terminators preserve following ordinary text; credential scanning continues through omitted URLs.

Added three permanent regressions covering single/double backticks, English/Chinese/decorated labels, missing/mismatched/partial delimiters, adjacent character parts, supported URL scheme splits, real terminators, overlapping credential/URL context, automatic/custom titles, body output and lazy 16 MiB input. Existing 65,536-character output cap, 128-character context windows and all prior privacy assertions remain intact; URL recognition adds an 8-character window. Only two agent-core source/test files changed; no dependencies, host wiring or protected files changed.

Implementation `2ea1239f948d2ef5eb00247b7064ed7f47d903bc`; validated tree `4b7dfeab7329ecb4899b996ec04e837e3adabb0b`. Final fetch included main `64c71d05068ea06ddb955ebcef8e9c319bde0e59` and remote PR head `718612fb3a02a6a2354c70488c919e3564c57dc4`. Both were ancestors before final checks; no merge was needed. Commit tree exactly matches final validation inputs.

Full `python scripts/preflight.py` passed in 338.7s: fresh core767/1skip and app1105/9skips, zero failures/errors. Strict configuration cache stored; build cache disabled. Storage fixture source/compile, paired resources and lint passed (0 errors/121 warnings). Specified `/opt/homelab-report/theta-gpu-test` passed26/26 in125.1s on the same final tree: SessionMarkdownExportTest and ChatSessionManagementTest; TEST_HOST=gpu, GRADLE_EXIT=0.

Failure history this round (original evidence retained locally):
- Independent reviewer at `718612fb3a02a6a2354c70488c919e3564c57dc4`:2 tests/2 failures/25 seconds. Retrieved the matching verdict and execution log; both title/body leaks verified.
- Local permanent red before production fix:21 tests/3 failures in41.96s, including the bounded oversized-context regression. First fix passed21/21 in34.58s. Added URL terminator, partial-label-close and mixed-context variants before final full preflight/GPU; all passed without further production edits.
- Initial broad rules/state display had encoding/truncation; reread complete rules as UTF-8 and parsed entire state before lock acquisition. rg unavailable; used git/Python searches.
- Read-only thread snapshots during full app tests showed the existing plugin startup-timeout case; the same run completed successfully without intervention or timeout changes. Second snapshot raced worker exit; this was diagnostic only. No assertion was removed or timeout expanded.
- First publication metadata check stopped before file/state writes: an overly broad closing-reference word check also matched ordinary prose about delimiter endings. Corrected the prose/check; implementation and passing validation were unchanged.

未生成 APK（APK SHA 未生成）；未操作手机或模拟器，当前构建视觉未验证。本轮仅修复 agent-core 导出脱敏逻辑，没有界面改动。GPU 为 JVM/Robolectric 回归，不替代当前 APK 的系统保存选择器、文件提供方失败/进程重建、小屏/大字体/中英文/明暗主题及 API33 设备验收。8 MiB 单批次安全拒绝、超长行/附件/原始工具数据省略保持；无法确认结束的敏感上下文保守省略，不宣称识别任意无标记未知秘密。新 head CI、R8/签名和正式最终回归由发布器及独立审核端继续。

Raw evidence: `E:\Desktop\AI研究\theta-auto-loop\event-runs\c3aa34b0-21b3-4602-96c6-23baeb029f3f`. Writer committed implementation/tests only. No logs, XML, APKs or temporary probes committed.

## Preserved previous evidence and failure history (historical SHAs only)

# Issue 195 validation

Current implementation: `3d8a3741e5b2c6a25c60115e6306bbb572a822f3`
Validated tree: `e862b69549992da6ca90703b98a6bb996f5ed07f`
Branch: `auto/195-session-management`
APK SHA: not generated.

Merged current main after the verified conflict RETURN. Resolved the sole conflict in ChatSessionOwner by keeping the session-management delegate alongside main's explicit three-argument entry adapter, scheduled-run overrides and scheduled-run delegate. The adapter calls the new bindEntry signature with its default interactive context. Main's scheduled provider snapshot and this PR's export-only credential extraction both remain present. Host entry points remain brief wiring. No additional source refactor, dependencies or protected-file edits; docs/testing/195/summary.md remains unchanged for the publisher.

Implementation `3d8a3741e5b2c6a25c60115e6306bbb572a822f3`; validated tree `e862b69549992da6ca90703b98a6bb996f5ed07f`. Included main `64c71d05068ea06ddb955ebcef8e9c319bde0e59` and remote PR branch `bfed0e78a3d0f6055ac328eeacde287be762f5a8` after final fetch. Merge commit tree exactly matches both validation inputs.

Full `python scripts/preflight.py` passed in 316.2s with strict configuration cache stored and build cache disabled. Fresh app results: 1105 tests, 0 failures/errors, 9 skips (1096 passed). Agent-core was UP-TO-DATE: its subtree `a36564516b11dabdf55b211a0684550a2b278b2c` and relevant SDK/root build inputs are identical to implementation `ec17e1f3e3ddb1af696c73b82ab38c6aa2d6d3ee`; reuse its 764 tests / 0 failures/errors / 1 skip, without claiming a fresh full core run. Storage fixture source/compile, 884 bilingual resource keys and lint passed (0 errors, 121 warnings).

Specified GPU `/opt/homelab-report/theta-gpu-test` passed 55/55 in 125.9s on the same merged tree; TEST_HOST=gpu, GRADLE_EXIT=0. Covered SessionMarkdownExportTest, ChatSessionManagementTest, ChatEntrySessionsTest and ChatScheduled*Test, including scheduled queue, presence, recovery and outcome behavior. No assertions/timeouts changed; no new tests required for this wiring-only merge resolution.

Failure history for this conflict round (original evidence retained locally):
- GitHub reported the PR conflicted with main 64c71d05; after fetch, the only textual conflict was ChatSessionOwner wiring.
- First merge exited 128 before mutation because Git committer identity was unset. Repeated with the required per-command ByteJuno identity; merge returned the expected conflict, then it was resolved and validated.
- First broad rules/state output had encoding/truncation and rg was unavailable. Rules were reread completely as UTF-8 and full state parsed before lock acquisition; Python/git used for searches.
- No tests failed in this round. A read-only thread snapshot during the full app suite showed active plugin-test execution; the same run completed successfully without interruption or timeout changes. All earlier privacy-test failures remain below with their original SHAs.

未生成 APK（APK SHA 未生成），未操作手机或模拟器，当前构建视觉未验证。本轮仅解决宿主接线合并冲突，无新增界面行为。GPU 为 JVM/Compose/Robolectric 回归，不替代当前 APK 的系统保存选择器、文件提供方失败/进程重建、小屏/大字体/中英文/明暗主题及 API33 设备验收。原导出的 8 MiB 单批次安全拒绝、超长行/附件/原始工具数据/URL 省略和保守脱敏限制保持。新 head CI、R8/签名及正式最终回归由发布器和独立审核端继续。

Raw evidence: `E:\Desktop\AI研究\theta-auto-loop\event-runs\122dc400-b167-4e3a-807f-b3544550f686`. Writer committed the verified merge only; publisher owns the unique summary and remote publication.

## Preserved previous evidence and failure history (historical SHAs only)

# Issue 195 validation

Current implementation: `ec17e1f3e3ddb1af696c73b82ab38c6aa2d6d3ee`
Validated tree: `2f7e76de086425fe9820df1b94c730bae2954919`
Base included: `a7a42a85f44418be33b7e77635f38f28d6e47a7d`
Remote PR branch included: `2c17dba6d61b013c1ea75d44b0c9aab9ed9ae1a5`
Branch: `auto/195-session-management`
APK SHA: not generated.

Fourth RETURN repairs Markdown credential recognition in ExportRedactor. English/Chinese bold and inline-code labels are recognized on either side of the separator; pending closing markup is consumed separately from the value. Single/double backtick sensitive values persist across newlines and adjacent text parts until an exact-length closing run; malformed/unclosed spans remain private. Underscore-wrapped token labels and a second field after an indented inline close are covered. Existing fence, YAML, configured-secret and bounded export behavior remains covered.

Four new permanent tests exercise automatic titles, normalized legal custom titles, body redaction, ordinary prose recovery, wrong/long/short/missing delimiters, character-by-character parts, multiple same-line fields, over-cap label recognition and lazy 16 MiB values. Only two agent-core source/test files change. Existing assertions and timeouts remain intact; no new dependencies or protected files.

CommonMark reuse assessment: inspected app MarkdownDocument.kt and upstream commonmark-java 0.33.0 Parser.parseReader, DocumentParser, LineReader and BackticksInlineParser (https://repo.maven.apache.org/maven2/org/commonmark/commonmark/0.33.0/commonmark-0.33.0-sources.jar). Even parseReader builds a full document AST; LineReader accumulates full lines and code spans collect their full contents. The app wrapper also returns original text above 256 KiB, and unmatched backticks are rendered as literal text. These semantics cannot provide the exporter’s bounded cross-part redaction or conservative omission of unclosed secrets; commonmark is also app-only while this path is in agent-core. Reuse the verified exact-length backtick rule, retain bounded streaming recognition and no added dependency. The existing 65,536-character output line cap/128-character recognition windows and constant delimiter counters remain in place.

Full `python scripts/preflight.py` passed in 239.5s: core764/1skip and app1075/9skips, zero failures/errors. Strict configuration cache stored, build cache disabled. Bilingual resource checks (824 keys), storage fixture source/compile and lint passed (0 errors/117 warnings). Specified GPU `/opt/homelab-report/theta-gpu-test` passed23/23 in109.1s on the identical final tree (SessionMarkdownExportTest and ChatSessionManagementTest); TEST_HOST=gpu, GRADLE_EXIT=0. Implementation commit tree equals tested tree.

Failure history this round (raw evidence retained locally):
- Independent reviewer fourth RETURN: first GPU execution2 tests/2 failures/26s; second1 test/1 failure/31s. Confirmed formatted credential labels and multiline inline-code secrets leaked into title/body. Original verdict and execution transcript retained.
- Local permanent red:18 tests/5 failures in25.1s. Four new regressions reproduced privacy defects; one existing case additionally exposed the new legal-title test helper retaining a tab. Normalized all whitespace in the legal-title fixture; existing assertions/timeouts unchanged.
- Initial green18/18 in23.0s. Added concrete counterexamples for underscore-wrapped token and second credential field after indented inline close:18/2 failures in20.5s. Fixed production recognition and continuation handling; corrected18/18 in21.5s, then final full preflight and GPU above.
- Initial read-only source-review/state setup had a Python unmatched-parenthesis SyntaxError before any mutation. Corrected setup; original error retained. First broad rule/state display was encoding/truncation affected; rules reread fully as UTF-8 and state parsed before lock acquisition; rg was unavailable and Python/git search used.

未生成 APK（APK SHA 未生成）；未操作手机或模拟器，当前构建视觉未验证。本轮仅修改导出脱敏状态，没有界面改动。GPU 为 JVM/Robolectric 测试，不替代当前 APK 的系统保存选择器、文件提供方失败/进程重建、小屏/大字体/中英文/明暗主题及 API33 设备验收。单个历史批次超过 8 MiB 仍安全拒绝；超长行、附件、原始工具参数/结果、回放数据和 URL 仍省略。脱敏覆盖配置凭据、标记凭据和 PEM；无法确认结束的敏感上下文保守省略，不宣称识别任意无标记未知秘密。新 head CI、R8/签名和正式最终回归由发布器及独立审核端继续。

Raw evidence: `E:\Desktop\AI研究\theta-auto-loop\event-runs\59ba5507-d134-4e2b-828c-a325ed0ba7b6`. No logs/XML/APKs or temporary probes committed.

## Preserved previous evidence and failure history (historical SHAs only)

# Issue 195 validation

Current implementation: `fc571cd396bd305182553bb19e3b8285b43fd5fd`
Validated tree: `3835a04461d38059e5702cd6b56cdeb75ae52181`
Base included: `a7a42a85f44418be33b7e77635f38f28d6e47a7d`
Remote PR branch included: `37c9f2292596ce63308e359c298e6feac29f575b`
Branch: `auto/195-session-management`
APK SHA: not generated.

Third RETURN repairs YAML doubled single quotes and Markdown fenced credential values. Sensitive context survives adjacent text parts and over-limit lines, ends only on a confirmed closing delimiter, and conservatively omits unclosed blocks. One/two marker scalars resume same-line field scanning. Three new permanent regressions cover automatic/explicit titles and body privacy, ordinary text recovery, doubled-quote/backslash combinations, short/wrong/trailing-content/overindented endings, missing close, every-character part boundaries and 16 MiB lazy input. Recognition uses counters and existing bounded buffers. Earlier export filtering and search/paging fixes remain included. Existing assertions/timeouts remain intact. Only two agent-core source/test files changed; no protected files or dependencies changed.

Full `python scripts/preflight.py` passed in 235.7s: core760/1skip, app1075/9skips, zero failures/errors; strict configuration cache reused and build cache disabled. Bilingual resources, storage fixture source/compile and lint passed (0 errors/117 warnings). Specified GPU `/opt/homelab-report/theta-gpu-test` passed19/19 in112.7s on the identical final tree: SessionMarkdownExportTest and ChatSessionManagementTest; TEST_HOST=gpu, GRADLE_EXIT=0. Commit tree equals tested tree.

Failure history this round (raw evidence retained locally):
- Independent reviewer third RETURN:2 tests executed,2 failed,BUILD FAILED in24s. YAML doubled quotes and Markdown fenced credentials leaked in both title and body. Original verdict/execution log preserved.
- Local permanent red before production fix:13 tests,2 failures,23.3s. Expanded initial green:14/14 in19.1s.
- First candidate tree33740b2741266ccb273fd5dcf5c9689803ad46e9: GPU19/19 in107.9s; full preflight passed239.8s. Not rebound to final head.
- Additional boundary counterexample (one/two leading markers followed by another credential field) failed14/1 in17.0s. Fixed production scanning; retained assertions. Final full preflight/GPU above reran successfully on corrected tree.
- Initial publication metadata validation stopped before file/state write due to an overbroad closing-reference string check. Corrected prose; implementation and test evidence unchanged.

未生成 APK（APK SHA 未生成）；未操作手机或模拟器，当前构建视觉未验证。本轮只修复导出脱敏逻辑，没有界面改动。GPU 为 JVM/Robolectric 测试，不替代当前 APK 的系统保存选择器、文件提供方失败/进程重建、小屏/大字体/中英文/明暗主题和 API33 设备验收。超过 8 MiB 的单个历史批次仍安全拒绝；超长行、附件、原始工具参数/结果、回放数据和 URL 仍省略。脱敏覆盖配置凭据、标记凭据及 PEM；未闭合敏感引号/围栏保守省略，不宣称识别任意无标记未知秘密。新 head CI、R8/签名及正式最终回归仍由发布器和独立审核端继续。

Raw evidence: `E:\Desktop\AI研究\theta-auto-loop\event-runs\0af766db-821d-4671-b881-94513952616c`. Publisher owns this unique summary and remote publication; independent reviewer owns CI/final regression/merge. Writer did not commit this summary or any probes/raw evidence.

## Historical evidence (not rebound to current head)

# Issue 195 validation

Current implementation: `5c7688dae42265b9d28c9b9fb27540c033773269`
Validated tree: `be9d5702d8d068b1a483ee3954b4ed45e4b0614d`
Base included: `a7a42a85f44418be33b7e77635f38f28d6e47a7d`
Remote PR branch included: `bf76cb3ff11b1394ac17316868d3565fab9b7103`
Branch: `auto/195-session-management`
APK SHA: not generated.

Second RETURN repairs credential context across multiple fields on one line, YAML plain-scalar continuation and over-limit lines. The bounded streaming scanner inspects discarded characters and preserves state across adjacent parts; incomplete/unfamiliar PEM headers are conservatively hidden until a complete end marker. Quoted fields resume scanning after closing quotes. Three permanent regressions check automatic and explicit titles, body secrecy, following ordinary prose, escaped quotes, markers crossing the 65536-character cap/part boundary, long whitespace, unknown PEM headers and about 16 MiB of lazy input with bounded output. Existing assertions/timeouts remain unchanged. Only two agent-core source/test files changed; no protected files, new dependencies, temporary probes or raw evidence committed.

Final `python scripts/preflight.py` passed in 246.6s, strict configuration cache (stored), build cache disabled. Core757/1skip and app1075/9skips, zero failures/errors. UI resources, storage fixture source/compile and lint passed (0 errors,117 warnings). Full local tests reran on the final tree. Specified GPU `/opt/homelab-report/theta-gpu-test` passed16/16 in105.0s on the identical tree: SessionMarkdownExportTest and ChatSessionManagementTest; TEST_HOST=gpu, GRADLE_EXIT=0. Commit tree equals tested tree.

Failure history this round (raw evidence retained locally):
- Independent reviewer second RETURN:3 tests executed,3 failed,BUILD FAILED in25s. Multi-field JSON, YAML continuation and oversized PEM all leaked into exported titles. Original verdict and execution log preserved; no temporary Probe committed.
- Local permanent red before production fix:11 tests,3 failures,22.0s; original log/XML preserved.
- Initial fix green:11/11 in15.3s. Added boundary variants before final full preflight/GPU; both final validations passed without further code edits.

未生成 APK（APK SHA 未生成）；未操作手机或模拟器，当前构建视觉未验证。本轮仅修复导出脱敏状态，无界面改动。GPU 为 JVM/Robolectric 测试，不替代当前 APK 系统保存选择器、文件提供方失败/进程重建、小屏/大字体/中英文/明暗主题及 API33 设备验收。超过 8 MiB 的单个历史批次仍安全拒绝；超长行、附件、原始工具参数/结果、回放数据和 URL 仍省略。脱敏覆盖配置凭据、标记凭据及 PEM；不完整 PEM 保守省略至完整结束标记，不宣称识别任意无标记未知秘密。新 head CI、R8/签名和正式最终模拟器回归由发布器及独立审核端继续。

Raw logs/XML and reviewer diagnostics: `E:\Desktop\AI研究\theta-auto-loop\event-runs\353569d1-0e1f-45a9-bb13-222a5b103ebd`. Publisher owns this unique summary and remote publication; independent reviewer owns CI/final regression/merge.

## Historical evidence (not rebound to current head)

# Issue 195 validation

Current implementation: `3026ed1b91df1068f20b1ca16f0ea2408865b708`
Validated tree: `9deda7614e068405d2507cecd30267e25fd76186`
Base included: `a7a42a85f44418be33b7e77635f38f28d6e47a7d`
Remote PR branch included: `22ec96fbde7114933be528dbfe6577e008e496e9`
Branch: `auto/195-session-management`
APK SHA: not generated.

The RETURN fixes credential context across lines/adjacent text parts and messages/batches (including PEM), redacts configured multiline secrets before line splitting, derives default titles from bounded original first-user content before compaction, and removes existing document envelopes before title/body export. Selection/deletion refresh and load-more now share search state and database cursor; unfiltered selected-row visibility and pinned ordering remain intact. Six new permanent regression tests cover these inputs, remaining old search hits, deleted pinned page boundaries, continued paging and empty search results. Existing assertions and timeouts remain unchanged. No protected files, temporary probes, raw evidence or dependencies were committed.

Final `python scripts/preflight.py` passed in 211.8s with strict configuration cache, cache reused and build cache disabled. App 1075 tests / 9 skips; core 754 / 1 skip; zero failures/errors. The final Gradle reused the already-passing core suite from preflight-final because only app refresh changed; core subtree `cfc82859bb961b1f19321fd72568eddde9a92122` is byte-identical. App reran. UI resources (824 bilingual keys), storage fixture source verification/compile and lint passed (0 errors / 117 warnings).

Specified GPU entry `/opt/homelab-report/theta-gpu-test` passed on current tree `9deda7614e068405d2507cecd30267e25fd76186`: TEST_HOST=gpu, GRADLE_EXIT=0, 112 tests / 0 failures, 143.3s. Covers SessionMarkdownExportTest, SessionPreviewTest, SessionMetadataStoreTest, ChatSessionManagementTest, ChatSessionMenuTest and complete ChatSessionOwnerTest. This is unit/Compose/Robolectric evidence, not current APK visual acceptance.

Failure history for RETURN round (retained locally):
- Independent reviewer: 2 core probes / 2 failures. First app probe missed ComposerDocument import and ran 0 tests; corrected app probes ran 3 tests / 3 failures (title prefix, document envelope, deleted search results). Reviewer verdict and original log retained; no probes copied into Git.
- Permanent core red: 8 tests / 2 failures before production fixes, 54.0s. App red first had test vararg type compile error (0 tests, 30.4s); corrected call ran 7 tests / 4 failures, 65.1s.
- First green attempt: 8 core / 1 failure because concatenated oversized part swallowed the next omission marker. Fixed production boundary handling, unchanged assertions. Targeted second: core8 + app7 passed in34.9s.
- First full checks on tree4c7b8c56a5cba057b7eb64576d16ae036385dbdb: GPU112 / 1 failure (175.5s), preflight core754 passed but app1075 / 1 failure (241.2s). Both exposed the existing unfiltered selected-row visibility contract. Fixed selected-row presentation without injecting nonmatching rows into search, and retained pinned grouping/cursor. Corrected final checks above pass.

未生成 APK（APK SHA 未生成）；未操作手机或模拟器，当前构建视觉未验证。GPU 为 JVM/Compose/Robolectric 回归，不能替代系统 CreateDocument、文件提供方失败/进程重建、当前 APK 小屏/大字体/中英文/明暗主题、API33 设备验收。超出 8 MiB 的单个历史批次安全拒绝；超长单行及附件、原始工具参数/结果、回放数据、URL 省略。脱敏覆盖已配置凭据、标记凭据及 PEM；对不完整敏感上下文保守省略，不宣称识别任意无标记未知秘密。新 head CI、R8/签名与规定最终模拟器回归由发布器及独立审核端继续。

Raw logs/XML and reviewer diagnostics: `E:\Desktop\AI研究\theta-auto-loop\event-runs\1674db62-3d97-4fb2-8e15-0c400ec865ca`. Publisher owns updating this unique summary and pushing the implementation. Independent reviewer owns final CI/regression/merge.

## Historical initial implementation evidence (not rebound to current head)

# Issue 195 validation

Implementation: `523b856c9fc6e3489219c92001e8359a93d4d446`
Validated tree: `f7f6a9eb7e8719214c7608cc9de7ea97f39a7ff3`
Base included: `a7a42a85f44418be33b7e77635f38f28d6e47a7d`
Branch: `auto/195-session-management`
APK SHA: not generated.

Implemented additive schema 11 session metadata; rename/reset; pinned groups and full-index title/preview search; guarded session menu; system Markdown document export with streamed chronological batches, secret redaction, attachment omission and ledger status/effect summaries. No protected file edits or third-party additions.

Final checks: `python scripts/preflight.py` with strict configuration cache and no build cache passed in 237.9s. Core: 752 total, 0 failures/errors, 1 platform skip. App: 1071 total, 0 failures/errors, 9 platform skips. `:app:verifyUiResources`, `:app:lintDebug` (0 errors, 117 warnings), `:samples:storage-fixture:verifyStorageFixtureSources` and `:samples:storage-fixture:compileDebugKotlin` passed. Fifteen new regression tests include actual Compose/Robolectric menu interactions in English/light and Chinese/dark/320dp/2x font. This is semantics/interaction evidence, not current-APK visual acceptance.

Failure history (retained, no assertion removal or timeout expansion):
- preflight-first: UI checker rejected technical MIME/write-mode/filename literals in a composable file; moved constants to non-UI feature helper.
- preflight-second: one new JUnit method returned an exception rather than Unit; fixed method type. English rename dialog idling failed; app worker subsequently exhausted its 512MiB heap and existing owner tests produced NPE/OOM. Captured thread/heap diagnostics and terminated only verified own worker 28592; retained interrupted result and XML.
- targeted-third: 7/8 core and 18/19 app. Synthetic image size exceeded the existing history contract; corrected to a valid reference. core-fourth passed 8/8. English isolated menu reproduced the idle failure; explicit bounded dialog width fixed both locales without weakening assertions/timeouts.
- gpu-first on earlier tree de39cfa22552f4c0b5061f36784681dd72480554 returned GRADLE_EXIT=1 despite summary 107 tests/0 failed. Not counted as success. Existing wrapper removed raw scratch and did not expose underlying error. Current implementation is supported by the final full Windows preflight, not this GPU attempt.
- Final code additionally streams multiline text and emits actual ledger cancellation/UNKNOWN state; final full suite above includes these changes. No code changed during final validation or before the matching implementation commit.

未生成 APK（APK SHA 未生成）；未操作手机或模拟器，当前 APK 视觉未验证。Compose/Robolectric 中英文、小屏大字体与明暗主题交互测试不能替代实际渲染、系统保存选择器、文件提供方写入失败/进程重建和 API33 真机验收。超过 8 MiB 的单个历史原子批次会安全拒绝导出；超过 65536 字符的单行及附件/原始工具参数和结果/回放数据/URL 被省略，普通长篇多行正文逐行保留。脱敏覆盖配置内服务商/MCP凭据和常见凭据格式，不宣称识别任意无标记的未知秘密。R8、签名、新 head CI 与规定最终回归待发布器和独立审核端。

Raw evidence retained locally: `E:\Desktop\AI研究\theta-auto-loop\event-runs\46d6be17-54ff-4b1a-88fa-bf18f365b442`. Logs/XML/archives are excluded from Git. No phone/device access. No writer push, PR creation or summary commit. Publisher owns the unique summary and remote publication; reviewer owns CI/final regression/merge.
