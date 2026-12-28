# Theta UI 设计规范与插件 UI 扩展架构

> 默认界面基线（2026-12-25），覆盖宽屏侧栏、任务时间线与事件自动化。
> 关联文档：[DESIGN.md](DESIGN.md)、[PROTOCOL.md](PROTOCOL.md)、[PLUGIN_API.md](PLUGIN_API.md)、[PLUGIN_THEMES.md](PLUGIN_THEMES.md)、[theta-icon.svg](theta-icon.svg)。

## 1. 设计目标与视觉方向

Theta 默认采用 **Miuix 0.9.5 液态玻璃（HyperOS 风格）** 界面，完整保留用户可选的 **Material 3** 外观。两种界面共享聊天、分组、模型选择、草稿与插件扩展逻辑。

1. **原生现代质感（Miuix 0.9.5 液态玻璃 + Material 3 双引擎）**
   - Miuix 侧基于仓库锁定的 `miuix = 0.9.5-rc06`（`miuix-ui` / `miuix-blur` / `miuix-glass` / `miuix-material` / `miuix-icons-symbol` / `miuix-preference`），提供液态玻璃面板与渐进毛玻璃顶/底栏（`progressiveTextureBlur`、`glassPanel`、`ThetaDemandSceneBackdrop` 按需采帧、`LocalEnableBlur` 实时毛玻璃开关），并在 Android 14+ 安全启用 AGSL 连续曲率（squircle）。
   - Material 3 侧基于 `compose-bom = 2026.09.00`（`surfaceContainer*` 分层容器、`MotionScheme.expressive()` 弹簧动效；Hyper 模式使用临界阻尼 `HyperMotion`），共同遵循系统「减弱动画」无障碍设置。
   - 图标优先采用轻量 Android Vector Drawable（`res/drawable/ic_*.xml`）、Miuix VariableSymbol 与 `material-icons-core`，**禁止引入体积庞大的 `material-icons-extended`**；常规宿主界面与聊天消息渲染不引入 WebView（WebView 仅限 [DESIGN.md](DESIGN.md) 第 2 节定义的宿主内置浏览器基础能力层受控使用）。
2. **品牌识别、统一经典色板与排版**
   - **品牌图标**：桌面图标保留[圆角品牌图](theta-icon.svg)。应用内（聊天欢迎页、侧栏顶部、助手标签、运行指示器、关于页与悬浮球）统一使用无底板的启动页团子（`ThetaMascot`）：浅色界面为蓝色，深色界面为白色，均保留黄色天线；对话或后台任务运行期间会复现启动页的起跳、天线摆动与眨眼节奏（遵循「减弱动画」无障碍设置）。角色会话沿用角色头像。思考通知使用镂空眼睛的单色蒙版。
   - **系统启动页**由 [动画矢量](../app/src/main/res/drawable/ic_theta_splash.xml) 控制团子起跳、落地眨眼和天线回弹。动作共 600 ms，系统已播放的时间计入总时长。`StartupHop.kt` 仅等待余下的动作，再淡出 140 ms。系统禁用动画时跳过自定义退出过渡。
   - **统一经典中性高对比色板（已移除早期蓝金 `#FFC94D` 界面点缀）**：Miuix 与 Material 3 默认共享 `classicScheme`，浅色底面 `#F7F7F7` / 主文字 `#111111`，深色默认炭灰 `#141414` / 主文字 `#F2F2F2`；Miuix 下用户消息气泡默认使用温和的中性容器（`surfaceContainerHigh` + `onSurface` 全墨色）保持长文本阅读舒适度。已有明确保存的外观、动态取色、明暗模式和插件主题选择不被升级覆盖。
   - **色彩与材质自定义**：内置 8 种强调色（Cobalt / Violet / Rose / Red / Orange / Amber / Green / Teal）、11 种基于 HCT 的色板风格（`ORIGINAL`、`TONAL`、`NEUTRAL`、`VIBRANT`、`EXPRESSIVE`、`RAINBOW`、`FRUIT`、`MONO`、`FIDELITY`、`CONTENT`、`CMF`），支持壁纸动态取色、数据插件主题包、全局毛玻璃开关（`LocalEnableBlur`），以及深色模式下可选「默认 / 深灰（`#141414`）/ 纯黑 AMOLED（`#000000` + 阶梯式深灰容器）」底色。保存前可独立切换深浅预览，取消不改动当前主题。
   - **字体与数学公式排版**：内置无连字 **JetBrains Mono**（`ThetaMonospace`，OFL-1.1）用于代码块、表格与终端对齐；阅读正文采用 5 级墨色层级与 `EditorialLineHeightStyle`，支持纯 Compose **Markdown + 原生 LaTeX 数学公式**（行内与块级）流畅混排。
   - 界面大小为 90% 到 120%，消息字号为 85% 到 150%，两项默认为 100%。消息字号只调节内置提问和回复正文；编辑框、按钮继续使用界面大小与系统字号。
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
    HostShell -->|"启用整页界面插件时"| PluginSurface["第三方整页插件 ChatSurface (dex)"]
    DefaultUI --> Renderers["可插拔渲染分发链 MessagePartRenderer / ComposerAction"]
    PluginSurface -.->|"可选复用"| Renderers
    HostShell --> SafetyOverlay["宿主安全确认层 (安装签名 / 数据ZIP / 卸载 / 回滚 / 审批护栏)"]
