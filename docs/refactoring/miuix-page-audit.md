# Theta Miuix 页面审计

## 目标

以 `compose-miuix-ui/miuix-skills` 的 `skills/miuix/SKILL.md` 为主准则，对 Theta 的全部自有页面逐页检查并重构。覆盖 Miuix/Hyper 与 Material 3 两种 UI 风格，以及系统、浅色、深色配色；不改变业务数据、导航、保存状态或产品行为。

核对主题 Provider 与语义颜色、组件选择、卡片/分组、滚动与 Insets、弹层/返回、状态与无障碍。优先使用项目已有的 `SettingsPage`、主题 token 和 UI primitive；skill 中 OS3/OS4 建议仅在对应行为适用时采用，不把 OS4 Glass 机械套到 Theta。

## Skill 依据与证据口径

- 主准则为 [`compose-miuix-ui/miuix-skills` 的 Miuix Skill](https://github.com/compose-miuix-ui/miuix-skills/blob/main/skills/miuix/SKILL.md)，重点对照 `references/preferences.md`、`overlays.md`、`verify.md`。Skill 示例目标版本为 `0.9.5-rc08`。
- `源码核对` 表示已跟读导航入口、页面状态、组件和弹层实现；`运行核对` 表示该页面根表面已在模拟器观察，不能据此推断其所有详情、弹层、IME 或重建路径都通过。
- Compose/Robolectric 测试、Android 仪器测试、模拟器截图分别记录；编译通过不等于页面视觉验收。

## 完成标准

- 每个应用根页、设置目的地和列出的内部详情状态都完成源码检查并记录问题与处理结果。
- Hyper 和 Material 3 两种风格在系统/浅色/深色下使用一致的语义角色；组件形态可以不同，但没有未解释的主题绕行或低对比硬编码色。
- 长列表、表单、弹层和详情页核对 Insets、标题/滚动、键盘可达性、Back/取消路径和状态保留。
- 对可运行路径做交互/语义测试；能用模拟器时补实际页面截图核对。静态检查、单测、模拟器和真机证据分开记录，不以编译通过冒充视觉验收。
- 最后运行相关测试和构建，并逐项关闭本表。

## 路由清单

`SettingsDestination` 的 30 个状态均按 dispatcher、实际入口和页面/弹层实现做了源码核对；模拟器已逐页打开并留存 30 个路由根表面截图，另留存聊天模型/Persona 入口弹层。路由表中的运行勾选只表示该根表面已在模拟器实际渲染，不表示其全部详情、对话框、IME、Back、重建和主题组合均完成设备验收；这些边界分别列在“跨页表面”和“保留的问题与验收边界”。

| 状态 | 实际入口与关键实现 | 源码核对 | 运行核对 | 发现 / 处理 |
| --- | --- | --- | --- | --- |
| CHAT | `ChatScreen`、`ChatRoute`、`DefaultChatSurface`、会话抽屉、模型/Persona 选择器、消息与工具详情 | [x] | [x] | 复用 Miuix/MD3 Chat 壳；`ChatChoiceDirectory` 的单选列表补了父级 `selectableGroup`。已运行观察空聊天根页、模型 Sheet 并从 Assistant personas 入口进入 Persona 页；输入焦点、会话抽屉、消息/工具详情、IME 和滚动位置仍待逐项验收。 |
| HOME | `SettingsHome`、索引分组/搜索、快捷路由与动态插件设置项 | [x] | [x] | 30 项 dispatcher 路由可达性已核对；设置搜索实际打开所有可索引目的地，另按真实入口打开 `PERSONAS`、`TOOLS` 和后台分区。动态插件设置页取决于已安装插件，本模拟器没有测试插件。 |
| PROVIDERS | `ProviderConnectionsScreen`、服务商表单、`ProviderModelSheet`、模型编辑/目录/删除和替换确认 | [x] | [x] | 统一 Preference 行和双主题 Sheet；模型 Picker 使用单选组语义。编辑草稿跨 Activity 重建未保证，未改业务保存策略。 |
| USAGE | `UsageSettingsScreen`、时间范围/账本/趋势、价格编辑与清空确认 | [x] | [x] | 图表有选择状态和描述；价格编辑草稿用临时状态，重建后保留尚未验证。 |
| PERSONAS | `IdentitiesScreen` 人格模式、默认提示词及相关 Persona 选择器 | [x] | [x] | 默认提示词有 dirty 状态，但退出页没有按 dirty 单独拦截；保存忙碌与返回的边界待实测。 |
| MEMORY | `MemoryScreen`、详情/编辑/预览、简报、研究笔记和学习提案 | [x] | [x] | 覆盖编辑、空态及多个确认弹层；部分简报草稿用普通 Compose 状态，进程重建恢复未验。 |
| AUTOMATION | `AutomationScreen`、任务详情/编辑、笔记本、归档、工具与日期/时间选择 | [x] | [x] | 使用共用 Theme/Sheet/Dialog；任务编辑、IME、取消和保存后状态未实机核对。 |
| MCP | `McpScreen`、连接详情/认证编辑、预设与调用记录 | [x] | [x] | 认证方式选项补父级单选语义；敏感 token 输入和取消/返回路径未设备核对。 |
| PLUGINS | `PluginsScreen`、发现/市场、详情、安装、脚本编辑/测试与插件数据页 | [x] | [x] | Theta 容器分风格；动态插件内容和外部会话不纳入自有页面，但容器主题、标题和返回仍待实测。 |
| WEB_SEARCH | `WebSearchSettingsScreen`、自定义 Profile 编辑、响应映射/测试、密钥和恢复确认 | [x] | [x] | Reader 格式补父级单选语义；离开编辑页的草稿策略未改，键盘/取消行为待验证。 |
| DEVICE_PERMISSIONS | `DevicePermissionsScreen` 全部分区、状态总览、跳系统设置与分区目录弹层 | [x] | [x] | 分区选择补 `selectableGroup`，选择状态可保存；系统设置往返刷新和各分区 Insets 未验。 |
| HOST_CAPABILITIES | `HostCapabilitiesScreen` MODE/INSTALL/TOOLS/FILES/BROWSER 面板及安装/移除确认 | [x] | [x] | Linux 运行模式、发行版选择补单选组语义；多个普通 `remember` 表单跨 Activity 重建会丢草稿的风险已记录。 |
| REMOTE_CONTROL | `RemoteControlSettingsScreen`、端口/令牌/口令、设置保存与调用记录子页 | [x] | [x] | 编辑依显式保存；未保存状态离页语义保持原样，IME/Back 未运行验证。 |
| SAFETY | `ChatApprovalDialog` 设置入口、授权状态/规则摘要与跳转到工具规则 | [x] | [x] | 规则页与安全设置使用共享主题及确认样式；保存错误和系统 Back 设备路径待验。 |
| TOOLS | `ToolApprovalDialog` 搜索/筛选、单条与批量授权撤销、风险策略 | [x] | [x] | 风险单选组补语义；单条撤销与批量撤销当前确认策略不同，保留现有业务交互并记作待评估。 |
| APPEARANCE | `AppearanceSettingsScreen`、主题预览、尺寸/色板编辑和手势设置 | [x] | [x] | 统一跟随 Theme tokens；模拟器已核对 Miuix/M3 × system/light/dark 六种状态；色板编辑弹层已运行取样，主题预览、尺寸弹层和手势详情仍待逐项验收。 |
| LANGUAGE | 语言设置入口、`AppLanguageSetting`、插件语言包选择 | [x] | [x] | 选项用共同单选行；插件包读取错误会退化为空列表，界面没有失败重试，未改语言数据行为。 |
| BACKGROUND | `DevicePermissionsScreen` 后台分区及 `BackgroundDiagnostics` | [x] | [x] | 后台权限的实际入口是设备权限内部分区；`BACKGROUND` 另有 dispatcher 分支但未找到生产调用点。 |
| FLOATING_PROGRESS | `FloatingProgressSettings`、权限/预览、快捷工作流和编辑弹窗 | [x] | [x] | 工作流编辑草稿不是 saveable；删除当前无额外确认，保留既有行为。权限跳转和浮层叠层未实测。 |
| VOICE | `VoiceSettings`、识别/合成、试听/校对、录音存储与移除确认 | [x] | [x] | 共用设置壳和弹层；服务编辑显式保存/取消，系统 Back 的未保存草稿处理待设备验证。 |
| BACKUP | `BackupSettingsScreen`、选择导出范围、系统文件夹选择、预览/恢复确认与自动备份 | [x] | [x] | 导入确认、忙碌态和错误态均已静态检查；SAF 往返、长预览和窗口尺寸待运行核对。 |
| ABOUT | `AboutThetaScreen`、构建信息复制及 `HostUpdateCard` 更新状态 | [x] | [x] | 加载/失败/版本状态与共享主题已核对；复制和外链待实机验证。 |
| WORKSPACE | `WorkspaceScreen`、文件/目录、搜索、导入/导出与文件预览 | [x] | [x] | 路径状态及文件弹层代码已检查；文件选择器回跳、键盘、取消/Back 未运行验收。 |
| TERMINAL | `TerminalScreen`、PTY、Shell/Linux 会话、共享目录选择/编辑/删除 | [x] | [x] | 终端和设置状态分离；IME、焦点、命令输入和系统返回需要模拟器核验。 |
| GALLERY | `GeneratedImageGalleryScreen`、网格/空错态、全屏预览、翻页/分享/删除 | [x] | [x] | 全屏预览显式使用 Theta Canvas；系统栏对比和返回手势未实机查看。 |
| IMAGE_GENERATION | `ImageGenerationSettingsScreen`、模型能力/宽高比/分辨率与 Provider 回链 | [x] | [x] | 模型选项补父级单选组语义，旧绑定仍有可取消入口；目录读取失败缺少页内重试，保留当前行为。 |
| CHARACTERS | `IdentitiesScreen` 角色模式、角色库/详情/记忆/编辑/故事与导入导出 | [x] | [x] | Persona/角色入口和共享壳已核对；角色编辑有未保存确认，真实 Back 与弹层焦点待验。 |
| SUBAGENTS | `SubagentSettingsScreen`、模型 picker 与 `ForkReviewCard` 审阅弹层 | [x] | [x] | 审阅选择状态不是 saveable；模型和审阅弹窗的恢复/键盘未实测。 |
| CHAT_TITLES | `ChatTitleSettingsScreen`、模型/推理、长度和生成策略 | [x] | [x] | 忙碌时禁用返回、保存失败有反馈；异步模型选择只做源码检查。 |
| SKILLS | `SkillsSettingsScreen`、加载/失败/空态、刷新和插件回链 | [x] | [x] | 错误只显示通用提示，具体失败来源未呈现；刷新路径未实测。 |

## 已完成的共性源码调整

- 所有同一套 Miuix 依赖均为 `0.9.5-rc08`，与当前 `compose-miuix-ui/miuix-skills` 示例一致；上游当前发行版也是该版本，因此本轮不引入更高版本的 API 差异。
- Hyper 设置导航行、开关和单选行复用 Miuix Preference；保持 Material 3 外观分支。对 Miuix Preference 包装语义做了单一可访问选择/开关节点，回归测试校验角色、选中状态与点击更新。
- 多处单选组补了父级 `selectableGroup`，包括主题/语言、设备分区、模型 Picker、MCP 认证、Web 阅读格式、Persona/角色与 Chat/Automation 选择目录；两种 UI 风格都有语义/独占选择测试。
- Hyper Dialog 和 Sheet 使用当前版本 Glass 组件，取消/确认按钮沿用 Glass 角色色；Sheet Insets 交由 Glass 默认窗口处理，避免与 Activity 层重复计算。测试宿主同步使用 `ThetaGlassRootHost`。
- 主题首帧同步读取已保存偏好，并在应用根更新系统任务卡片颜色；不改导航栈或用户配置格式。

## 保留的问题与验收边界

- 为避免把外观重构扩成业务行为变更，未保存表单的退出语义、语言包/目录加载错误的提示策略、工作流/单项授权删除是否需要确认，以及各业务状态的重建恢复没有在本次强行改写；具体源码问题已记入对应路由行。
- `BACKGROUND`、`REMOTE_CONTROL`、`VOICE`、`PERSONAS`、`HOST_CAPABILITIES`、`FLOATING_PROGRESS`、`USAGE`、`SUBAGENTS` 等页面存在使用普通 Compose `remember` 保存未提交草稿/弹层状态的实现；Activity 重建时的保留尚未验证，不可宣称满足完整草稿恢复。
- 30 条路由根表面已在模拟器逐页打开并截图（见“逐路由运行证据”）；详情/弹层只完成源码核对和已有 UI 测试索引，尚未逐项设备交互、IME、旋转重建及完整 Back 验收，不能把根页截图当作这些状态的运行通过。
- Windows Robolectric Native Graphics 会在 `RenderNodeNatives.nCreate` 或 ICU/SQLite native 初始化崩溃；相关失败不计为页面通过证据，完整 `testDebugUnitTest` 需由受支持的 CI 环境确认。

## 跨页表面

| 表面 | 源码核对 | 运行核对 | 记录 |
| --- | --- | --- | --- |
| `PluginsScreen` 从设置/聊天进入的导航、列表/市场/详情、导入与安装确认 | [x] | [ ] | 插件容器、详情和市场壳按应用风格分派；动态插件 View 的返回和真实安装未运行。 |
| 插件动态 Host 页面、数据页和外部会话 | [x] | [ ] | 核对 Theta 容器、标题、主题/返回桥接；插件自己的任意 UI 不计作 Theta 源码页面。 |
| Chat 会话抽屉、消息/工具详情、搜索/模型/Persona 选择器、确认弹窗与底部表单 | [x] | [ ] | 选择目录补单选组语义；实际输入焦点、IME、Back 和筛选后焦点待运行。 |
| 设置、Provider、Automation、Memory、MCP、Terminal、Gallery、Plugins 的 Dialog/Sheet/Dropdown/Menu 与状态面 | [x] | [ ] | 使用统一主题包装器；代码内存在普通 `remember` 草稿和条件式弹层卸载路径，退出动画/重建保留未实机确认。 |
| 切换主题后列表位置、选中项、编辑草稿；取消/系统 Back/键盘 | [x] | [ ] | 偏好首帧同步和共享语义已测；全页面状态保留、所有取消入口与 IME 尚无逐页运行证据。 |

## 运行证据与范围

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

### 页面测试索引

以下为仓库已有的屏幕/路线相关测试文件，供 PR 的完整 `testDebugUnitTest` 对照执行；测试文件存在不等于该页面在本机已逐项实机验收。

| 路由 | 相关测试 |
| --- | --- |
| CHAT | `ChatDualShellTest`、`ChatSessionDrawerTest`、`ChatScreenStateTest` |
| HOME | `SettingsIntegrationScreenTest`、`SettingsIndexTest`、`SettingsNavigationTest` |
| PROVIDERS | `ProviderSettingsFormTest`、`ProviderSettingsEditorTest`、`ChatDualShellTest` |
| USAGE | `UsageSettingsUiTest` |
| PERSONAS | `PersonaSettingsTest`、`SettingsIntegrationScreenTest` |
| MEMORY | `MemoryScreenTest`、`ResearchNoteUiTest`、`LearningProposalsUiTest` |
| AUTOMATION | `AutomationEditorTest`、`AutomationNavigationTest`、`TaskCenterTest` |
| MCP | `McpCallsScreenTest`、`McpIntegrationTest` |
| PLUGINS | `PluginsScreenTest`、`PluginOverhaulUiTest` |
| WEB_SEARCH | `ReaderFormatEditorTest`、`SettingsIntegrationScreenTest` |
| DEVICE_PERMISSIONS | `DevicePermissionsTest`、`SettingsIntegrationScreenTest` |
| HOST_CAPABILITIES / TERMINAL / WORKSPACE | `TerminalAndLinuxEnvTest`、`LinuxEnvironmentFeaturesTest`、`DailyToolsScreenTest` |
| REMOTE_CONTROL | `RemoteControlSettingsUiTest` |
| SAFETY / TOOLS | `ChatApprovalModesAppTest`、`ToolApprovalManagementTest`、`SettingsIntegrationScreenTest` |
| APPEARANCE | `DisplaySizeTest`、`OfficialThemesUiTest`、`PluginThemeUiTest`、`ThemePreferenceStateTest` |
| LANGUAGE / BACKGROUND / FLOATING_PROGRESS | `LocalePackSettingTest`、`SystemSettingsPolishTest`、`FloatingProgressViewTest` |
| VOICE | `VoiceSettingsTest` |
| BACKUP / ABOUT | `BackupSettingsUiTest`、`SettingsIntegrationScreenTest` |
| GALLERY | `GeneratedImageGalleryUiTest` |
| IMAGE_GENERATION | `ImageGenerationSettingsTest` |
| CHARACTERS | `CharacterLibraryTest`、`CharacterMemoryToolsTest` |
| SUBAGENTS | `SubagentSettingsTest`、`ForkReviewCardTest` |
| CHAT_TITLES | `ChatTitleSettingsTest` |
| SKILLS | `SettingsIntegrationScreenTest` |

## 自动化验证记录

- 通过：在 `style/miuix-page-audit` (`b143e904`) 上重新执行 `:app:assembleDebug`；安装该 APK 后，About 页构建信息显示 `b143e904`，逐路由截图均在该构建下重新采集。
- 通过：`assembleRelease`、`:app:assembleDebugAndroidTest`、`lintDebug`、`:agent-core:test`、`:samples:storage-fixture:verifyStorageFixtureSources`、`:app:verifyUiResources`（此前本轮记录）。
- 通过：本机复跑 `SettingsDualShellTest`、`ThemePreferenceStateTest`、`UiConsistencyGuardTest`；既有记录还包括 `SettingsNavigationTest`、`LiquidGlassAndTypographyTest`。覆盖双风格行交互/禁用状态、单选组语义/互斥选择、Chat choice 目录、路由、主题首帧和 Glass 弹层语义。
- 通过：`:app:connectedDebugAndroidTest`，目标为 Pixel 8 API 36 AVD；该 instrumentation suite 不是 30 个 UI 路由的逐页测试。
- 未通过（本机环境）：完整 `:app:testDebugUnitTest` 在 Robolectric native runtime 的 ICU/SQLite 初始化阶段崩溃；本次 `SettingsIntegrationScreenTest` 同样在 Windows `RenderNodeNatives.nCreate` 崩溃，先前 `McpCallsScreenTest` 也有相同 native 崩溃。不是可用的页面失败/通过结论。
- `:app:testDebugUnitTest` 的页面索引测试须在 Linux PR CI 中完整执行并通过，才可将全量测试记为通过。

## 环境记录

- 审查基线：`origin/main`，分支 `style/miuix-page-audit`。
- 页面清单来源：`SettingsNavigation.kt`、`SettingsScreen.kt`、`MainActivity.kt` 及其实际子页入口。
- Miuix 版本：`gradle/libs.versions.toml` 为统一版本引用 `0.9.5-rc08`；`dependencyInsight` 确认 debug `miuix-ui-android:0.9.5-rc08`，Glass 与 Preference 依赖对齐。符合 Skill 示例版本，本次不再升级。
- 设备操作只使用 `android-lab/phone.py`，仅用 `emulator-5554`，未操作 PLK110 真机。仪器测试清理了模拟器应用后，已通过 `phone.py` 重装当前 Debug APK 并回到 Miuix 默认聊天页。
- Windows 路径含非 ASCII 字符；Gradle 通过临时 `subst T:` 盘符别名执行，未改仓库 Gradle 路径设置。
- `dist/` 是已有未跟踪目录，审查期间不得暂存或删除。
