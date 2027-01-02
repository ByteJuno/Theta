# Theta Android · Miuix 逐页审计

本页按构建记录已核对的范围，不是最新界面的操作手册。新改动按 [UI 设计规范](../UI_DESIGN.md)指定的 Miuix Skill 复核，在对应入口补记版本、检查方法、结果和未测项；保留旧截图与原提交的对应关系。

## 增量复核：输入预测与目标条

- 源码基线为 `982d1775`；`98666cf9` 只补充预测预览导出和设置相邻行断言。依据同一版 Skill `ff8d29a` 的 `layout`、`preferences`、`overlays` 与 `verify`，复用设置开关、模型选择器和弹层宿主。目标条仅组合顶部圆角、语义色和既有操作，不另建主题或全屏采样层。
- 新增 `INPUT_PREDICTION` 后，当前设置目录为 **8 组、26 个静态入口、31 个目的地**。下方历史表与 180 帧截图仍对应原来的 30 个目的地，不能作为新增页面的设备验收。已按源码顺序核对 UI 规范中的全部 26 个标题和路由，并检查本次文档的本地链接。
- 输入预测默认关闭。`InputPredictionsTest`、`ChatPredictionTest` 验证开启后才请求、只观察前台新完成的一轮、切会话或离页取消、配置失效和迟到结果隔离；`ComposerCommandsTest` 在两种风格下分别验证软键盘提交空格和实体空格键填入完整草稿，不自动发送，不覆盖已有输入或失效草稿，清空后可再次显示同一条建议。
- `ComposerCommandsTest` 验证目标条两侧比输入框各窄 14 dp、底边与输入框上沿相接，以及详情、编辑、暂停、继续和删除确认；覆盖 Material 3 常规宽度、Miuix 320 dp 和 1.35 倍字。`InputPredictionSettingsTest` 验证默认关闭、费用说明、独立模型与推理强度、持久化、损坏设置停用，以及 Material 3 320 dp / 1.5 倍字的滚动可达性。
- Linux 隔离测试宿主的相关回归 **241 项通过，0 失败、0 错误、0 跳过**。还覆盖聊天双风格、紧凑布局、待发列表、身份与模型、目标详情、设置双风格、显示字号与玻璃排版检查。首轮扩展回归曾有 1 项失败：旧设置测试把「会话标题」和「长期记忆」当作相邻项；补入预测行后逐一检查两段间距，保留原 2 dp 断言，重跑全部相关测试通过。未修改断言阈值或超时来放行。
- 下图由上述 Robolectric / Compose 测试导出，使用测试会话和模拟模型目录。它们是布局与交互证据，**不是模拟器、真机或真实付费服务验收**。本次未重跑历史全页面六态设备巡检，也未实测各输入法的组字、长按菜单和读屏手势。

| 检查面 | Miuix 深色 | Material 3 浅色 |
| --- | --- | --- |
| 空输入框的预测与空格提示 | [预测预览](evidence/miuix-audit/input-prediction-hyper.png) | [预测预览](evidence/miuix-audit/input-prediction-material.png) |
| 收窄并贴合输入框的目标条 | [320 dp / 大字](evidence/miuix-audit/goal-strip-hyper.png) | [常规宽度](evidence/miuix-audit/goal-strip-material.png) |
| 预测设置 | [独立模型与强度回退](evidence/miuix-audit/input-prediction-settings-hyper.png) | [320 dp / 大字滚至说明](evidence/miuix-audit/input-prediction-settings-material.png) |

## 范围与版本