```

### 2.1 三条不可让渡的宿主安全底线

即使第三方插件深度定制甚至整页替换聊天界面，以下 **3 类宿主安全壳** 始终由宿主固定渲染与兜底，绝不由外部主题包或界面插件接管或隐藏：

1. **冷启动安全模式与崩溃救援回退**：按 [DESIGN.md](DESIGN.md) §7，Compose 组合期异常不可 `try/catch`。一旦第三方 `ChatSurface` 崩溃触发连续崩溃保护，冷启动必须自动回退到宿主内置 `DefaultChatSurface` 并隔离嫌疑插件，保证 App 永不变砖。
2. **插件安装签名确认 / 数据 ZIP 确认 / 卸载 / 回滚弹窗**：固定由宿主 `MainActivity` 顶层安全壳渲染，防止异常 UI 隐藏证书指纹、目标域名或不可逆风险说明。
3. **工具审批与未知副作用核对护栏**：待审批调用（`showApproval(record)`）与未知副作用/恢复卡片（`effect == UNKNOWN` / `recoveryPending` / `ChatRecoveryCard`）必须自动展开且保持高对比度可见；数据主题包加载时强制校验最小对比度（WCAG 4.5:1）且**禁止覆写错误/危险警示色**。

### 2.2 内部抽象与 SDK API Level 2 契约

- 宿主内部通过 `ThetaTheme`、`ThetaThemeTokens`、`LocalThetaUiTokens`、`LocalThetaUiKit`（同步包装 `MaterialTheme` 与 `MiuixTheme`）向下透传主题与共享组件。
- SDK API Level 2 已遵循 [DESIGN.md](DESIGN.md) §8 规则（公开 API 不用 `data class`、接口方法带默认实现、纯增量向后兼容）正式开放 `io.github.bytejuno.thetacore.sdk.ui` 统一组件契约以及 `SlashCommand`、`MessagePartRenderer`、`ComposerAction`、`ChatSurface` 扩展点（详见 [PLUGIN_API.md](PLUGIN_API.md)）。

---

## 3. 核心界面规范

### 3.1 聊天主页（`ChatScreen`）

极简现代 AI 阅读流，兼顾多会话并行、实时可视化工具舞台与清晰错误诊断：

1. **聊天顶栏**
   - 左侧按钮打开会话列表，宽屏下可展开或收起固定侧栏。
   - 标题上行显示角色或人设，默认显示 Theta，下行显示模型。点标题切换身份和模型。
   - 右侧保留新建会话和对话详情。详情图标的角标只统计当前会话正在运行或排队的子任务。
2. **工具执行与按需加载**
   - 宿主统一使用 `FULL_AUTO`。升级时保留已设置的单工具规则和授权，忽略旧全局模式；聊天、模型选择、设置和定时任务均不显示模式切换或全自动警示条。
   - 一方 `host/` 工具保持直出；当外部工具（MCP / dex 插件 / 脚本）超过 64 个时，宿主自动通过 `host/tool_search` 与 `host/tool_call` 按需检索调用，避免工具列表撑爆上下文。
3. **现代 AI 阅读流与实时交互舞台（`LazyColumn`）**
   - 默认阅读列居中，最大宽度 760 dp。新一轮提问前留 24 dp，同一轮和连续提问之间留 8 dp，相邻过程行不额外留白。紧凑主题下分别为 16、4、0 dp。
   - **用户消息**右对齐，气泡宽度不超过阅读列的 82% 和 560 dp。图片位于气泡上方，作者身份仅保留在无障碍语义中。轻点气泡可以复制或编辑重发，长按文字可选取片段。纯图片消息单独保留菜单。
   - **助手回复**默认直接展示 Markdown 和 LaTeX。角色对话、生成中或历史模型与当前模型不同时保留身份提示。操作放在正文下方，代码块和表格可独立横滑。
   - **按轮次组织的聊天时间线**
     - 正常完成后，最终回复前的说明、思考和调用合并成一行摘要。点击后按原顺序展开。用户插话和新的运行记录会分段，图片、子任务和需要操作的卡片保留在原位。
     - 实时思考显示最近三行，点击可阅读和选择全文。单段思考完成后显示去掉 Markdown 标记的首行。思考和工具使用相同的 32 dp 行高、箭头与按压反馈。
     - 同一次运行中，连续三次及以上安全完成的同类工具调用才合并。运行中保留最近三行，较早的安全步骤可展开。失败和暂停时默认展开，待审批、输入和恢复操作保持可见。
     - 复制、朗读和重新生成只跟随本轮最后一条正文。用量脚注仅使用最新一轮实际可用的数据，空间不足时依次省略输出量与速度，点击仍可查看详情。
   - **聊天内实时可视化舞台**：
     - 后台虚拟屏运行时，在聊天中提供可折叠的**交互式实时预览卡片**（支持直接点按/滑动与一键无损迁回主屏）；
     - 共享浏览器自动化运行时，提供**实时视觉舞台**（页面实时预览、操作反馈提示、三态停靠与前台手动接管浮层）。
   - **统一等待与诊断恢复体验**：
     - 后台进程/定时器唤醒与零 Token 条件轮询统一汇聚到简洁的等待横幅（`ChatWaitingBanner`）；
     - 运行报错、网络中断与上下文/内存超限（含 3 层上下文窗口自动识别与覆盖、`MEMORY_BUDGET` 精确诊断、非破坏性手动压缩与断点续跑）收敛为统一的可折叠诊断与恢复卡片，支持一键复制报错并继续对话。
   - **全会话目录大纲**：右下角悬浮目录按钮支持按轮次快速浏览整段会话，点击即可跨分页直达对应消息并短暂高亮定位。
   - **空会话欢迎页**：未配置时提供连接服务商或选择可用模型的入口；常规高度且模型可用时显示双列快捷提问，开始编辑或添加附件后收起。
4. **悬浮整合输入栏与语音听写（兼顾竖屏、横屏与分屏）**
   - 已选待发送图片/文档缩略图条紧贴输入框内顶部展示（可单张移除）；
   - 输入框位于上行（输入 `/` 触发 `SlashCommand` 自动补全），下行包含 `+` 附件菜单（展开/收起变形动效，挂载相册、文档、生图与插件 `ComposerAction`）、可用的推理强度、语音与发送或停止操作。附件与发送按钮至少 48 dp，紧凑窗口优先保留发送和停止操作。通常从右栏查看上下文用量，达到 75% 或正在压缩时在常规高度的输入栏显示用量环。
   - **长按听写面板**：长按麦克风进入独立听写面板，展示录音时长、实时转写预览与上滑取消手势；支持系统及多服务商语音识别。
   - 从历史图片预览中点「加入草稿」可继续提问，保留已输入的文字和其他附件。快捷入口自动发送只提交本次文字，普通唤起追加文字。跨会话回调不得修改新会话的输入内容。
   - 输入或附件变更停顿 500 毫秒后，只保存当前会话有变化的草稿；切换会话或离开聊天页时立即补存。主窗口和快捷提问共享草稿，发送回执只清除已提交的内容。
   - 旋转、横屏与分屏时优先保留消息列表和输入操作，按会话恢复文字、图片和文档。

### 3.2 会话侧栏、对话详情与快捷切换

1. **侧栏、分组与任务时间线**
   - 窗口宽度小于 600 dp 时，右滑展开左侧会话列表，左滑展开右侧对话详情。侧栏沿用左栏的联动推移，展开多少就把整个聊天页推开多少，顶栏、消息和输入框一起移动，保持原宽。遮罩仅覆盖露出的聊天区。两栏共用圆角与回弹动画，宽度取窗口的 84%，上限 340 dp，至少留出 56 dp 可点按收起。拖动中途可反向收回。
   - 达到 600 dp 后改为并排布局，每栏宽度取窗口的 42%，上限 308 dp。中间聊天区至少保留 348 dp，空间不足时打开详情会暂时收起左栏，关闭详情后恢复。达到 964 dp 后可以同时展开两栏。
   - **对话详情**分为概览、任务和工具。概览包含上下文与用量、项目文件或工作区，有异常回复时才显示记录。任务包含对话目标、多智能体工作台、等待事项和任务时间线。工具包含终端、插件、自动化、设备权限和设置。
   - 左栏提供新建对话、可配置的快捷入口、分组管理、会话搜索与设置。运行中的会话优先展示，其余会话按分组、置顶与日期排列。
   - **用户分组**用打开和合上的文件夹区分状态。默认展开，`DrawerGroupPreferences` 按分组 ID 将折叠集合写入本机偏好。改名、重建侧栏和应用重启保留状态。搜索和多选临时显示匹配的会话，不写入偏好。长按或从菜单进入批量移动。
   - **任务时间线**每个任务一行。绑定分组的时间线放在组内，即使组里没有普通对话也可显示。未绑定的时间线放在「定时任务 · N」，默认收起，搜索时展开匹配项。此内置区域与宽屏侧栏使用 `rememberSaveable`，不写入用户分组的折叠集合。
   - **归档预览**显示任务名称、时间线和「收入对话」操作。打开预览不挤占普通对话列表，发送追问或主动收入后才在列表中显示。详见[自动化指南](AUTOMATION.md)。
2. **底部 `ModalBottomSheet`（模型、身份与上下文切换）**
   - **顶部**显示当前会话模型标题、身份（角色/人设）管理入口及本会话上下文/Token 概览；少量身份自动换行，超过五个可打开纵向搜索列表，选定后仍可继续切换模型；
   - **中部**按服务商分组的已启用对话模型列表（含插件注册的第三方 `ModelProvider`），串行持久化落盘并带失败可重试双语提示；
   - **底部**保留服务商管理入口。已选模型不可用时保留草稿并明确提示，不静默回退到旧模型。

### 3.3 全屏设置中心（`SettingsScreen`）

设置中心顶部提供**双语关键词实时搜索**（不索引密钥或聊天数据），正文采用分组圆角卡片和独立全屏二级页，跟随全局界面风格，支持系统返回键、横滑/预测性返回手势与大字/横屏纵向滚动。

| 一级分组 | 设置项 | 核心能力与二级页 |
| --- | --- | --- |
| **模型与智能体** | 模型服务商 | 对话 / 生图服务商管理、原生协议配置、自定义请求体与输出策略 |
| | 用量与费用 | 全局 Token 用量账本与 3 层价格体系（自定义单价 / `models.dev` 同步 / 内置参考价） |
| | 身份（角色与人设） | 合并角色卡（SillyTavern PNG/JSON、世界书）与助手人设双页签管理 |
| | 技能 | 独立 `SKILL.md` 技能列表与开关管理 |
| | 长期记忆 | 记忆条目浏览、编辑与清理 |
| | 子智能体 | 子任务并发策略、步数、模型与推理配置 |
| | 自动标题 | 首轮提问自动生成会话标题开关与模型选择 |
| **工具** | 图片画廊 | AI 生成与编辑图片作品浏览与管理 |
| | 生图设置 | 宽高比、分辨率、参考图编辑及多服务商（Gemini / OpenAI / xAI / 硅基 / 火山 / 通义）配置 |
| | 联网搜索 | 搜索引擎（DuckDuckGo / Brave / Tavily / SearXNG）与网页阅读配置 |
| | 定时任务 | 按时间或事件触发、权限就绪检查、试运行、归属分组、单任务时间线、续聊与归档保留策略 |
| | MCP | Streamable HTTP / OAuth MCP 服务器连接与工具调用记录 |
| **安全与权限** | 工具权限 | 单工具询问与拒绝、风险调整、Root 长期授权及撤销 |
| | 设备权限 | 统一管理可选权限、通知渠道、精确闹钟、控屏 Root、无障碍增强、虚拟屏 Shizuku 与通知使用权 |
| **设备与运行** | 工作区 | 共享工作区文件浏览、搜索、导入与导出 |
| | 终端与控制台 | 本地终端、后台常驻进程、起始目录与共享文件夹挂载 |
| | 主机能力 | 按需 Linux 容器（`chroot` / `proot`）、目录与内置共享浏览器 |
| | 远程控制 | 本地 / 局域网 HTTP + SSE API 与宿主内置 MCP Server 控制面 |
| | 悬浮窗与快捷入口 | 悬浮球（透明度/单击动作/小窗模型）、悬浮进度、实时通知、桌面小组件、快捷磁贴与划词提问 |
| | 后台运行与保活 | 国产 ROM 后台保活检测、电池优化与安全跳转诊断 |
| **偏好设置** | 外观与主题 | Miuix / Material 3 切换、毛玻璃开关、强调色与 11 种色板、壁纸动态取色、插件主题包、夜间深灰/纯黑底色、界面/消息缩放、返回手势 |
| | 界面语言 | 跟随系统 / English / 简体中文 |
| | 语音 | 长按听写、热词与多服务商 ASR / TTS 音色试听（系统 / Qwen / MiMo / MiniMax / Gemini / OpenAI） |
| **数据** | 备份与恢复 | 本地数据备份导出与恢复导入 |
| **插件设置**（动态挂载） | 各插件一级设置页 | 自动聚合已启用插件 `SettingsPage.showInHostSettings = true` 的页面并接入搜索；安全模式下自动隐藏 |
| **关于 Theta** | 关于 | 版本、构建号与 Git 提交信息 |

### 3.4 扩展与插件页（`PluginsScreen`）

全屏管理页统一承载代码/混合插件、数据插件、轻量脚本、Hook 槽位与多源插件市场，同时**严格守住 S1/S2 自动化设备验收契约**：

1. **视觉与信息层级**
   - **顶栏与智能导入**：返回按钮 + 标题 + API 等级（`API 1..2`）副标题；提供智能统一导入（自动识别代码 APK、混合 Dex+Hook APK、脚本 ZIP 与数据 ZIP），同时保留清晰可达的 `Import code APK` 与 `Import data ZIP` 操作入口（支持取消读取与重试清理）；
   - **分段筛选与多源市场（发现页）**：`All`（默认选中）/ `Code` / `Data` / `Scripts` / `Environment & Hook`，并可一键切换至**发现页**浏览多源市场索引、缓存版本、`v1/stats.json` 下载/星标统计与排序安装；
   - **详情页与混合 Hook 管理**：卡片展示名称、版本、状态徽标与能力标签，点击进入独立插件详情页；混合 Dex+Hook APK 在卡片与详情页内提供一键发布/更新内嵌 Hook、实时运行态（`ACTIVE` / `PENDING_RESTART` / `SCOPE_MISSING` / `QUARANTINED` 等）与隔离重置；
   - **脚本工作台**：管理 `type: "script"` ZIP 包与本地热重载单文件脚本，内置脚本编辑器、启停开关与“让 AI 帮我写脚本”入口；
   - **可折叠环境与 Hook 诊断**：折叠展示无障碍 / Shizuku / Root / LSPosed 状态、刷新快捷跳转、单一免责提示与 Hook 运行日志导出。
2. **S1/S2 自动化回归脚本兼容性红线（强制遵守）**
   - `scripts/emulator-test.py`、`scripts/lifecycle-acceptance.py` 与受保护的 `scripts/verify-signatures.sh`（调用 `scripts/signature-acceptance.py`）依赖 `uiautomator` 节点文本匹配：
     - **抽屉导航入口**：先查屏幕是否已有 `Plugins and diagnostics`，否则通过抽屉菜单图标 `content-desc` 打开抽屉再点击 `Plugins and diagnostics`，并确保恢复模式（`--ez skip_plugins true`）继续直达插件恢复界面。
     - **默认视图可达性**：插件页默认停留在 `All` 标签，主列表保持单一 `scrollable="true"` 纵向容器，保证以下英文精确文本节点在默认视图下**唯一且滚屏可达**（避免重复文本触发 `require(len(matches) <= 1)` 失败）：
       - `Import code APK`、`Import data ZIP`、`Code packages`、`Data packages`、`No plugins installed`、`No selected data packages`
       - `Disable <name>` / `Enable <name>` / `Uninstall <name>` / `Roll back <name>` / `Clear-data uninstall <id>`
       - `Disable data` / `Enable data` / `Uninstall data` / `View data content`
       - 所有安装/卸载/回滚确认弹窗按钮文本（`Code APK`、`Data ZIP`、`Install`、`Confirm uninstall`、`Delete package and data`、`Confirm rollback`、`Confirm this ZIP`）保持零变更。

---

## 4. 已落地的插件 UI 扩展体系（L1 – L3 与 `sdk.ui`）

基础 UI 与插件 UI 生态（原 UI-1 ~ UI-5 全部阶段）均已落地：

### 4.1 L1 · 数据插件零代码主题皮肤包（`themes/<id>.json`）
- 数据插件可在 `themes/<id>.json` 提供纯声明式配色、圆角缩放（`0.5..1.5`）与消息风格（`"editorial" | "bubble" | "compact"`），完整格式见 [PLUGIN_THEMES.md](PLUGIN_THEMES.md)。
- 加载时严格校验十六进制色值与有限枚举，执行 WCAG 4.5:1 对比度检查，**禁止覆盖安全/错误警示色**，单条损坏 fail-closed 隔离；停用或卸载数据插件立即回退默认主题。

### 4.2 L2 & L3 · SDK API Level 2 扩展点与 `sdk.ui` 共享组件契约
- 遵循 [DESIGN.md](DESIGN.md) §8 二进制兼容约定开放以下 UI 扩展能力（详见 [PLUGIN_API.md](PLUGIN_API.md)）：
  - **`io.github.bytejuno.thetacore.sdk.ui`（`ThetaUi` / `ThetaUiKit`）**：宿主注入 20+ 共享设置与交互组件（`ThetaSettingsPage`、`ThetaCard`、`ThetaSwitchRow`、`ThetaDialog`、`ThetaBottomSheet` 等），在宿主内自动匹配 Miuix 液态玻璃或 Material 3 外观与用户主题设置，脱离宿主时自动回退至 `FallbackThetaUiKit`；
  - **`SettingsPage` 一级设置挂载**：通过 `summary` 与 `showInHostSettings = true` 自动挂载到宿主设置首页“插件设置”并支持搜索；
  - **`SlashCommand` / `ComposerAction` / `MessagePartRenderer`**：向输入栏与消息流注册斜杠命令、快捷动作和自定义消息/工具结果卡片渲染器；
  - **`ChatSurface`**：允许 dex 插件按优先级替换主聊天界面；进入安全模式或触发连续崩溃保护时冷启动自动回退内置 `DefaultChatSurface` 并隔离嫌疑插件。

---

## 5. 演进里程碑记录

- **UI-1（已落地）**：主题 Token 体系、`ChatUiSnapshot`/`ChatUiActions` 抽象、按轮次展示的聊天阅读流、联动侧滑抽屉与模型/身份底部面板。
- **UI-2（已落地）**：独立全屏设置中心（7 大分组 + 双语搜索 + 一级插件设置挂载）与全部二级页。
- **UI-3（已落地）**：扩展与插件页改版（智能导入 + 多源市场发现页 + 独立详情页 + 混合 Hook 状态 + 脚本工作台 + S1/S2 验收红线）。
- **UI-4（已落地）**：L1 `themes/*.json` 数据插件主题皮肤包与 `samples/official-themes` 官方主题。
- **UI-5（已落地）**：L2/L3 SDK API Level 2 `MessagePartRenderer`、`ComposerAction`、`SlashCommand`、`ChatSurface` 与 `io.github.bytejuno.thetacore.sdk.ui` 统一宿主 UI 组件库；Miuix 0.9.5 液态玻璃与统一经典配色。
