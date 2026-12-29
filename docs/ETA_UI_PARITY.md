# Theta 与 Mangi-11/Eta 页面对应表

对照 [Mangi-11/Eta 的 AppRoute.kt](https://github.com/Mangi-11/Eta/blob/114ef8bd37534a30023d1cf698df48eb69abbb5a/app/src/main/kotlin/io/github/mangi/eta/ui/navigation/AppRoute.kt) 中的 44 个路由。表中列出 Theta 的实际入口、共享布局和功能差异。单独的路由可以对应 Theta 的页签、面板或设置项。此表记录设计对应关系，截图与功能测试需要分别验证。

默认 Miuix 使用可折叠玻璃顶栏、连续偏好列表和自适应分段选择。Material 3 沿用自己的分组形状和图标。两者共用导航、表单状态、授权与数据存储。视觉规范见 [UI 设计](UI_DESIGN.md)。

| Eta 路由 | Theta 入口或能力 | 实现与差异 |
| --- | --- | --- |
| Home | 聊天首页 | 分时问候、居中团子、折叠快捷提问和限宽输入栏。保留模型连接引导，项目和角色有独立开场。没有接入 Quiet Desk 留笺。 |
| Browser | 内置浏览器 | 以聊天内浏览器舞台和接管浮层承载，设置入口在运行环境与浏览器，保留接管确认。 |
| Terminal | 终端 | 启动表单、共享文件夹和会话列表。会话目录使用分段筛选和连续列表，输出区域保持等宽字体。 |
| Tools | 工具权限 | 从权限页进入授权和规则管理，按全部、已有授权和自定义规则筛选。展开后修改风险和询问选项。 |
| WebToolsSettings | 联网搜索 | 搜索后端连续单选组，选中的后端决定下方配置表单。 |
| ImageGenSettings | 生图设置 | 模型连续选择，服务商管理单独一组，比例预览和分辨率沿用选项卡片。 |
| ImageGenGallery | 图片画廊 | 搜索与摘要、两至四列缩略图、空状态配置入口。预览和删除单独确认。 |
| Skills | 技能 | 技能说明按来源和名称排列，插件管理保留独立入口。插件负责启停。 |
| ScheduledTasks | 定时任务 | 状态筛选和任务卡片使用统一边距，空状态支持新建和模板。 |
| ScheduledTaskDetail | 任务详情 | 任务概览、控制、历史和笔记由任务中心承载，采用折叠顶栏和分组卡片。 |
| ScheduledTaskEditor | 任务编辑 | 全屏编辑页，按计划、事件、工具和运行条件分组，保留时间和日期选择器。 |
| Subagents | 子智能体 | 全屏设置页，模型选择、推理及并发和步数限制分组。 |
| ConversationTitleSettings | 自动标题 | 开关、模型和标题长度选择按卡片组织。 |
| AssistantOverlaySettings | 悬浮助手 | 悬浮入口、快捷工作流与进度显示共用设置容器，保留系统权限跳转。 |
| Characters | 角色库 | 搜索、收藏与两至四列角色卡，Miuix 使用 2∶3 封面。无头像时显示首字或默认图标。 |
| CharacterDetail | 角色详情 | 从角色卡进入现有角色详情与故事操作，保留收藏和新会话入口。 |
| CharacterEditor | 角色编辑 | 沿用角色编辑器、头像选择和世界书表单，保存与放弃修改仍独立处理。 |
| CharacterPersona | 助手人设 | 由角色与人设页的第二个页签承载。 |
| CharacterMemory | 角色记忆 | 角色上下文沿用故事和世界书编辑。没有独立的同名记忆管理页，不与全局记忆混用。 |
| Permissions | 设备权限 | 按日常权限和设备控制分组，详情内显示状态、操作与系统跳转。 |
| SystemEnhance | 系统增强 | 整合在设备权限与后台诊断，保留无障碍增强、Root 和虚拟屏的独立授权。 |
| Settings | 设置 | 八个静态分组、双语搜索和动态插件入口，Miuix 常规行不放前导图标。 |
| AppearanceSettings | 外观与主题 | 在统一设置页展示预览、界面风格、缩放、深浅模式、配色及插件主题。 |
| SpeechSettings | 语音与朗读 | 输入和朗读入口置顶，保留朗读开关、语速、试音和唤醒设置。 |
| SpeechRecognition | 语音识别 | 独立全屏引擎编辑。听写测试在同一导航层内返回，保留未提交的引擎选项。 |
| SpeechSynthesis | 语音合成 | 独立全屏引擎编辑，音色搜索、试听和保存分开。 |
| SpeechOss | 语音 OSS | 在语音设置中单独配置[录音对象存储](SPEECH_OSS.md)，导入文件时确认整段转写。 |
| DataBackup | 备份与迁移 | 按范围选择、导出、自动备份与恢复分组，导入保留预览和确认。 |
| Memory | 长期记忆 | 情景记忆、核心画像与智能维护三个页签。开关和聊天预览共用，搜索和分页状态独立保留。 |
| LinuxEnvironment | 运行环境 | 在运行环境与浏览器中分组显示运行模式、发行版、工具检查和目录信息。 |
| LocalMagpie | 本地 Magpie | 在新增服务商页打开 Magpie 插件的网关设置。未安装或不可用时引导至插件管理。Root、Linux 和远程网关均由插件管理。 |
| SharedFolders | 共享文件夹 | 从终端的共享文件夹入口打开管理面板，保留已有的授权选择流程。 |
| Workspace | 工作区 | 目录搜索、文件操作栏、空状态和按路径加载的连续文件行。 |
| LinuxFiles | Linux 文件 | 已有文件操作通过工作区和终端承载，没有按发行版浏览任意路径的独立文件页。 |
| ModelProviders | 模型服务商 | 默认绑定与已配置服务商分组，使用小尺寸品牌标识和添加空状态。 |
| CommunityCatalog | 社区目录 | 添加服务商时展示内置预设和插件模板，未连接 Eta 社区目录。 |
| CommunityCatalogProvider | 社区服务商 | 从预设或模板进入 Theta 的连接编辑表单，无独立的远程社区详情。 |
| McpServers | MCP 连接 | 调用记录入口、连续连接组、空状态和预设组。 |
| McpServerDetail | MCP 详情 | 连接配置和认证编辑共用全屏表单，列表保留启用与登录操作。 |
| McpServerHost | MCP 服务端 | 整合在外部控制与互联，保留本机服务和局域网开关。 |
| McpServerCalls | MCP 调用记录 | 方向、筛选和按调用标识加载的连续列表。 |
| ModelProviderDetail | 服务商详情 | 连接和模型使用分段选择，保留可用性检查、密钥遮罩和保存校验。 |
| ModelProviderNew | 新增服务商 | 按类型列出预设、插件模板和自定义连接，选择后复用详情表单。 |
| ModelEditor | 模型编辑 | 由服务商模型页及模型编辑面板承载，保留协议参数和默认模型绑定。 |
