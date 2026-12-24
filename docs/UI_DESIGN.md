# Theta UI 设计规范与插件 UI 扩展架构

> 默认界面基线 v0.4（2026-12-16）。
> 关联文档：[DESIGN.md](DESIGN.md)、[PROTOCOL.md](PROTOCOL.md)、[PLUGIN_API.md](PLUGIN_API.md)、[theta-icon.svg](theta-icon.svg)。

## 1. 设计目标与视觉方向

Theta 默认采用 **Miuix（HyperOS）** 界面，保留用户已选的 Material 3 外观。两种界面共享聊天、分组、模型选择与草稿逻辑。

1. **原生现代质感（零重依赖）**
   - 直接基于仓库已锁定的 `compose-bom = 2026.09.00`（Material 3 + `surfaceContainer*` 分层容器 + `ModalNavigationDrawer` + `ModalBottomSheet` + `MotionScheme.expressive()` 弹簧物理动效），遵循系统「减弱动画」无障碍设置。
   - 图标优先采用轻量 Android Vector Drawable（`res/drawable/ic_*.xml`）或 `material-icons-core`，**禁止引入体积庞大的 `material-icons-extended`**；常规宿主界面与聊天消息渲染不引入 WebView（WebView 仅限 [DESIGN.md](DESIGN.md) 第 2 节定义的宿主内置浏览器基础能力层受控使用）。
2. **品牌识别（取自 [theta-icon.svg](theta-icon.svg)）**
   - 吉祥物「探头团子」：钴蓝 `#315DCE` 底色、白色圆润剪影与双竖椭圆眼、顶部暖金 `#FFC94D` 天线光点。
   - **默认品牌色板 + 可选动态取色**。新安装默认使用 `hyperBrandScheme`，浅色主色为 `#0B57D0`，深色为 `#87BAFF`，明暗跟随系统。已有明确保存的外观、动态取色、明暗模式和插件主题选择不被升级覆盖。可选的 Material 3 品牌色板如下。
     - 主色 `primary`：`#2554C7`（浅色，与现有品牌图标一致）/ `#9BB9FF`（深色）；
     - 品牌点缀 `brandAccent`：`#FFC94D`（仅用于空态插画与极细微状态点缀，绝不作为正文文字色）；
     - 浅色画布：灰白 `#F7F8FA`（底面）、白色输入栏、`#E4ECFF`（用户消息胶囊）；
     - 深色画布：炭灰 `#0E1015`（底面）、`#1E222D`（分层容器与输入栏），避免刺眼纯黑与生硬高对比边框。
   - 内置配色提供八种强调色，夜间底色可选默认、深灰或纯黑。动态配色保留已选的内置强调色，回到内置配色后恢复。保存前可以独立切换深浅预览，取消预览不会改动当前主题。
   - 界面大小为 90% 到 120%，消息字号为 85% 到 150%，两项默认为 100%。消息字号只调节内置提问和回复正文。编辑框、按钮继续使用界面大小与系统字号。
3. **双语与工程红线**
   - 所有宿主可见文案（含按钮标签、图标 `contentDescription`、错误与占位提示）必须成对落入 `app/src/main/res/values/` 与 `values-zh/` 的资源文件；新增文案按功能拆分，并通过 `:app:verifyUiResources`。
   - 业务 Composable **禁止硬编码 `Color(0xFF...)`**，全部颜色、圆角与间距通过 `ThetaThemeTokens` 统一读取。