- 依据 [compose-miuix-ui/miuix-skills @ ff8d29a](https://github.com/compose-miuix-ui/miuix-skills/tree/ff8d29ab6252c474e9cb3d8335bc7c1f84c98b9e/skills/miuix) 的 `SKILL.md`、`references/{setup,theme,layout,groups,preferences,surfaces,overlays,navigation,verify}.md`。沿用 Theta 既有 Miuix/Hyper 与 Material 3 双风格；它们不是 OS3/OS4 开关。保留应用的路由、文案、数据回调与返回栈，不把示例的 Pager 或桌面窗口引入设置层级。
- 2027-01-02：Skill 示例与 [上游发布](https://github.com/compose-miuix-ui/miuix/releases/tag/v0.9.5-rc08) 均为 `0.9.5-rc08`。`gradle/libs.versions.toml` 的 UI、Blur、Glass、Material、Symbols、Preference 共用版本；`:app:dependencyInsight --configuration debugRuntimeClasspath --dependency top.yukonga.miuix.kmp` 确认 Android 解析一致，没有再升级的版本差。
- [#612](https://github.com/ByteJuno/Theta/pull/612) 已合入 `d92f34a0`，该 PR 的 build、paired-keep-size 均通过。下述跟进基于该提交，不沿用上一次 CI 结论。

## 2027-01-02：MCP 零 TTL 与流式诊断补验

- 联合工作区基于 [#624](https://github.com/ByteJuno/Theta/pull/624) 的 `e0bc2400`，叠加 [#623](https://github.com/ByteJuno/Theta/pull/623) 的 `57b22a4b` 流式修复，另补旧版 MCP 输入续轮测试及协议说明。
- 按 Miuix Skill `ff8d29a` 的 `SKILL.md` 与 `references/verify.md` 核对。受影响入口为「设置 → MCP」的连接状态，以及聊天错误卡片的详情和「复制报错」；沿用双风格共享的状态映射与复制逻辑，没有新增路由、弹层或返回行为。
- Windows / JDK 25：`OpenAiChatTest` 与 MCP 核心测试共 79 项、App 的 MCP 集成/引用/记录/预设及聊天诊断测试共 45 项，均无失败或跳过。随后 `:agent-core:test` 全量共 944 项，943 通过、1 跳过，无失败或错误。新增回归覆盖 `2025-11-25` 协议下零 TTL 连接的输入续轮：目录未变时正常提交，目录变化时不发送旧续轮，保留先前调用的副作用不确定性。
- `:app:verifyUiResources` 通过全部 4328 个英文、简体和繁体键；`:app:assembleDebug` 通过。尾帧测试使用合成 SSE，MCP 使用本机回环 HTTP，未访问真实账号或付费模型。
- 本轮未做 Compose 渲染、模拟器、真机或双风格六态交互验收，也未获得真实中转的脱敏 SSE 尾帧。旧截图与上述 JVM 测试均不作为这些路径的实测证据。

## 运行证据索引

**模拟器**：Pixel 8 API 36、1080×2400、英文、系统浅色；用 `android-lab/phone.py` 在 `emulator-5554` 点按、输入、返回、抓帧。以 `SettingsNavigation.kt` 的 30 个枚举值对照 `MainActivity.kt`、`SettingsScreen.kt` 及其子页。每行按 **Miuix 跟随系统 / 浅 / 深、Material 3 跟随系统 / 浅 / 深** 排列。跟随系统与强制浅色的实际亮度相同，选中项不同。

- [图 1](evidence/miuix-audit/routes-1.png) · [图 2](evidence/miuix-audit/routes-2.png) · [图 3](evidence/miuix-audit/routes-3.png) · [图 4](evidence/miuix-audit/routes-4.png) · [图 5](evidence/miuix-audit/routes-5.png) · [图 6](evidence/miuix-audit/routes-6.png)：`fce89fda` 的 30 个根表面 × 6 种偏好，共 180 帧。按设置搜索或实际父入口进入，返回后重新定位。核对标题、空态、分组、语义色、选中/禁用状态和系统栏；长列表截图只代表可见区域。表中 2.3 表示图 2 第 3 行。
- [图 7 · 六态交互](evidence/miuix-audit/routes-7.png)：会话抽屉、模型 Sheet、显示尺寸、从外观返回的设置搜索。逐列打开，不从外观页单张截图推断其他页面。
- [A · 详情与输入](evidence/miuix-audit/device-forms.png)、[B · 分区与面板](evidence/miuix-audit/device-panels.png)：同一构建的表单、菜单、系统键盘、Back、工作流、环境和权限目录；md 为 Material 3 深色，hd 为 Miuix 深色。
- [F · 最终改动复验](evidence/miuix-audit/final-smoke.png)：`c6aa6c43` Debug 覆盖安装后冷启动，About 确认版本。复验后加的三处选择列表及取消路径，最后切回 Miuix 跟随系统。APK SHA-256：`13CB9C59E73DC6046212F1FD0CD5B276C60DE0BC6C1E59BCC70325915D4B4AA4`。

**Compose / Robolectric**：使用本地样本驱动非空状态，不要求连接真实账号、安装插件或调用付费服务。[C · 会话、角色与模型](evidence/miuix-audit/fixtures-chat.png)、[D · 设置详情](evidence/miuix-audit/fixtures-settings.png)、[E · 主题和对比](evidence/miuix-audit/fixtures-themes.png) 取自本轮测试导出，图注对应导出文件名（前两个聊天图注简写尺寸）。这是测试宿主绘制结果，并非 AVD 或真机。下表按实际断言记录交互或状态验证，不把所有单测都当作渲染测试。

- [G · 弹层窗口对照](evidence/miuix-audit/fixtures-modals.png)：第一行是 Miuix 深色待发列表、Material 3 大字待发编辑与上下文摘要，第二行是来源检索、任务时间线和多智能体工作台。由 `ChatFollowUpsTest`、`ChatContextSheetTest`、`ChatSourcesSheetTest`、`TaskCenterTest`、`SubagentCardTest` 渲染。
- [H · 跟随系统时保留草稿](evidence/miuix-audit/fixtures-night.png)：`DisplaySizeTest` 在两种风格下打开「显示与字号」，将界面调至 101%，保持弹层打开，用 Compose 的 `LocalConfiguration` 切换 Android 夜间配置（浅→深→浅）。检查宿主表面亮度、插件 SDK 的深色标记和未提交的编辑值，取消后仍为 100%。图中浅色取自切回后的帧；不等同于切换模拟器全局设置或重建 Activity。

- [I · 顶栏身份与输入区模型](evidence/miuix-audit/fixtures-picker.png)：集成 [#614](https://github.com/ByteJuno/Theta/pull/614) 后，按会话、顶栏身份、输入区模型排列。上排 Miuix 英文浅色，下排 Material 3 中文深色、320 dp、1.6 倍字。图 1、图 7 及首轮存档仍为各自构建时的入口，不代表新版两张 Sheet 的内容。

- [J · 音色列表与分类](evidence/miuix-audit/fixtures-voices.png)：集成 [#616](https://github.com/ByteJuno/Theta/pull/616) 后，分别核对内置音色、模拟账号目录及编辑草稿。横向分类和纵向音色列表是两个独立单选组；账号目录来自 MockWebServer，不是实际账号。

## 逐页核对

| 目的地 | 源码入口和子表面 | 图.行 | 运行路径和处理结果 |
| --- | --- | --- | --- |
| CHAT | `ChatScreen`、`ChatRoute`、`DefaultChatSurface`、会话抽屉、模型/Persona 选择器、消息与工具详情 | [1.1](evidence/miuix-audit/routes-1.png) | 会话抽屉见图 7。新版 `ChatIdentitySheet` 与 `ChatModelSheet` 分开，模型、少量人格和窄屏推理强度各自成组。`ChatReadingDesignTest` 验证身份与模型单选分组、入口隔离及选择回调（I）；`ChatDualShellTest` 验证双风格多轮消息、长工具输出内滚、键盘抬起后加号菜单与模型切换；`ChatSessionDrawerTest` 验证搜索、分组重建。工具详情、来源、批量删除和审批见 C、G。 |
| HOME | `SettingsHome`、索引分组/搜索、快捷路由与动态插件设置项 | [1.2](evidence/miuix-audit/routes-1.png) | 设置首页搜索→外观切换→返回仍显示原词（图 7）。`SettingsIntegrationScreenTest` 验证双风格清除按钮只有一个、跨语言别名定位，`SettingsNavigationTest` 验证直接入口不生成多余父页。 |
| PROVIDERS | `ProviderConnectionsScreen`、服务商表单、`ProviderModelSheet`、模型编辑/目录/删除和替换确认 | [1.3](evidence/miuix-audit/routes-1.png) | 新建→自定义连接→Back 后没有新增条目（A）。`ModelDirectoryTest` 验证目录筛选、协议切换、模型编辑、批量导入预览和取消默认模型移除（C）。密钥重新输入失败不覆盖记录由 `ProviderSettingsEditorTest` 验证。 |
| USAGE | `UsageSettingsScreen`、时间范围/账本/趋势、价格编辑与清空确认 | [1.4](evidence/miuix-audit/routes-1.png) | `UsageSettingsUiTest` 实测双风格区间、价格覆盖、清空和 Activity 重建；按 provider/model 定位草稿，不在重建时提交。参考价改为单选，验证倍率与币种换算。 |
| PERSONAS | `IdentitiesScreen` 人格模式、默认提示词及相关 Persona 选择器 | [1.5](evidence/miuix-audit/routes-1.png) | 采集时经聊天模型 Sheet，新版经聊天顶栏 → Assistant personas（I）。核对默认提示词、无插件空态、插件回链；`ChatDualShellTest` 验证大目录搜索与管理回调，`CharacterLibraryTest` 验证切换角色/人格保留选页，`SettingsIntegrationScreenTest` 验证独立运行提示。未改变离页保存策略。 |
| MEMORY | `MemoryScreen`、详情/编辑/预览、简报、研究笔记和学习提案 | [2.1](evidence/miuix-audit/routes-2.png) | `MemoryScreenTest` 验证增改、置顶、过滤与清空确认；`MemoryDocumentsTest`、`BriefInputEditorTest`、`BriefExclusionsEditorTest` 覆盖预览/冲突与简报字段（D）；`ResearchNoteUiTest`、`LearningProposalsUiTest` 覆盖笔记导出前确认及提案审批。 |
| AUTOMATION | `AutomationScreen`、任务详情/编辑、笔记本、归档、工具与日期/时间选择 | [2.2](evidence/miuix-audit/routes-2.png) | `TaskCenterTest` 验证目录→详情返回、笔记本重建、归档筛选分页、工具取消/保存和调度时间校验（D）；`AutomationEditorTest` 验证窄屏大字、模型和事件表单。归档 Sheet 与其余弹层一并恢复内边距。 |
| MCP | `McpScreen`、连接详情/认证编辑、预设与调用记录 | [2.3](evidence/miuix-audit/routes-2.png) | 添加连接→选 Bearer→只输入名称 Draft，第一次 Back 收键盘且保留名称，第二次回空列表；调用记录默认 All（A）。`McpCallsScreenTest` 验证搜索和清除确认。保留历史页，不将令牌写入 Bundle。 |
| PLUGINS | `PluginsScreen`、发现/市场、详情、安装、脚本编辑/测试与插件数据页 | [2.4](evidence/miuix-audit/routes-2.png) | 搜索 extensions 后选最后的 Extensions and plugins，不把首行 Skills 算作插件页。管理菜单见 A；`PluginsScreenTest`、`MarketDiscoverTest` 覆盖两种导入菜单、详情、安装确认及撤回态（D）；`HostThetaUiKitTest` 验证动态容器嵌套返回，`ScriptPluginsUiTest` 验证脚本开关和删除。 |
| WEB_SEARCH | `WebSearchSettingsScreen`、自定义 Profile 编辑、响应映射/测试、密钥和恢复确认 | [2.5](evidence/miuix-audit/routes-2.png) | 引擎下拉见 A。`SettingsIntegrationScreenTest` 验证两种风格下自定义搜索与阅读配置分离、密钥清除及恢复默认确认；`ReaderFormatEditorTest` 验证切换保留 JSON 映射。 |
| DEVICE_PERMISSIONS | `DevicePermissionsScreen` 全部分区、状态总览、跳系统设置与分区目录弹层 | [3.1](evidence/miuix-audit/routes-3.png) | 从后台分区调出单选目录，逐项打开常用、后台、通知渠道、闹钟、屏幕、无障碍、虚拟显示和通知访问（B）。`SystemSettingsPolishTest` 验证权限刷新和大字；未申请 Root 或更改系统授权。 |
| HOST_CAPABILITIES | `HostCapabilitiesScreen` MODE/INSTALL/TOOLS/FILES/BROWSER 面板及安装/移除确认 | [3.2](evidence/miuix-audit/routes-3.png) | 逐项打开模式、安装、工具、文件、浏览器（B）；模式及发行版单选有组语义。安装、移除确认仅核对源码，不在 AVD 改动运行环境。 |
| REMOTE_CONTROL | `RemoteControlSettingsScreen`、端口/令牌/口令、设置保存与调用记录子页 | [3.3](evidence/miuix-audit/routes-3.png) | 调用记录默认 Incoming，与 MCP 入口区分（A）。`RemoteControlSettingsUiTest` 验证端口、令牌和复制；保存子页标记，不持久化未提交的密码明文。 |
| SAFETY | `ChatApprovalDialog` 设置入口、授权状态/规则摘要与跳转到工具规则 | [3.4](evidence/miuix-audit/routes-3.png) | Manage grants → TOOLS → Back 回安全设置。`SettingsIntegrationScreenTest` 覆盖规则摘要展开及最低风险保存；运行时审批内容见 C。 |
| TOOLS | `ToolApprovalDialog` 搜索/筛选、单条与批量授权撤销、风险策略 | [3.5](evidence/miuix-audit/routes-3.png) | 展开单项核对风险互斥和禁用态（A）。`ToolApprovalManagementTest` 验证写入失败保留原规则；单条和批量撤销的确认策略未改，不对实际授权执行撤销。 |
| APPEARANCE | `AppearanceSettingsScreen`、主题预览、尺寸/色板编辑和手势设置 | [4.1](evidence/miuix-audit/routes-4.png) | 六种外观选中状态见图 4，尺寸、返回和搜索见图 7，预览与手势展开见 A。`DisplaySizeTest` 验证跨壳、色板预览/取消和大字尺寸；`OfficialThemesUiTest`、`PluginThemeUiTest` 覆盖三种主题包、失效与回退（E）。 |
| LANGUAGE | 语言设置入口、`AppLanguageSetting`、插件语言包选择 | [4.2](evidence/miuix-audit/routes-4.png) | 核对语言目录单一选中。`SystemSettingsPolishTest` 验证跟随系统中/英/繁体、大字和不支持语言回退；`LocalePackSettingTest` 覆盖插件语言包。 |
| BACKGROUND | `DevicePermissionsScreen` 后台分区及 `BackgroundDiagnostics` | [4.3](evidence/miuix-audit/routes-4.png) | diagnostics 打开设备权限的后台分区，与 BACKGROUND 分支共享 DevicePermissionsScreen；未把它当成另一个生产入口。`SystemSettingsPolishTest` 验证帮助折叠/展开和失败手动路径。 |
| FLOATING_PROGRESS | `FloatingProgressSettings`、权限/预览、快捷工作流和编辑弹窗 | [4.4](evidence/miuix-audit/routes-4.png) | 工作流菜单→编辑→Back 放弃（A）；悬浮球→启动工作流未选项时保存禁用（F）。`QuickModelSettingsTest` 验证选中、取消、显式保存、停靠复位。编辑只保留 ID 和表单，非整份对象。 |
| VOICE | `VoiceSettings`、识别/合成、试听/校对、录音存储与移除确认 | [4.5](evidence/miuix-audit/routes-4.png) | 朗读→Gemini→搜索 Puck→选择→取消，重开仍用系统服务（F）。`VoiceDirectoryTest` 验证音色选择、独立试听、草稿、试录退出及新版账号目录分类与搜索（J）；`VoiceSettingsTest` 验证校对取消与密钥处理（D）。 |
| BACKUP | `BackupSettingsScreen`、选择导出范围、系统文件夹选择、预览/恢复确认与自动备份 | [5.1](evidence/miuix-audit/routes-5.png) | `BackupSettingsUiTest` 验证空选择禁用、短窗口长预览、恢复前确认、忙碌/错误和自动备份。未导入真实备份或写入外部目录。 |
| ABOUT | `AboutThetaScreen`、构建信息复制及 `HostUpdateCard` 更新状态 | [5.2](evidence/miuix-audit/routes-5.png) | 逐列核对构建信息（图 5），后续包复核见 F。`SettingsIntegrationScreenTest` 验证只复制构建信息；未安装更新。 |
| WORKSPACE | `WorkspaceScreen`、文件/目录、搜索、导入/导出与文件预览 | [5.3](evidence/miuix-audit/routes-5.png) | 新建目录、变更 Sheet 及取消系统文件选择返回见 A。`DailyToolsScreenTest` 验证搜索、预览返回、创建、只读差异；不从文件选择器调起推断导入成功。 |
| TERMINAL | `TerminalScreen`、PTY、Shell/Linux 会话、共享目录选择/编辑/删除 | [5.4](evidence/miuix-audit/routes-5.png) | 共享目录 Sheet 见 F。`DailyToolsScreenTest` 验证目录增改删、搜索后开关与选择独立、会话输入、暂停及重跑确认（D）；使用测试终端，不代表真实 Linux。 |
| GALLERY | `GeneratedImageGalleryScreen`、网格/空错态、全屏预览、翻页/分享/删除 | [5.5](evidence/miuix-audit/routes-5.png) | 空态与模型回链见图 5；`GeneratedImageGalleryUiTest` 验证全屏预览、缩放/分页、分享、损坏文件及筛选后确认删除（C）。全屏独立 Dialog 保留 Canvas，不套设置 Sheet。 |
| IMAGE_GENERATION | `ImageGenerationSettingsScreen`、模型能力/宽高比/分辨率与 Provider 回链 | [6.1](evidence/miuix-audit/routes-6.png) | `ImageGenerationSettingsTest` 验证两种空目录回链、能力约束、宽高比、分辨率和修改默认项，未执行在线生成。 |
| CHARACTERS | `IdentitiesScreen` 角色模式、角色库/详情/记忆/编辑/故事与导入导出 | [6.2](evidence/miuix-audit/routes-6.png) | `CharacterLibraryTest` 验证创建/删除、大字、编辑冲突、记忆清除确认、剧情和世界预览、导入图导出（C）。与人格入口共享实现，图 1、6 分别核对初始 Tab。 |
| SUBAGENTS | `SubagentSettingsScreen`、模型 picker 与 `ForkReviewCard` 审阅弹层 | [6.3](evidence/miuix-audit/routes-6.png) | `SubagentSettingsTest` 验证不可用模型修复、模型和推理选择（C）；`ForkReviewCardTest` 验证筛选、取消不授权、请求切换不复用上次选择。 |
| CHAT_TITLES | `ChatTitleSettingsScreen`、模型/推理、长度和生成策略 | [6.4](evidence/miuix-audit/routes-6.png) | `ChatTitleSettingsTest` 验证窄屏长标签和生成策略独立保存/关闭，模型选择见 C。 |
| SKILLS | `SkillsSettingsScreen`、加载/失败/空态、刷新和插件回链 | [6.5](evidence/miuix-audit/routes-6.png) | `SettingsIntegrationScreenTest` 验证两种风格下空态与加载失败不同，`PluginOverhaulUiTest` 验证脚本工作台、诊断及市场入口；未改加载错误策略。 |

## 共性问题与修复

| 触发场景 | 源码定位与改法 | 验证 |
| --- | --- | --- |
| 设置项内外两层都可操作，朗读时可能出现重复动作；部分目录的单选项没有分组 | `MiuixSettingsCards.kt` 使用 Preference 行，`SettingsCards.kt` 提供组；`VoiceDirectory.kt`、`BallOptionsSheet.kt`、`SharedFolderSheet.kt` 为单选列表补组，不合并旁边的试听、启用和编辑按钮 | `SettingsDualShellTest`、`VoiceDirectoryTest`、`DailyToolsScreenTest`、`QuickModelSettingsTest` 检查组、选择语义、禁用或回调 |
| 外观页切换风格时，加入/移除 Glass 宿主会重建导航子树 | `ThetaTheme.kt` 用 `movableContentOf` 移动同一份页面内容；保留双风格各自宿主与主题，首帧使用已提交偏好 | `DisplaySizeTest.switchingShellKeepsTheSettingsStackAndSearch`、`ThemePreferenceStateTest` 与图 7 |
| 高反差正文透过模态层；Glass 默认内容边距归零后，部分 Sheet 贴边 | `HyperComponents.kt` 保留 GlassDialog / GlassBottomSheet，改用不透明主题表面，不采样页面或遮罩；`ThetaGlass.kt` 移除不用的全场景录制，保留栏位独立采样和弹层宿主。公共 Sheet 取 pageInset，`TaskArchiveSheet.kt` 显式 16 dp；不重复加窗口安全区 | `LiquidGlassAndTypographyTest` 用高反差底图实测明暗两种 Dialog/Sheet 像素；`SettingsDualShellTest` 断言 360 dp 宽下左右各 16 dp、返回与卸载 |
| 价格弹层重建丢编辑内容，详情标记与业务对象混存 | `UsageSettingsScreen.kt`、`ModelPriceEditSheet.kt` 保存标识和小型表单状态，参考项按 ID 回查；`McpScreen.kt`、`RemoteControlSettingsScreen.kt` 只恢复记录页；`FloatingProgressSettings.kt` 按工作流 ID 查回对象 | 双风格价格草稿有重建断言；历史页和工作流验证入口及返回，未据此宣称所有编辑器都支持进程恢复 |
| 同窗口 Glass 层只有 Dialog 语义，没有独立 Android 窗口；对独立窗口反过来截宿主根又会得到空图 | `ModalCapture.kt` 先断言 Dialog 可见；单根时截 Compose 宿主，多根时截独立 Dialog。保留各测试原来的交互断言 | 重新导出并检查此前空白的 8 张图片，见 G。此问题只影响测试取图，不是应用弹层空白 |
| 横屏、窄屏大字、返回手势和 SDK 容器 | 复用设置页滚动/折叠标题与内容宽度限制；按当前页面委托 Back，模态层独立消费。主题包经宿主 tokens 映射 | `TabletSettingsLayoutTest`、`SettingsBackSurfaceTest`、`HostThetaUiKitTest`、`PluginThemeUiTest`；不是折叠屏实机测试 |

## 验证与边界

- Windows 通过 ASCII 工作路径与临时目录运行 Gradle Wrapper，`:app:assembleDebug`、`:app:verifyUiResources` 通过。集成 #615、#614、#616 后（`c13264bd`）定向 `:app:testDebugUnitTest` 的 JUnit XML：109 个类，947 项，943 通过、4 跳过、0 失败、0 错误。包含上表的测试类；不是所有模块的全量 CI。
- 此次导出 402 张 PNG，逐张检查 RGB 极值，未发现纯色图；该检查只排查空白输出，不代替视觉验收。逐项复看修复前空白的 8 张：上下文、待发、来源、任务时间线、多智能体工作台的任务/草稿/空态/禁用态。
- 跳过的是 `grantedChineseDarkLargeTextPersistsOptInAndOptOut`、`realShortcutShellKeepsDirectoryBetweenLines`、`isolatedLinuxProcessesReadAndWriteThroughTwoAliases`、`removeDeletesReadOnlyDirectoriesContainingFiles`，不计通过。
- 可复跑示例：在仓库根创建空输出目录，将 `THETA_UI_EVIDENCE` 指向其绝对路径，再执行 `./gradlew :app:testDebugUnitTest --tests '*DailyToolsScreenTest' --tests '*QuickModelSettingsTest' --tests '*VoiceDirectoryTest' --tests '*SharedChatImageUiTest' --tests '*UsageSettingsUiTest' --tests '*DisplaySizeTest' --tests '*LiquidGlassAndTypographyTest' --tests '*SettingsDualShellTest' --rerun-tasks`。其它分组可分别设置 `THETA_{SYSTEM_UI,PLUGIN_UI,MARKET_UI,WEB_UI,HYPER,NOTIFICATION_UI,ACCESSIBILITY_UI}_EVIDENCE`。不要将真实消息、凭据或用户文件用作截图夹具。
- 一次 AVD 与本地构建并行时启动无响应；单独冷启动后重新采集，异常窗口和未命中入口的截图不计。旧版 Windows native 崩溃记录也不计为运行通过。
- 未操作物理手机。未在模拟器对每个详情做六态笛卡尔积、系统深色自动切换、所有输入法/旋转/进程死亡或外部服务端到端测试。第三方插件自身界面、系统选择器和外部浏览器不属 Theta 实现。保留既有业务确认策略，未用真实数据执行不可逆操作。

## 首轮截图存档（#612，b143e904）

以下是首轮基线，不代替本轮对照图或回归结果。

### 模拟器截图

设备为 Pixel 8 API 36 AVD（`emulator-5554`，1080×2400）。导航通过 `android-lab/phone.py` 坐标操作；需要读元素边界时仅在模拟器使用 `uiautomator dump`，最终证据使用 `phone.py shot --out`（`shot --grid` 只辅助取坐标）。截图用于视觉对照，不表示截图中的所有控件都完成了交互验收。

| 页面/状态 | 证据文件 | 观察结果 |
| --- | --- | --- |
| CHAT / Miuix / 浅色 | [`evidence/chat-miuix-light.png`](evidence/chat-miuix-light.png) | 空聊天根页、状态栏和底部输入框可见；该模拟器没有配置 Provider。 |
| HOME / Miuix / 浅色 | [`evidence/settings-home-miuix-light.png`](evidence/settings-home-miuix-light.png) | 设置搜索、分组标题、导航行和摘要对齐。 |
| APPEARANCE / Miuix / 跟随系统（浅） | [`evidence/appearance-miuix-system-light.png`](evidence/appearance-miuix-system-light.png) | Miuix 选择态、Follow system、色板和设置行使用同一语义色。 |
| APPEARANCE / Miuix / 深色 | [`evidence/appearance-miuix-dark.png`](evidence/appearance-miuix-dark.png) | 深色卡片、文字、选择态和开关对比可读。 |
| APPEARANCE / Material 3 / 浅色 | [`evidence/appearance-material3-light.png`](evidence/appearance-material3-light.png) | M3 单选行和色彩选择态可读，Miuix 选项无残留高亮。 |
| APPEARANCE / Material 3 / 深色 | [`evidence/appearance-material3-dark.png`](evidence/appearance-material3-dark.png) | 深色 M3 文字、卡片和选择态可读。 |
| APPEARANCE / Miuix / 强制浅色 | [`evidence/appearance-miuix-forced-light.png`](evidence/appearance-miuix-forced-light.png) | 强制浅色选择态与系统跟随状态分别确认。 |
| APPEARANCE / Material 3 / 跟随系统（浅） | [`evidence/appearance-material3-system-light.png`](evidence/appearance-material3-system-light.png) | Material 3 在系统浅色下的选择行、色板和控件实际渲染。 |

### 逐路由运行证据

以下 30 张截图是在同一台 Pixel 8 API 36 AVD、Miuix/跟随系统（浅色）下，通过设置搜索或该目的地的真实入口逐页打开。它们证明根表面进入并渲染；详情/弹层状态和四/六种主题组合不由这些截图外推。`PERSONAS` 经聊天模型 Sheet 的 Assistant personas 动作打开；`TOOLS` 经 Tool permissions 的 Manage grants and tool rules 动作打开；`BACKGROUND` 用后台/电池关键词打开设备权限页的后台分区。

| 目的地 | 运行截图 |
| --- | --- |
| CHAT | [`chat-miuix-light.png`](evidence/chat-miuix-light.png) |
| HOME | [`settings-home-miuix-light.png`](evidence/settings-home-miuix-light.png) |
| PROVIDERS | [`page-providers-miuix-light.png`](evidence/page-providers-miuix-light.png) |
| USAGE | [`page-usage-miuix-light.png`](evidence/page-usage-miuix-light.png) |
| PERSONAS | [`page-personas-miuix-light.png`](evidence/page-personas-miuix-light.png) |
| MEMORY | [`page-memory-miuix-light.png`](evidence/page-memory-miuix-light.png) |
| AUTOMATION | [`page-automation-miuix-light.png`](evidence/page-automation-miuix-light.png) |
| MCP | [`page-mcp-miuix-light.png`](evidence/page-mcp-miuix-light.png) |
| PLUGINS | [`page-plugins-miuix-light.png`](evidence/page-plugins-miuix-light.png) |
| WEB_SEARCH | [`page-web-search-miuix-light.png`](evidence/page-web-search-miuix-light.png) |
| DEVICE_PERMISSIONS | [`page-device-permissions-miuix-light.png`](evidence/page-device-permissions-miuix-light.png) |
| HOST_CAPABILITIES | [`page-host-capabilities-miuix-light.png`](evidence/page-host-capabilities-miuix-light.png) |
| REMOTE_CONTROL | [`page-remote-control-miuix-light.png`](evidence/page-remote-control-miuix-light.png) |
| SAFETY | [`page-safety-miuix-light.png`](evidence/page-safety-miuix-light.png) |
| TOOLS | [`page-tools-miuix-light.png`](evidence/page-tools-miuix-light.png) |
| APPEARANCE | [`page-appearance-miuix-light.png`](evidence/page-appearance-miuix-light.png) |
| LANGUAGE | [`page-language-miuix-light.png`](evidence/page-language-miuix-light.png) |
| BACKGROUND | [`page-background-miuix-light.png`](evidence/page-background-miuix-light.png) |
| FLOATING_PROGRESS | [`page-floating-progress-miuix-light.png`](evidence/page-floating-progress-miuix-light.png) |
| VOICE | [`page-voice-miuix-light.png`](evidence/page-voice-miuix-light.png) |
| BACKUP | [`page-backup-miuix-light.png`](evidence/page-backup-miuix-light.png) |
| ABOUT | [`page-about-miuix-light.png`](evidence/page-about-miuix-light.png) |
| WORKSPACE | [`page-workspace-miuix-light.png`](evidence/page-workspace-miuix-light.png) |
| TERMINAL | [`page-terminal-miuix-light.png`](evidence/page-terminal-miuix-light.png) |
| GALLERY | [`page-gallery-miuix-light.png`](evidence/page-gallery-miuix-light.png) |
| IMAGE_GENERATION | [`page-image-generation-miuix-light.png`](evidence/page-image-generation-miuix-light.png) |
| CHARACTERS | [`page-characters-miuix-light.png`](evidence/page-characters-miuix-light.png) |
| SUBAGENTS | [`page-subagents-miuix-light.png`](evidence/page-subagents-miuix-light.png) |
| CHAT_TITLES | [`page-chat-titles-miuix-light.png`](evidence/page-chat-titles-miuix-light.png) |
| SKILLS | [`page-skills-miuix-light.png`](evidence/page-skills-miuix-light.png) |

额外详情/弹层取样：聊天模型 Sheet [`chat-model-sheet-miuix-light.png`](evidence/chat-model-sheet-miuix-light.png) 展示角色和 Assistant personas 快捷入口；Provider 添加/模型源选择页 [`provider-editor-miuix-light.png`](evidence/provider-editor-miuix-light.png)；主题 Accent/night background 编辑弹层 [`appearance-palette-editor-miuix-system-light.png`](evidence/appearance-palette-editor-miuix-system-light.png)。`PERSONAS`、`TOOLS` 已从模型 Sheet/Tool permissions 的实际入口继续进入并截图。
