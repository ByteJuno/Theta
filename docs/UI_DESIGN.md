# Theta UI 设计规范与插件 UI 扩展架构

> 以 Android 宿主为准。规范说明如何设计和评审；[逐页审计](refactoring/miuix-page-audit.md)记录各次构建实际检查了什么。旧截图不定义新版入口。
> 关联文档：[DESIGN.md](DESIGN.md)、[PROTOCOL.md](PROTOCOL.md)、[PLUGIN_API.md](PLUGIN_API.md)、[PLUGIN_THEMES.md](PLUGIN_THEMES.md)、[theta-icon.svg](theta-icon.svg)。

## 开始设计前：必用 Miuix Skill

新增、重构、修复或评审任何 Theta UI，都必须先阅读 [Miuix Skill · SKILL.md](https://github.com/compose-miuix-ui/miuix-skills/blob/ff8d29ab6252c474e9cb3d8335bc7c1f84c98b9e/skills/miuix/SKILL.md)。范围包括聊天、设置、详情、弹层、独立窗口、SDK 宿主组件及仓库内插件页面，也包括只改 Material 3 的任务。这是开发规范，不是需要用户在「技能管理」里安装的聊天技能。

| 设计问题 | 必读参考 | 在 Theta 中先看哪里 |
| --- | --- | --- |
| 依赖、宿主、明暗与材质 | [接入][setup]、[主题][theme]、[模糊][blur]、[表面][surfaces] | [版本目录](../gradle/libs.versions.toml)、[ThetaTheme](../app/src/main/kotlin/io/github/bytejuno/thetacore/ui/theme/ThetaTheme.kt)、[ThetaGlass](../app/src/main/kotlin/io/github/bytejuno/thetacore/ui/theme/ThetaGlass.kt) |
| 导航、折叠标题、滚动与宽屏 | [导航][navigation]、[布局][layout] | [SettingsNavigation](../app/src/main/kotlin/io/github/bytejuno/thetacore/settings/SettingsNavigation.kt)、[SettingsLayoutPolicy](../app/src/main/kotlin/io/github/bytejuno/thetacore/settings/SettingsLayoutPolicy.kt) |
| 分组、选择、开关与图标 | [分组][groups]、[偏好行][preferences]、[图标等可选项][optional] | [SettingsCards](../app/src/main/kotlin/io/github/bytejuno/thetacore/settings/SettingsCards.kt)、[MiuixSettingsCards](../app/src/main/kotlin/io/github/bytejuno/thetacore/settings/MiuixSettingsCards.kt) |
| 搜索、菜单、弹窗与键盘 | [弹层][overlays]、[验证清单][verify] | [HyperComponents](../app/src/main/kotlin/io/github/bytejuno/thetacore/ui/theme/HyperComponents.kt)、[弹层截图辅助](../app/src/test/kotlin/io/github/bytejuno/thetacore/ModalCapture.kt) |

1. **画清操作路径**：从哪里进、用户要做什么、谁持有选中项与草稿、取消和返回各到哪里。按表阅读相关章节，再选已有组件。先保证业务回调、授权、无障碍与返回栈，再适配材质；不照搬示例路由或把 Miuix / Material 3 当作 OS3 / OS4。
2. **核对实际依赖**：本次对照 Skill `ff8d29a`，示例与宿主均为 `0.9.5-rc08`。升级或引入新 API 前运行 `./gradlew :app:dependencyInsight --configuration debugRuntimeClasspath --dependency top.yukonga.miuix.kmp`。以解析出的 Android 版本为准，核对示例差异并同步更新引用，不因上游示例变化自动升级。
3. **同一功能只维护一份行为**：优先复用宿主组件，新增风格分支集中在适配层。若 Skill 建议不适用，评审中写明限制、替代方案和验证方式。其他产品只用于比较流程，不另立一套视觉规范。Skill 示例里的辅助函数不是库 API；不要为了套用示例另建主题、导航栈或窗口宿主。

### 交付与复核

- 变更说明列出 **Skill 版本和章节 → 受影响的入口、详情与弹层 → 检查结果和未测项**。改入口时同步下方目录、中英文 README 中涉及的路径、对应功能指南和逐页记录。新增路由同时核对枚举、分发、设置索引和返回路径。改共享组件时沿调用处列出所有受影响的页面，不只验收示例页。
- 受影响页面分别检查 Miuix、Material 3 的跟随系统、浅色、深色；在跟随系统下实际切换明暗。涉及主题时另查自定义强调色、纯黑底、壁纸取色、主题包失效回退；涉及玻璃时检查模糊关闭与设备不支持的路径。不要将手动深色截图当成系统切换证据。
- 按改动验证空态、加载、非空、错误、禁用、长文本、窄屏大字与宽屏。打开详情和弹层后检查焦点、键盘、滑动返回及取消、屏幕旋转、草稿恢复和重复点击。确认只有当前层可操作；确认、取消、离场清理各执行一次。
- 最少运行 `./gradlew :app:verifyUiResources :app:assembleDebug` 和相关测试。共享 UI 可从 `./gradlew :app:testDebugUnitTest --tests '*UiConsistencyGuardTest' --tests '*SettingsDualShellTest' --tests '*DisplaySizeTest' --tests '*LiquidGlassAndTypographyTest'` 开始，再覆盖具体功能。
- 记录构建提交、设备或测试宿主、入口、预期与实际结果。源码、编译、Compose 测试、模拟器、真机分开写；截图用脱敏数据并确认截到了目标窗口。单页通过不能代替详情、其他风格或真实服务验收。

## 1. 设计目标与视觉方向

Theta 新安装默认使用 **Miuix**（`UiStyle.HYPER`）、跟随系统明暗、经典钴蓝色板，壁纸取色默认关闭。可选 **Material 3**。界面风格、明暗模式和颜色来源分别设置。切换风格不重置导航栈、设置搜索、当前会话或编辑草稿。

先用留白、对齐和字重区分层次。没有内容就不占位，操作含义明确就不重复解释。底色只用于需要强调的状态，卡片只用于需要独立分组的内容。风险、错误和内容截短必须明确可见。

1. **主题与材质**
   - `ThetaTheme` 读取已提交偏好，将同一套语义色映射给 Material、Miuix 和 SDK。Miuix 的 `ThetaGlassRootHost` 承载弹层；仅对需要模糊的栏位采样后方内容，排除控件自身和遮罩。用户开关和设备着色器能力共同决定是否启用模糊。连续曲率另行检测，仅在 Android 14+ 且对应着色器可用时启用。
   - Miuix 的 `GlassDialog` 和 `GlassBottomSheet` 使用不透明的主题弹出表面，`backdrop = null`。不能为玻璃外观重新录制全屏或让正文透过弹层。Material 3 使用自己的弹窗与底部面板，保持同样的操作顺序和关闭语义。
   - Material 3 侧基于 `compose-bom = 2026.09.00`（`surfaceContainer*` 分层容器、`MotionScheme.expressive()` 弹簧动效；Hyper 模式使用临界阻尼 `HyperMotion`），共同遵循系统「减弱动画」无障碍设置。
   - 图标优先采用轻量 Android Vector Drawable（`res/drawable/ic_*.xml`）、Miuix VariableSymbol 与 `material-icons-core`，**禁止引入体积庞大的 `material-icons-extended`**；常规宿主界面与聊天消息渲染不引入 WebView（WebView 仅限 [DESIGN.md](DESIGN.md) 第 2 节定义的宿主内置浏览器基础能力层受控使用）。
2. **品牌识别、统一经典色板与排版**
   - **品牌图标**：桌面图标保留[圆角品牌图](theta-icon.svg)。应用内（聊天欢迎页、侧栏顶部、助手标签、运行指示器、关于页与悬浮球）统一使用无底板的启动页团子（`ThetaMascot`）：浅色界面为蓝色，深色界面为白色，均保留黄色天线；对话或后台任务运行期间会复现启动页的起跳、天线摆动与眨眼节奏（遵循「减弱动画」无障碍设置）。角色会话沿用角色头像。思考通知使用镂空眼睛的单色蒙版。
   - **系统启动页**由 [动画矢量](../app/src/main/res/drawable/ic_theta_splash.xml) 控制团子起跳、落地眨眼和天线回弹。动作共 600 ms，系统已播放的时间计入总时长。`StartupHop.kt` 仅等待余下的动作，再淡出 140 ms。系统禁用动画时跳过自定义退出过渡。
   - **统一经典中性高对比色板（已移除早期蓝金 `#FFC94D` 界面点缀）**：Miuix 与 Material 3 默认共享 `classicScheme`，浅色底面 `#F7F7F7` / 主文字 `#111111`，深色默认炭灰 `#141414` / 主文字 `#F2F2F2`；Miuix 下用户消息气泡默认使用温和的中性容器（`surfaceContainerHigh` + `onSurface` 全墨色）保持长文本阅读舒适度。已有明确保存的外观、动态取色、明暗模式和插件主题选择不被升级覆盖。
   - **色彩与材质自定义**：内置 8 种强调色（Cobalt / Violet / Rose / Red / Orange / Amber / Green / Teal）、11 种基于 HCT 的色板风格（`ORIGINAL`、`TONAL`、`NEUTRAL`、`VIBRANT`、`EXPRESSIVE`、`RAINBOW`、`FRUIT`、`MONO`、`FIDELITY`、`CONTENT`、`CMF`），支持壁纸动态取色、数据插件主题包、全局毛玻璃开关（`LocalEnableBlur`），以及深色模式下可选「默认 / 深灰（`#141414`）/ 纯黑 AMOLED（`#000000` + 阶梯式深灰容器）」底色。保存前可独立切换深浅预览，取消不改动当前主题。
   - **字体与数学公式排版**：内置无连字 **JetBrains Mono**（`ThetaMonospace`，OFL-1.1）用于代码块、表格与终端对齐；阅读正文采用 5 级墨色层级与 `EditorialLineHeightStyle`，支持纯 Compose **Markdown + 原生 LaTeX 数学公式**（行内与块级）流畅混排。
   - 界面大小为 90% 到 120%，消息字号为 85% 到 150%，两项默认为 100%。消息字号只调节内置提问和回复正文；编辑框、按钮继续使用界面大小与系统字号。
3. **本地化与工程要求**
   - 所有宿主可见文案（含按钮标签、图标 `contentDescription`、错误与占位提示）须同步写入 `app/src/main/res/` 下的 `values/`、`values-zh/` 和 `values-b+zh+Hant/`。新增文案按功能拆分，运行 `:app:verifyUiResources` 检查三种语言的资源键和格式参数。中文复数使用 `other`。
   - 业务 Composable 不硬编码品牌色或按明暗手写两套颜色。语义色取 `MaterialTheme.colorScheme` 和 `LocalThetaThemeTokens`，圆角取角色，间距遵循所在容器的布局规则。
4. **两套风格，各自只有一种写法**
   - 先找 `Theta*` 和 `Settings*` 组件。设置跳转优先由 `SettingsLink` 适配 Miuix 的 `ArrowPreference`；开关和单选行由宿主封装整行语义和回调。只有适配层需要直接处理 Miuix 或 Material 的控件差异，不要复制一份业务页面。
   - **圆角**只能取 `Corner` 角色，经 `thetaCorner(role)` 或 `thetaShape(role)` 读取，随主题包的 `cornerScale` 缩放。Miuix 在设备支持时使用连续曲率，否则回退到圆弧。Material 使用圆弧。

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

   - **入口与操作图标**通过 `thetaIconPainter` 统一解析。Miuix 设置首页的常规跳转行省略前导图标；需要图标时优先用原生符号，Material 3 使用轻量矢量。侧栏快捷方式和插件列表用无框图标。错误、审批和任务状态保留强调色，品牌与插件图标保留自身识别。
   - **按压反馈**由共享控件统一提供。独立按钮按下用 80 ms 轻微回缩，释放或取消用 160 ms 复位。宽行最多收缩 4 dp，点击区域保持原尺寸。各主题保留原生开关、涟漪与焦点反馈，禁用项不响应按压。
   - **页面动效**沿前进和返回方向短距离推移，进入 260 ms、退出 180 ms。分段选择器的指示块滑向选中项，切换内容时保留一个可交互页面。所有过渡跟随系统动画时长缩放。
   - **进入下一级**统一用 `ThetaRowArrow`，**搜索**统一用 `ThetaSearchField`，**菜单项**统一用 `ThetaMenuItem`，**弹窗按钮**与页面按钮是同一组件。
   - `UiConsistencyGuardTest` 检查指定的原生 Material 控件和写死的圆角；不会验证实际颜色、可读性、手势或焦点。

---

## 2. 面向「插件 UI」的解耦架构与 3 条安全底线

[ChatRouteSurface](../app/src/main/kotlin/io/github/bytejuno/thetacore/chat/ChatRouteSurface.kt) 将会话状态和操作交给内置界面，或通过适配层交给整页插件。宿主内部用 `ChatUiSnapshot` 和 `ChatUiActions`，插件只依赖 SDK 的 `ChatSurfaceState` 和 `ChatSurfaceCallbacks`。主题包只提供外观数据，不替换业务回调。

```mermaid
flowchart TD
    Kernel["ChatSessionOwner / PluginManager"] --> Route["ChatRouteSurface"]
    ThemeStore["内置色板 / 壁纸取色 / themes/*.json"] --> Theme["ThetaAppearanceTheme"]
    Theme --> DefaultUI["DefaultChatSurface (Miuix / Material 3)"]
    Theme --> Kit["SDK 主题与组件 sdk.ui"]
    Route -->|"默认或故障恢复"| DefaultUI
    Route -->|"启用整页插件"| Adapter["CustomChatSurfaceHost"]
    Adapter --> PluginSurface["插件 ChatSurface"]
    Kit --> PluginSurface
    DefaultUI --> Renderers["可插拔渲染分发链 MessagePartRenderer / ComposerAction"]
```

### 2.1 三条不可让渡的宿主安全底线

即使第三方插件深度定制甚至整页替换聊天界面，以下 **3 类宿主安全壳** 始终由宿主固定渲染与兜底，绝不由外部主题包或界面插件接管或隐藏：

1. **故障恢复**：按 [DESIGN.md](DESIGN.md) §7 冷启动进入故障恢复模式时跳过代码插件，`ChatRouteSurface` 回退到 `DefaultChatSurface`。向已运行的进程发送请求不能替代冷启动。
2. **安装、卸载与回滚**：宿主掌握签名、数据 ZIP、权限和不可逆操作确认。长内容可滚动，确认和取消始终可达；不能以主题或插件页替代宿主确认。
3. **工具审批与结果核对**：待审批、待输入、可能产生未知副作用或尚待恢复的操作不得折进普通摘要。主题包必须通过文字对比度检查，不能覆盖错误和危险警示色。

### 2.2 内部抽象与 SDK API Level 2 契约

- 宿主内部由 `ThetaAppearanceTheme` 单点提供同一份色板、排版、形状与动效给 `MaterialTheme` / `MiuixTheme`；设置预览复用该 Provider，插件通过 `LocalThetaUiTokens`、`LocalThetaUiKit` 继承相同主题。
- SDK API Level 2 已遵循 [DESIGN.md](DESIGN.md) §8 规则（公开 API 不用 `data class`、接口方法带默认实现、纯增量向后兼容）正式开放 `io.github.bytejuno.thetacore.sdk.ui` 统一组件契约以及 `SlashCommand`、`MessagePartRenderer`、`ComposerAction`、`ChatSurface` 扩展点（详见 [PLUGIN_API.md](PLUGIN_API.md)）。

---

## 3. 核心界面规范

### 3.1 聊天主页（`ChatScreen`）

极简现代 AI 阅读流，兼顾多会话并行、实时可视化工具舞台与清晰错误诊断：

1. **聊天顶栏**
   - 左侧按钮打开会话列表，宽屏下可展开或收起固定侧栏。
   - 顶栏第一行显示会话标题，第二行显示角色或助手人设，默认身份是 Theta。没有标题时只显示身份。点标题或身份打开「角色与人设」面板：普通会话可选助手人设，角色会话可查看剧情，另有角色库与助手人设管理入口。模型和思考强度从输入栏切换。
   - 右侧保留新建会话和对话详情。详情图标的角标只统计当前会话正在运行或排队的子任务。
2. **工具执行与按需加载**
   - 宿主统一使用 `FULL_AUTO`。升级时保留已设置的单工具规则和授权，忽略旧全局模式；聊天、模型选择、设置和定时任务均不显示模式切换或全自动警示条。
   - 一方 `host/` 工具保持直出；当外部工具（MCP / dex 插件 / 脚本）超过 64 个时，宿主自动通过 `host/tool_search` 与 `host/tool_call` 按需检索调用，避免工具列表撑爆上下文。
3. **现代 AI 阅读流与实时交互舞台（`LazyColumn`）**
   - 默认阅读列居中，最大宽度 820 dp。新一轮提问前留 24 dp，同一轮和连续提问之间留 8 dp，相邻过程行不额外留白。紧凑主题下分别为 16、4、0 dp。
   - **用户消息**右对齐，气泡宽度不超过阅读列的 82% 和 560 dp。图片位于气泡上方，作者身份仅保留在无障碍语义中。轻点用户气泡或助手最终回复显示发送时间，再点或等待三秒收起。旧消息缺少记录时提示「未记录发送时间」。
   - **消息操作**：长按正文可复制或选取文字。本地会话中，用户消息可「编辑重发」，从该轮创建新会话，保留附件和原会话历史；助手回复对应「重新生成」。纯图片消息单独保留菜单。
   - **助手回复**默认直接展示 Markdown 和 LaTeX。角色对话、生成中或历史模型与当前模型不同时保留身份提示。操作放在正文下方，代码块和表格可独立横滑。
   - **按轮次组织的聊天时间线**
     - 第一段非空回复出现时，本轮已结束的说明、思考和调用收成一行摘要，标明失败次数。即使步骤分布在插件预览、生成图片或子任务两侧，也按原顺序展开。独立卡片、图注和需要确认的操作保留原位。搜索定位时直接显示命中内容。流式输出结束到回复保存之间保留折叠或手动展开状态；新的调用、思考、用户插话或中断会结束这一状态。
     - 普通聊天和接入宿主会话页的插件（如 HAPI、PC Agents）共用单行工具步骤。展开后才显示参数、输出、插件详情和检查入口。自定义正文仍由匹配的插件展示。插件完全自行绘制的旧会话页由插件控制。
     - 远程会话仅在本轮有非空回复时收起已结束的连续操作。运行中和状态未知的步骤、通知和审批保持可见。失败数显示在摘要里。
     - 普通调用失败、超时或被拒绝时，名称、状态和简短原因共用一行。展开后可查看耗时与原始诊断。授权入口、待处理操作和写入结果不确定的警告保持可见。
     - 截取屏幕、观察和局部放大共用单行步骤，进度百分比和名称同行。展开步骤才读取当前会话对应的截图，可点击放大查看。
     - 快捷助理浮窗默认收起进行中的多步操作和实时思考，当前工具名和已有的百分比同行。点击可展开，回复出现时收起已结束的步骤。审批、待输入、恢复和异常提示仍会展开。普通聊天即使在窄屏下也保留进行中的步骤。
     - 普通聊天的实时思考显示最近三行，点击可阅读和选择全文。单段思考完成后显示去掉 Markdown 标记的首行。思考和工具使用相同的 32 dp 行高、箭头与按压反馈。
     - 同一次运行中，连续三次及以上安全完成的同类工具调用才合并。运行中保留最近三行，较早的安全步骤可展开。失败和暂停时默认展开，待审批、输入和恢复操作保持可见。
     - 复制、朗读和重新生成只跟随本轮最后一条正文。用量脚注仅使用最新一轮实际可用的数据，空间不足时依次省略输出量与速度，点击仍可查看详情。
   - **聊天内实时可视化舞台**：
     - 后台虚拟屏运行时，在聊天中提供可折叠的交互式预览，支持点按和滑动。交给用户时优先迁移任务；若只能重新打开应用，不能保证回到原页面。
     - 交互会话成功操控主屏后，待排队消息和目标续跑都结束，再尝试回到原对话。只截图、虚拟屏操作、已交给用户、结果不明、暂停或无人值守时不自动跳转。锁屏、切换会话和系统后台限制也可能阻止返回。见[屏幕与虚拟屏](SCREEN_TOOLS.md)。
     - 共享浏览器自动化运行时，提供**实时视觉舞台**（页面实时预览、操作反馈提示、三态停靠与前台手动接管浮层）。
   - **统一等待与诊断恢复体验**：
     - 后台进程/定时器唤醒与零 Token 条件轮询统一汇聚到简洁的等待横幅（`ChatWaitingBanner`）；
     - 运行报错、网络中断与上下文/内存超限（含 3 层上下文窗口自动识别与覆盖、`MEMORY_BUDGET` 精确诊断、非破坏性手动压缩与断点续跑）收敛为统一的可折叠诊断与恢复卡片，支持一键复制报错并继续对话。
   - **全会话目录大纲**：右下角悬浮目录按钮支持按轮次快速浏览整段会话，点击即可跨分页直达对应消息并短暂高亮定位。
   - **空会话欢迎页**：未配置时提供连接服务商或选择可用模型的入口；常规高度且模型可用时，Miuix 显示分时问候与可展开的快捷提问，Material 3 直接展示双列快捷提问。开始编辑或添加附件后收起快捷提问。
   - **探头团子**：欢迎页、左侧栏和关于页的团子会间歇地歪头、眨眼、四处看看或伸懒腰。轻点可以逗它弹跳、单眼眨眼或摇摆。动作只改变团子绘制，不移动按钮和文字；左栏收起、页面离开、应用暂停或系统动画关闭时停下。历史回复和嵌在按钮中的小团子不播放待机动作。
4. **悬浮整合输入栏与语音听写（兼顾竖屏、横屏与分屏）**
   - 已选待发送图片/文档缩略图条紧贴输入框内顶部展示（可单张移除）；
   - 输入框上行留给文字，下行左侧是 `+` 附件和工具菜单及「模型名 · 强度」入口，右侧是语音与发送。窄屏优先保留操作按钮，模型名过长时省略，空间不足时可在模型面板查看思考强度。通常从右栏查看上下文用量，达到 75% 或正在压缩时在常规高度的输入栏显示用量环。
   - **运行中操作**：普通生成时显示停止键。主屏操控或目标执行时优先显示对应的暂停操作，停止可通过主屏任务菜单、目标详情或 `/stop` 触发。本地会话生成中输入新的正文或添加附件后，另有「发送补充消息」按钮，不用先停掉任务。
   - **对话目标**与输入框共用固定底座。目标条直接贴住输入框上沿，两侧各收窄 14 dp；顶部圆角取 `Corner.TILE`，底边平直，不再悬浮成独立卡片。左侧是靶心、状态与单行摘要；窄屏或大字号时状态与摘要分两行。宽屏运行时可显示当前轮次耗时，不将它冒充目标总耗时。右侧从左到右为删除、暂停或继续、编辑，图标轻量，点击区域至少 48 dp。
   - 点目标文字查看清单、执行详情与验收依据。删除需要确认，编辑已暂停目标时保留暂停状态。进行中的目标可单独暂停，继续调用模型前确认轮次和费用。遇到审批、结果不明或未解决的恢复点，先处理原操作。
   - **输入预测**默认关闭，在「设置 → 输入预测」主动开启并明示额外模型请求和费用。新完成的前台普通/项目对话且草稿为空时才预测；空格、长按菜单或辅助功能操作只填草稿，不自动发送。预测模型、思考强度与对话绑定分开。离场、换会话、输入或关闭时取消请求，缓存按会话、完成轮次、模型和配置隔离。详见[输入预测](INPUT_PREDICTION.md)。
   - **快捷命令**从主聊天 `+` →「命令」打开，点面板右上角关闭。手动打开时列出可用命令，不按原草稿筛选。即使草稿以斜杠开头，手动设置目标、压缩历史也会保留原文和附件。也可直接输入 `/` 或 `／` 搜索内置命令、插件命令和已启用的技能。输入 `/goal 目标内容` 可预填目标，填写验收条件后选择保存或确认执行。已有目标时先确认替换。`/model` 切换模型，`/status` 查看用量，`/compact` 确认后压缩历史。还支持 `/new`、`/memory`、`/skills`、`/browser`、`/terminal`、`/settings`、`/export` 和运行中的 `/stop`。选技能只起草提示，不自动发送。硬件键盘可用方向键选择、回车或 Tab 确认、Esc 收起。
   - 主聊天也识别简繁中文命令。输入 `/目标 核对交付` 或 `／目標 核對交付` 会打开目标编辑窗。还可输入 `/模型`、`/状态`、`/压缩`、`/新对话`、`/记忆`、`/技能`、`/浏览器`、`/终端`、`/设置`、`/导出` 和 `/停止`。输入一部分会显示候选，完整命令沿用英文命令的可用条件和确认步骤。插件和技能不会覆盖同名内置命令。
   - 在句首、空格或中文标点后输入 @ 或 ＠ 即可查找引用。路径含空格时，用 @" 开头。确认后只替换光标前的引用词，保留后文，光标留在原处。点关闭或按 Esc 可收起候选。
   - 输入 @ 后选择 MCP。点服务名可引用整个服务，点工具数量可查看工具名称和简短说明。输入 @mcp:服务名/工具名 可直接筛选。候选只来自本机尚未过期的工具目录，选择和确认时会核对服务与工具是否仍然可用。工具说明仅供本机查看，默认摘录包含服务名称、编号和所选工具的标识。确认只会将编辑后的文字附到草稿，不会触发调用或更改授权。
   - **插话和待发列表**：生成中可选「插话」或「排队发送」。插话不会中断当前请求或工具；符合条件的纯文本可在工具批次结束、下一次请求前接入，否则优先等待本轮正常完成。普通排队依次发送，可编辑、调整顺序、撤回或暂停。遇到停止、审批或结果不明时保留待发内容，先核对再继续。详见[聊天协议](PROTOCOL.md)。
   - **听写**：轻点麦克风开始或停止，长按松手确认、上滑取消。本地聊天未开启插入前预览时，可在编辑或发送前还原最近一次自动校对的听写；远程会话校对有变更时先预览。详见[语音转写](VOICE_TRANSCRIPTION.md)。
   - 从历史图片预览中点「加入草稿」可继续提问，保留已输入的文字和其他附件。快捷入口自动发送只提交本次文字，普通唤起追加文字。跨会话回调不得修改新会话的输入内容。
   - 输入或附件变更停顿 500 毫秒后，只保存当前会话有变化的草稿；切换会话或离开聊天页时立即补存。主窗口和快捷提问共享草稿，发送回执只清除已提交的内容。
   - 旋转、横屏与分屏时优先保留消息列表和输入操作，按会话恢复文字、图片和文档。

### 3.2 会话侧栏、对话详情与快捷切换

1. **侧栏、分组与任务时间线**
   - 窗口宽度小于 600 dp 时，右滑展开左侧会话列表，左滑展开右侧对话详情。侧栏沿用左栏的联动推移，展开多少就把整个聊天页推开多少，顶栏、消息和输入框一起移动，保持原宽。遮罩仅覆盖露出的聊天区。两栏共用圆角与回弹动画，宽度取窗口的 84%，上限 340 dp，至少留出 56 dp 可点按收起。拖动中途可反向收回。
   - 达到 600 dp 后改为并排布局，每栏宽度取窗口的 42%，上限 308 dp。中间聊天区至少保留 348 dp，空间不足时打开详情会暂时收起左栏，关闭详情后恢复。达到 964 dp 后可以同时展开两栏。
   - **对话详情**分为轨迹、概览和任务。标签下方的指示线随选择滑动。轨迹显示轮次编号与最多两行用户提问。概览包含上下文与用量、项目文件或工作区，有异常回复时才显示记录。任务页优先显示等待事项、尚未解决的异常、对话目标和多智能体工作台。已有历史时可从「运行记录」或异常行打开完整时间线。重试成功只清除同一任务的异常提示。
   - 左栏顶部提供新建对话和可配置的快捷入口，底部固定搜索与设置。快捷入口直接在侧栏底色上显示图标和文字，保留至少 48dp 的点击区域和按压反馈。入口按标签和数字提示的实际宽度排列，大字号或空间不足时改为单列。运行中的会话优先展示，其余会话按分组、置顶与日期排列。不再显示冗余的「对话历史」标题；每条会话只显示单行标题（不展示最新消息摘要），超出宽度时用省略号。蓝色实心点表示运行，绿色圆环表示监控，橙色感叹号表示等待处理。读屏保留完整标题和状态。
   - **用户分组**用打开和合上的文件夹区分状态。默认展开，`DrawerGroupPreferences` 按分组 ID 将折叠集合写入本机偏好。改名、重建侧栏和应用重启保留状态。搜索和多选临时显示匹配的会话，不写入偏好。长按或从菜单进入批量移动。
   - **任务时间线**每个任务一行。绑定分组的时间线放在组内，即使组里没有普通对话也可显示。未绑定的时间线放在「定时任务 · N」，默认收起，搜索时展开匹配项。此内置区域与宽屏侧栏使用 `rememberSaveable`，不写入用户分组的折叠集合。
   - **归档预览**显示任务名称、时间线和「收入对话」操作。打开预览不挤占普通对话列表，发送追问或主动收入后才在列表中显示。详见[自动化指南](AUTOMATION.md)。
2. **模型选择面板**
   - 只显示可用的思考强度和按服务商分组的对话模型。超过六个模型时可搜索，快捷提问可以跟随对话模型。切换不发送或清空草稿。
   - 切到可调模型时面板保持打开，按生效模型更新档位。选定无可调档位的模型后直接收起，按钮只显示模型名。默认沿用模型设置，「关闭」仅在模型明确提供该档位时出现。
   - 人设与角色从顶栏进入；上下文在会话详情查看，服务商和订阅用量在设置中管理。

### 3.3 全屏设置中心（`SettingsScreen`）

设置中心支持英文、简体中文、繁体中文的静态标题、分组名和搜索别名。多个关键词需全部命中；设备权限可定位到分区。静态搜索不索引用户填写的值、密钥或会话内容。更换界面风格再返回时保留搜索词和页面栈。

#### 页面与窗口的布局规则

- `settingsContentInset()` 将宽屏居中留白和每侧 16 dp 合并。阅读区上限 840 dp，`settingsPagePadding()` 顶部 4 dp、底部 24 dp，分组之间 12 dp。按当前窗格的可用尺寸布局；宽度 ≥ 600 dp 或高度 < 480 dp 时使用紧凑顶栏。列表视口铺满可用宽度，表单、搜索与标题对齐。
- 标题与正文共享滚动行为，每个滚动区域只施加一次越界效果。系统栏、刘海、键盘和自定义底栏各计一次；同一边从相同原点测得的遮挡取最大值。窄屏检查长标题换行、按钮可达和列表末项不被遮挡。
- 互斥设置按内容选择单选行、分段选择或目录。用 `SettingsRadioGroup` 或 `Modifier.selectableGroup()` 标出同一组；筛选类别和实际选择分组，试听、编辑、开关各自保留可访问的操作。只在需要时展开高级参数，不折叠错误和风险确认。
- 分组标题与空状态只保留一处。列表摘要补充状态或范围，避免复述标题。刷新操作使用带读屏说明的图标。服务商列表为空时由空状态提供添加操作，有内容后移到顶栏。
- `ThetaBottomSheet` 宽度上限 640 dp。水平内边距默认取 Miuix 的 `pageInset`（16 dp）或 Material 3 的 20 dp，聊天模型和身份面板显式使用 20 dp。内容不要重复加外层边距；SDK 沿用独立约定。Miuix 同窗口弹层与 Material 3 独立窗口要分别检查焦点、返回和取图。
- 确认框先为按钮留空间，长消息独立滚动。Miuix 双按钮和语音试听根据翻译后的实际宽度切换横排或纵排。取消、危险操作与禁用状态分别保留。
- 标签切换复用 `ThetaTabContent`。过渡期间只有当前页接收点击、焦点和辅助功能操作，退出页的窗口立即释放。整行开关由行处理触觉、选中状态和回调，内部指示器只负责显示。

#### 逐项检查入口

下表给出按功能复查页面和窗口的路径。设置路由、同一页面下的编辑状态、独立窗口和系统入口分开检查。截图覆盖与源码检查的范围不同，涉及授权、实际安装和恢复的流程需要使用隔离数据验证。

| 区域 | 页面和窗口 | 着重检查 |
| --- | --- | --- |
| 聊天与会话 | 欢迎页、对话、历史检索、左右侧栏、详情三页、会话操作、重命名、单删与批量删除、快捷键 | 推移距离与手势、阅读列、气泡、时间线、审批与恢复、末条回复操作 |
| 输入与阅读 | 附件、图片预览、模型与人设、推理力度、上下文、大纲、来源、性能、朗读失败、语音按住与取消 | 键盘上沿、锚点、选字、展开、复制和返回 |
| 项目与执行 | 分组切换、管理、命名、移动、删除、项目编辑、目录与指南、目标及确认、子任务看板与详情、排队、等待、归档与清空 | 空列表、长名称、禁用、不可逆操作和多级返回 |
| 设置入口 | 搜索、外观、显示字号、强调色、语言、会话标题、关于 | 分组、空搜索、双主题、窄屏大字、横屏与平板 |
| 模型与计费 | 服务商目录、预设、自定义、连接与高级参数、模型导入、筛选、编辑与删除、用量区间、参考价与清空 | 唯一添加入口、长标签、保存可用性与确认范围 |
| 角色与记忆 | 角色库、导入导出、编辑、放弃与删除、故事、世界书、助手人设、技能、子代理、提案、画像、记忆分类、编辑与预览 | 切页焦点、草稿、空状态、回退与审批 |
| 定时任务 | 列表、详情、新建、模板、编辑、时间与日期、人设、分组、历史、笔记、工具、运行条件、归档与恢复 | 选择器、时间线、失败提示和删除确认 |
| 连接与权限 | MCP 列表与编辑、调用记录、远程互联、工具授权与撤销、设备权限分项和目录、后台运行、通知、无障碍、虚拟屏 | 系统跳转、返回刷新、风险提示与授权状态 |
| 文件与运行环境 | 工作区、项目文件、创建、导出、文件差异、共享目录、终端会话、新建与重跑、Linux 安装和移除 | 长路径、列表滚动、路径显示、编辑与确认操作 |
| 媒体与浏览器 | 生图设置、画廊、全屏预览与删除、语音配置与试听、联网搜索、浏览器舞台、接管、查找和清除数据 | 窄屏折行、预览关闭、键盘避让与空页滚动 |
| 扩展与插件 | 已安装、发现、来源、详情、插件数据、诊断、脚本编辑与试运行、导入类型、各类安装确认、回滚、卸载、恢复、插件设置与 SDK 窗口 | 来源、签名、权限与数据风险完整可读，宿主保留确认控制 |
| 独立入口 | 快捷提问、分享与助手入口、桌面组件、快捷磁贴、悬浮球与快捷工作流、进度与结果浮窗、预览面板、备份与独立恢复页 | 窗口宽度、系统安全区、输入法、大字按钮和状态播报 |

下表按 [SettingsIndex.kt](../app/src/main/kotlin/io/github/bytejuno/thetacore/settings/SettingsIndex.kt) 的顺序列出 **8 组、26 个静态入口**。名称取自简体中文资源。[SettingsDestination](../app/src/main/kotlin/io/github/bytejuno/thetacore/settings/SettingsNavigation.kt) 另有 `CHAT`（聊天）、`HOME`（设置首页）、`PERSONAS`（助手人设）、`TOOLS`（授权和规则）、`BACKGROUND`（后台分区），合计 31 个目的地。后三者是具体入口或共享页面的另一种打开方式，不要在首页重复加行。

| 一级分组 | 设置项 | 目的地 | 页面与关键行为 |
| --- | --- | --- | --- |
| 模型服务商 | 服务商与模型 | `PROVIDERS` | 默认绑定、连接与模型编辑、社区目录导入、[ChatGPT 账号授权与用量管理](CHATGPT_PLAN.md) |
| | 用量统计 | `USAGE` | 区间、账本和费用估算。按服务商与模型定位价格草稿，切换参考价不自动保存，清空另行确认 |
| 对话与记忆 | 会话标题 | `CHAT_TITLES` | 自动标题开关、生成策略、长度、模型与推理选项 |
| | 输入预测 | `INPUT_PREDICTION` | 默认关闭、额外请求与费用提示、独立模型与思考强度、[接受草稿及取消规则](INPUT_PREDICTION.md) |
| | 长期记忆 | `MEMORY` | 情景记忆、核心画像与历史、智能维护、[关注主题与研究笔记](FOCUS_BRIEFINGS.md)。全量清空收在智能维护，导出笔记到工作区需确认 |
| 扩展 | 技能管理 | `SKILLS` | 按来源查看技能、刷新、区分加载失败与空目录；通过扩展与插件管理来源 |
| | MCP 连接 | `MCP` | 连接、预设、认证与工具调用记录；区分调用外部与本机收到的请求，不记录参数和返回内容 |
| | 子代理 | `SUBAGENTS` | 模型、推理、并发与步数、只读执行和历史继承，详见[上下文与目录](CONTEXT_AND_CATALOG.md) |
| | 角色与人设 | `CHARACTERS` | 角色库、故事、世界书、[跨故事记忆](CHARACTER_MEMORY.md) 与助手人设；从聊天顶栏可直达相应页签 |
| | 定时任务 | `AUTOMATION` | [时间或事件触发](AUTOMATION.md)、运行条件、工具、试运行、时间线、归档与续聊 |
| | 扩展与插件 | `PLUGINS` | 已安装、插件市场、导入与安装确认、诊断和脚本工作台 |
| 工具 | 工具权限 | `SAFETY` | 进入授权和规则管理，单项或批量撤销，按工具设置询问或禁用 |
| | 联网搜索 | `WEB_SEARCH` | [搜索与网页读取](WEB_PROFILES.md) 分开配置，支持自定义请求和响应映射 |
| | 生图设置 | `IMAGE_GENERATION` | 按[模型能力](IMAGE_SERVICES.md)显示宽高比、分辨率和参考图选项；无模型时引导配置 |
| | 生图画廊 | `GALLERY` | 跨会话筛选、全屏预览、分享与删除确认 |
| | 运行环境与浏览器 | `HOST_CAPABILITIES` | [Linux 环境](LINUX_PROFILES.md)、目录与[共享浏览器](BROWSER_CONTROLS.md) |
| | 工作区 | `WORKSPACE` | 浏览、搜索、新建、导入导出、预览和变更对比 |
| | 终端 | `TERMINAL` | [终端会话](TERMINAL.md)、后台进程、起始目录与共享文件夹；目录选择、启用、编辑彼此独立 |
| 通用 | 外观与主题 | `APPEARANCE` | 风格、明暗、色板、显示与字号、模糊、主题包、返回手势和预览 |
| | 应用语言 | `LANGUAGE` | 跟随系统、简体中文、繁體中文、English 和可用语言包 |
| | 语音与朗读 | `VOICE` | [听写与校对](VOICE_TRANSCRIPTION.md)、[朗读](VOICE_READING.md)、[录音存储](SPEECH_OSS.md)。Gemini、MiniMax 可按账号加载音色，分类、选择、试听和保存分开 |
| | 备份与迁移 | `BACKUP` | 范围选择、导出、预览、恢复确认和自动备份 |
| 系统助手 | 悬浮助手 | `FLOATING_PROGRESS` | [悬浮球、快捷工作流和唤醒入口](QUICK_ENTRY.md)、进度预览和通知 |
| | 外部控制与远程互联 | `REMOTE_CONTROL` | HTTP、SSE、内置 MCP 服务端与调用记录；与外部 MCP 连接分开 |
| 安全与权限 | 设备权限 | `DEVICE_PERMISSIONS` | 后台诊断、通知、闹钟、屏幕、无障碍和虚拟屏等分区；从系统设置返回刷新状态 |
| 关于 | 关于 Theta | `ABOUT` | 版本、构建信息、复制与检查更新 |

**插件设置** 是动态分组，不计入静态入口。正常模式下，已启用插件的 `SettingsPage.showInHostSettings` 为真时可挂载；按页面标题、插件名、插件 ID 或页面摘要检索。故障恢复模式不加载这些入口。

### 3.4 扩展与插件页（`PluginsScreen`）

「扩展与插件」使用宿主设置页的导航、双主题和动效。主视图分为「已安装」和「插件市场」。

1. **视觉与信息层级**
   - **已安装**。全部、代码、数据、脚本共用无边框图标、名称、版本、状态和独立开关。窄屏和大字号时操作移到下一行。仅有一个可用设置页时直接打开，管理操作收进更多菜单。数据插件点开查看内容，脚本点开显示管理工具。已安装列表和设置目录省略介绍，设置搜索仍可匹配摘要。
   - **插件市场**。点击图标或名称查看本地化介绍、作者、审核信息、源码与反馈入口。列表和介绍都能发起安装或更新。索引只有一种类型时隐藏分类筛选，多种类型时只列出实际存在的类型。
   - **安装确认**。宿主统一展示来源、版本、权限与关键风险，底部固定取消和确认按钮。长内容可滚动，技术详情按需展开。来源标识跟随签名索引实际所属的源。离线缓存只供查看。
   - **管理**。右上角集中提供本地导入、环境与 Hook、清理操作。环境页提供无障碍、Shizuku、Root、LSPosed 状态与 Hook 日志。常规列表只在插件需要处理时提示相关异常，安全恢复、撤回和重启提醒始终独立于分类。
   - **脚本工作台**。管理脚本 ZIP 包与本地单文件脚本，提供编辑器、启停开关与「让 AI 帮我写脚本」入口。
   - **动效**。管理菜单、诊断区和技术详情复用全局按压及展开动画，关闭时立即停止接收操作。插件页面切换只保留新页面的交互，离场时释放原页面。

2. **S1/S2 自动化回归脚本兼容性红线（强制遵守）**
   - 保留 `scripts/emulator-test.py`、`scripts/lifecycle-acceptance.py` 和受保护的 `scripts/verify-signatures.sh` 的验收目标。设备验收需要分别验证入口、启停、卸载、回滚、签名与更新。模拟数据和渲染测试不能代替设备验收。
   - 进入默认的 `All` 列表后，以 `Extensions and plugins` 和 `Manage` 同时出现作为到达条件。恢复启动 `--ez skip_plugins true` 仍需直达恢复界面。列表必须可滚动，空状态可达。
   - `Manage` 菜单包含 `Import code APK` 和 `Import data ZIP`。启停开关通过包含动作及插件名的无障碍名称定位。单一设置页和已启用的数据内容通过插件行进入，卸载和回滚通过对应插件的更多菜单进入。每个操作都必须唯一可定位，避免重复匹配、误操作或把不可见当作已移除。
   - 安装与更新必须核对插件身份、版本、签名指纹或文件摘要及授权提示。身份信息分行展示，指纹可从技术详情展开。保留确认、卸载、删除数据和回滚操作的明确文案与独立确认。旧设备脚本若仍依赖单行标题或独立操作文本，须先适配并复验，禁止跳过签名或生命周期检查。

---

## 4. 已落地的插件 UI 扩展体系（L1 – L3 与 `sdk.ui`）

基础 UI 与插件 UI 生态（原 UI-1 ~ UI-5 全部阶段）均已落地：

### 4.1 L1 · 数据插件零代码主题皮肤包（`themes/<id>.json`）
- 数据插件可在 `themes/<id>.json` 提供纯声明式配色、圆角缩放（`0.5..1.5`）与消息风格（`"editorial" | "bubble" | "compact"`），完整格式见 [PLUGIN_THEMES.md](PLUGIN_THEMES.md)。
- 主题包在浅色、深色下都要满足规定文字组合的 4.5:1 对比度，禁止覆盖安全与错误色。无效主题单独排除；已选主题不可用时清除失效选择、关闭壁纸取色并回到已保存的内置色板，不重置界面风格、明暗或字号。

### 4.2 L2 & L3 · SDK API Level 2 扩展点与 `sdk.ui` 共享组件契约
- 遵循 [DESIGN.md](DESIGN.md) §8 二进制兼容约定开放以下 UI 扩展能力（详见 [PLUGIN_API.md](PLUGIN_API.md)）：
  - **`io.github.bytejuno.thetacore.sdk.ui`（`ThetaUi` / `ThetaUiKit`）**：宿主注入 20+ 共享设置与交互组件（`ThetaSettingsPage`、`ThetaCard`、`ThetaSwitchRow`、`ThetaDialog`、`ThetaBottomSheet` 等），在宿主内自动匹配 Miuix 液态玻璃或 Material 3 外观与用户主题设置，脱离宿主时自动回退至 `FallbackThetaUiKit`；
  - **`SettingsPage` 一级设置挂载**：通过 `summary` 与 `showInHostSettings = true` 自动挂载到宿主设置首页“插件设置”并支持搜索；
  - **`SlashCommand` / `ComposerAction` / `MessagePartRenderer`**：向输入栏与消息流注册斜杠命令、快捷动作和自定义消息/工具结果卡片渲染器；
  - **`ChatSurface`**：允许 dex 插件按优先级替换主聊天界面；进入安全模式或触发连续崩溃保护时冷启动自动回退内置 `DefaultChatSurface` 并隔离嫌疑插件。

---

## 5. 演进里程碑记录

- **UI-1（已落地）**：主题 Token 体系、`ChatUiSnapshot`/`ChatUiActions` 抽象、按轮次展示的聊天阅读流、联动侧滑抽屉与模型/身份底部面板。
- **UI-2（已落地）**：全屏设置中心、三种内置语言的标题搜索和动态插件设置入口。
- **UI-3（已落地）**：扩展与插件页改版（智能导入 + 多源市场发现页 + 独立详情页 + 混合 Hook 状态 + 脚本工作台 + S1/S2 验收红线）。
- **UI-4（已落地）**：L1 `themes/*.json` 数据插件主题皮肤包与 `samples/official-themes` 官方主题。
- **UI-5（已落地）**：SDK API Level 2 的 `MessagePartRenderer`、`ComposerAction`、`SlashCommand`、`ChatSurface` 与 `sdk.ui` 共享组件。
- **双风格逐页复核**：[审计与对照图](refactoring/miuix-page-audit.md)记录设置路由、详情、主题切换、聊天双入口和账号音色目录。后续变更按本文开头的检查流程更新，保留历史截图的构建标识。

[setup]: https://github.com/compose-miuix-ui/miuix-skills/blob/ff8d29ab6252c474e9cb3d8335bc7c1f84c98b9e/skills/miuix/references/setup.md
[theme]: https://github.com/compose-miuix-ui/miuix-skills/blob/ff8d29ab6252c474e9cb3d8335bc7c1f84c98b9e/skills/miuix/references/theme.md
[blur]: https://github.com/compose-miuix-ui/miuix-skills/blob/ff8d29ab6252c474e9cb3d8335bc7c1f84c98b9e/skills/miuix/references/blur.md
[surfaces]: https://github.com/compose-miuix-ui/miuix-skills/blob/ff8d29ab6252c474e9cb3d8335bc7c1f84c98b9e/skills/miuix/references/surfaces.md
[navigation]: https://github.com/compose-miuix-ui/miuix-skills/blob/ff8d29ab6252c474e9cb3d8335bc7c1f84c98b9e/skills/miuix/references/navigation.md
[layout]: https://github.com/compose-miuix-ui/miuix-skills/blob/ff8d29ab6252c474e9cb3d8335bc7c1f84c98b9e/skills/miuix/references/layout.md
[groups]: https://github.com/compose-miuix-ui/miuix-skills/blob/ff8d29ab6252c474e9cb3d8335bc7c1f84c98b9e/skills/miuix/references/groups.md
[preferences]: https://github.com/compose-miuix-ui/miuix-skills/blob/ff8d29ab6252c474e9cb3d8335bc7c1f84c98b9e/skills/miuix/references/preferences.md
[optional]: https://github.com/compose-miuix-ui/miuix-skills/blob/ff8d29ab6252c474e9cb3d8335bc7c1f84c98b9e/skills/miuix/references/optional.md
[overlays]: https://github.com/compose-miuix-ui/miuix-skills/blob/ff8d29ab6252c474e9cb3d8335bc7c1f84c98b9e/skills/miuix/references/overlays.md
[verify]: https://github.com/compose-miuix-ui/miuix-skills/blob/ff8d29ab6252c474e9cb3d8335bc7c1f84c98b9e/skills/miuix/references/verify.md