4. **两套风格，各自只有一种写法**
   - 每个控件只有一个 `Theta*` 原语，风格差异只写在原语里。页面不再直接使用 Material 或 Miuix 控件，也不为外观写 `if (hyper)`。
   - **圆角**只能取 `Corner` 角色，经 `thetaCorner(role)` 或 `thetaShape(role)` 读取，随主题包的 `cornerScale` 缩放。Miuix 使用连续曲率，Material 使用圆弧。

     | 角色 | Miuix | Material | 用途 |
     | --- | --- | --- | --- |
     | `MICRO` | 6 | 4 | 缩略图、分组卡片的内侧接缝 |
     | `TAG` | 8 | 8 | 徽标、可点的行内文字 |
     | `CONTROL` | 12 | 12 | 标签、文字按钮、图标按钮、代码框 |
     | `TILE` | 14 | 16 | 输入框、菜单、图标底板、卡片内的面板 |
     | `CARD` | 16 | 20 | 页面上的分组卡片、整行按钮 |
     | `BUBBLE` | 20 | 20 | 用户消息 |
     | `DOCK` | 24 | 28 | 输入栏、悬浮胶囊、抽屉边缘 |
     | `SHEET` | 28 | 28 | 底部面板、弹窗 |

   - **按压反馈**按控件的形状区分。卡片里的整行按下变色，独立的按钮和磁贴在 Miuix 下按下回缩、在 Material 下显示涟漪。
   - **进入下一级**统一用 `ThetaRowArrow`，**搜索**统一用 `ThetaSearchField`，**菜单项**统一用 `ThetaMenuItem`，**弹窗按钮**与页面按钮是同一组件。
   - `UiConsistencyGuardTest` 会拦下页面里的原生控件和写死的圆角数值。

---

## 2. 面向「插件 UI」的解耦架构与 3 条安全底线

Theta 的内核状态（`agent-core` / `ChatSessionOwner` / `PluginManager`）本就与 UI 解耦，且 dex 插件共享宿主的 Compose 与 Material 3。基础 UI 从第一天起就按**三层解耦契约**落地，为后续从「零代码皮肤包」演进到「整页替换聊天视图」铺路：

```mermaid
flowchart TD
    Kernel["内核状态层 ChatSessionOwner / PluginManager"] --> Snapshot["稳定只读状态流 ChatUiSnapshot + ChatUiActions"]
    ThemeStore["主题层 Material You / Default / themes/*.json"] --> Tokens["ThetaThemeTokens (语义色/圆角/间距/动效)"]
    Snapshot --> HostShell["宿主安全外壳 HostShell (安全模式回退 + 安装/审批护栏)"]
    Tokens --> HostShell
    HostShell -->|"默认或安全模式回退"| DefaultUI["内置聊天界面 (Miuix / Material 3)"]
    HostShell -->|"未来启用整页界面插件时"| PluginSurface["第三方整页插件 ChatSurface (dex)"]
    DefaultUI --> Renderers["可插拔渲染分发链 MessagePartRenderer / ComposerAction"]
    PluginSurface -.->|"可选复用"| Renderers
    HostShell --> SafetyOverlay["宿主安全确认层 (安装签名 / 数据ZIP / 卸载 / 回滚 / 审批护栏)"]
```

### 2.1 三条不可让渡的宿主安全底线

即使未来允许第三方插件深度定制甚至整页替换聊天界面，以下 **3 类宿主安全壳** 始终由宿主固定渲染与兜底，绝不由外部主题包或界面插件接管或隐藏：

1. **冷启动安全模式与崩溃救援回退**：按 [DESIGN.md](DESIGN.md) §7，Compose 组合期异常不可 `try/catch`。一旦第三方 `ChatSurface` 崩溃触发连续崩溃保护，冷启动必须自动回退到宿主内置 `DefaultChatSurface` 并隔离嫌疑插件，保证 App 永不变砖。
2. **插件安装签名确认 / 数据 ZIP 确认 / 卸载 / 回滚弹窗**：固定由宿主 `MainActivity` 顶层安全壳渲染，防止异常 UI 隐藏证书指纹、目标域名或不可逆风险说明。
3. **工具审批与未知副作用核对护栏**：待审批调用（`showApproval(record)`）与未知副作用/恢复卡片（`effect == UNKNOWN` / `recoveryPending` / `ChatRecoveryCard`）必须自动展开且保持高对比度可见；未来数据主题包加载时强制校验最小对比度且**禁止覆写错误/危险警示色**。

### 2.2 内部抽象先行、SDK 延后冻结

- 在 **UI-1** 阶段先在 `app/` 内部建立 `ThetaTheme`、`ThetaThemeTokens`（经 `CompositionLocalProvider` 下发，同时包装标准 `MaterialTheme` 使现有第三方 `SettingsPage` 自动继承）以及只读 `ChatUiSnapshot` + `ChatUiActions`。
- 待基础 UI 经真机日常使用打磨稳定后，再在后续阶段按 [DESIGN.md](DESIGN.md) §8 规则（**公开 API 不用 `data class`、接口方法带默认实现、纯增量向后兼容**）提炼发布为 SDK API Level 2 扩展点。

---

## 3. 核心界面规范

### 3.1 聊天主页（`ChatScreen` — UI-1）

彻底移除当前堆叠在顶部的 6–7 个 `TextButton` 行，转为极简现代 AI 阅读流：

1. **单行极简 `TopAppBar`**
   - **左侧**：汉堡菜单图标按钮（打开左侧会话抽屉；必须提供双语 `contentDescription`，如 `Open navigation menu` / `打开导航菜单`）；
   - **中间**：无描边的模型选择入口，上行显示模型，下行显示当前人设或「默认助手」。保留至少 48dp 点击区域，点击同一底部面板切换模型与人设；未配置时仍可通过面板底部的管理入口连接服务商；
   - **右侧**为新建会话图标按钮。其他会话运行时仍可新建会话，加载期间禁用。
2. **工具执行**
   - 宿主统一使用 `FULL_AUTO`。升级时保留已设置的单工具规则和授权，忽略旧全局模式。聊天、模型选择、设置和定时任务均不显示模式切换或全自动警示条。
3. **现代 AI 阅读流（`LazyColumn`）**
   - **用户消息**：右对齐紧凑圆角胶囊（`userBubbleContainer`），内嵌已发送图片缩略图（支持点击预览与长按复制文本）；
   - **助手回复**：**左对齐无边框全宽排版**，直接复用 `#156` 纯 Compose Markdown 渲染（流式输出按帧合批，无闪烁、可选中复制、围栏代码块横向滚动 + 一键复制）；
     - 同一连续助手回复仅在起始处显示紧凑 Theta 品牌标识，不在工具往返和正文之间重复堆标题。
   - **思考过程（`ContentPart.Reasoning`）**：默认折叠为单行可点击微胶囊（展示思考状态/摘要入口），点击展开弱化字色正文；
   - **工具调用（`ContentPart.ToolCall`）**：
     - 常规态（等待/运行中/已完成/已拒绝/已取消/失败）收敛为无描边轻量状态行（显示工具名称与本地化状态，点击展开参数、进度与结果摘要）；状态含义不依赖彩色圆点，主题的状态容器与前景色统一继承语义 Token；
     - **待审批（`showApproval(record)`）与未知副作用待核对（`effect == UNKNOWN` / `recoveryPending`）自动展开为高对比度 `OutlinedCard`**，清晰展示风险徽标、摘要与全部操作按钮，绝不折叠隐藏。
   - **空会话欢迎页**。未配置时提供连接服务商或选择可用模型的入口。常规高度且模型可用时显示双列快捷提问，开始编辑或添加附件后收起。
   - **完整保留既有状态与恢复能力**：加载进度条、`state.error`、`personaUnavailable` / `personaRecovered`、历史分页（`older` / `latest`）、保留回复日志（`journal` / `olderJournal`）、`ChatRecoveryCard`、`ChatDiagnostics`、`continueSavedStep`（完成已保存步骤）与 `#157` 断链保活提示均完整保留且不丢失功能。
4. **悬浮整合输入栏（兼顾竖屏、横屏与分屏 `#158`）**
   - 已选待发送图片缩略图条紧贴输入框内顶部展示（可单张移除）；
   - 输入框位于上行，下行包含附件、可用的推理强度、语音和发送或停止操作。附件与发送按钮至少 48dp，紧凑窗口优先保留发送和停止操作。
   - 从历史图片预览中点「加入草稿」可继续提问，保留已输入的文字和其他附件。快捷入口自动发送只提交本次文字，普通唤起追加文字。跨会话回调不得修改新会话的输入内容。
   - 输入或附件变更停顿 500 毫秒后，只保存当前会话有变化的草稿。切换会话或离开聊天页时立即补存。主窗口和快捷提问共享草稿，发送回执只清除已提交的内容。系统在写入完成前强制结束进程时，最后一次编辑仍可能丢失。
   - 旋转、横屏与分屏时优先保留消息列表和输入操作，按会话恢复文字、图片和文档。

### 3.2 左侧导航抽屉与半屏快捷切换（UI-1）

1. **左侧 `ModalNavigationDrawer`**
   - **顶部**：Theta 品牌标识与名称 + 会话搜索框（按标题/预览本地过滤） + `+ 新建对话` 强调按钮；
   - **会话列表**优先显示运行中的会话，其他会话按自定义分组、置顶和时间排列。运行中和待处理会话不可删除。
   - **分组**在搜索框下显示当前范围。点击打开纵向分组目录，顶部提供全部与未分组。超过五组可按名称搜索，移动和管理复用同一目录。分组内搜索时可保留关键词一键返回全部。点分组标题可折叠或展开，搜索时临时显示匹配项。
   - **批量整理**可长按会话或从会话菜单进入多选，支持移动到已有分组、新建分组并移入、移回未分组。整批修改在一个数据库事务中完成，不改变消息历史或置顶状态。
   - **快捷入口**。在全部会话且未搜索时显示模型、定时、工作区与记忆。底部固定设置、插件和分组管理入口。
2. **底部 `ModalBottomSheet`（模型与人设切换）**
   - **顶部**显示当前会话模型标题和人设管理入口。少量人设自动换行，超过五个可打开纵向搜索列表。选定人设后仍可继续选择模型。
   - **中部**：按 `#159` v3 服务商分组的已启用对话模型列表，严格保持 `#159` 串行持久化落盘锁与失败可重试双语提示；
   - **底部**保留服务商管理入口。已选模型不可用时保留草稿，让用户重新选择后再发送。

### 3.3 全屏设置中心（`SettingsScreen` — UI-2）

设置中心采用分组圆角卡片和独立全屏二级页，跟随全局界面风格，支持系统返回键与大字、横屏下的纵向滚动。

| 一级分组 | 设置项 | 对应二级全屏页 / 能力来源 |
| --- | --- | --- |
| **模型与智能体** | 模型服务商与槽位绑定 | 迁入 `ProviderScreen` 全屏页（`#159` + `#154` + `#155`） |
| | 人设与技能 | 迁入人设与技能配置全屏页（`#134`） |
| | MCP 工具源 | 迁入 Streamable HTTP MCP 管理全屏页（`#136`） |
| **安全与权限** | 工具权限 | 管理单工具询问与拒绝、风险调整、Root 长期授权及撤销 |
| **界面与自定义** | 外观与主题 | 深浅色模式（跟随系统 / 浅色 / 深色）、动态取色开关（Material You / Theta 品牌默认色），并持久化偏好；预留「主题皮肤包」与「聊天界面插件」扩展位 |
| **系统与诊断** | 界面语言 | 迁入应用语言切换（跟随系统 / English / 中文，复用既有语言切换逻辑） |
| | 后台运行与保活诊断 | 迁入国产 ROM 后台保活检测与安全跳转页（`#157`） |

### 3.4 扩展与插件页（`PluginsScreen` — UI-3）

将 `MainActivity.kt` 中扁平堆叠的 `PluginList` 升级为结构清晰的 Material 3 全屏管理页，同时**严格守住 S1/S2 自动化设备验收契约**：

1. **视觉与信息层级**
   - 顶栏：返回按钮 + 「扩展与插件」标题 + API 等级副标题；
   - 顶部紧凑导入操作条：保留清晰可达的 `Import code APK` 与 `Import data ZIP` 按钮（支持取消读取与重试清理）；
   - 轻量分段筛选标签：`All`（默认选中）/ `Code` / `Data` / `Environment & Hook`；
   - 顶部可折叠「设备运行环境摘要卡片」（无障碍 / Shizuku / Root / LSPosed 状态 + 刷新与快捷跳转）；
   - 数据插件与代码插件分别使用 M3 圆角卡片呈现：名称与版本、状态徽标、紧凑能力标签（`免 Root` 等）、操作按钮行、已展开工具/页面/Entry 状态；
   - 底部仅保留一次免责提示（保持 PR #147 去重成果）与 Hook 诊断折叠卡片。
2. **S1/S2 自动化回归脚本兼容性红线（强制遵守）**
   - `scripts/emulator-test.py`、`scripts/lifecycle-acceptance.py` 与受保护的 `scripts/verify-signatures.sh`（调用 `scripts/signature-acceptance.py`）依赖 `uiautomator` 节点文本匹配：
     - **UI-1 导航同步**：将 `Plugins and diagnostics` 移入左侧抽屉后，UI-1 必须同步更新 `scripts/emulator-test.py`、`scripts/lifecycle-acceptance.py` 与 `scripts/acceptance-observation-test.py` 的入口打开辅助函数（先查屏幕是否已有 `Plugins and diagnostics`，否则通过抽屉菜单图标 `content-desc` 打开抽屉再点击 `Plugins and diagnostics`），并确保恢复模式（`--ez skip_plugins true`）继续直达插件恢复界面。
     - **UI-3 默认视图可达性**：插件页默认停留在 `All` 标签，主列表保持单一 `scrollable="true"` 纵向容器，保证以下英文精确文本节点在默认视图下**唯一且滚屏可达**（避免重复文本触发 `require(len(matches) <= 1)` 失败）：
       - `Import code APK`、`Import data ZIP`、`Code packages`、`Data packages`、`No plugins installed`、`No selected data packages`
       - `Disable <name>` / `Enable <name>` / `Uninstall <name>` / `Roll back <name>` / `Clear-data uninstall <id>`
       - `Disable data` / `Enable data` / `Uninstall data` / `View data content`
       - 所有安装/卸载/回滚确认弹窗按钮文本（`Code APK`、`Data ZIP`、`Install`、`Confirm uninstall`、`Delete package and data`、`Confirm rollback`、`Confirm this ZIP`）保持零变更。

---

## 4. 插件 UI 扩展路线（后续阶段：UI-4 与 UI-5）

基础 UI（UI-1 ~ UI-3）合入并在真机日常使用验证稳定后，按以下两步开放插件 UI 生态：

### 4.1 UI-4（L1 · 数据插件零代码主题皮肤包）
- 在数据插件目录规范中新增可选 `themes/<id>.json`（纯声明式数据，无可执行代码）：
  - 字段：`id`、`displayName`、`useDynamicColor`、`light` / `dark` 语义色覆盖、`cornerScale`、`messageStyle`（`"editorial" | "bubble" | "compact"`）。
- 加载校验：严格解析十六进制色值与有限枚举，执行 WCAG 最低文本对比度检查，**禁止覆盖安全/错误警示色**，单条损坏 fail-closed 隔离；停用或卸载数据插件立即回退默认主题。

### 4.2 UI-5（L2 & L3 · SDK API Level 2 局部渲染器与整页聊天视图）
- 遵循 [DESIGN.md](DESIGN.md) §8 二进制兼容约定新增可选扩展点：
  - `MessagePartRenderer : Extension`：按 `toolKey` / `mimeType` / `partKind` 自定义消息或工具结果卡片渲染，未命中回退默认渲染器；
  - `ComposerAction : Extension`：向输入栏 `+` 菜单注册自定义快捷动作；
  - `ChatSurface : Extension`：允许 dex 插件替换主聊天视图，宿主注入只读 `ChatUiSnapshot`、`ChatUiActions` 与受保护的 `ChatHostSlots`（审批卡片、恢复卡片、抽屉与设置入口）；同一时间最多启用 1 个 `ChatSurface`，触发连续崩溃保护时冷启动自动回退 `DefaultChatSurface` 并隔离嫌疑插件。

---

## 5. 分阶段落地排期

1. **UI-1**：主题 Token 体系 + `ChatUiSnapshot`/`ChatUiActions` 内部抽象 + 现代 AI 阅读流 `ChatScreen` + `ModalNavigationDrawer` + 模型/人设 `ModalBottomSheet` + S1 抽屉导航适配。
2. **UI-2**：独立全屏设置中心与全量二级设置页迁移（模型/人设/MCP/审批/外观偏好/语言/保活诊断）。
3. **UI-3**：扩展与插件页 Material 3 改版（默认 `All` 视图 + 分段筛选 + 可折叠环境摘要 + S1/S2 验收全绿）。
4. **UI-4**（基础 UI 稳定后）：L1 `themes/*.json` 数据插件主题皮肤包。
5. **UI-5**（基础 UI 稳定后）：L2/L3 SDK API Level 2 `MessagePartRenderer`、`ComposerAction` 与 `ChatSurface`。
