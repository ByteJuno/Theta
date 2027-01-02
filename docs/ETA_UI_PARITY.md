# Theta 与 Mangi-11/Eta 页面对应表

对照 [Mangi-11/Eta v4.0.7 的 AppRoute.kt](https://github.com/Mangi-11/Eta/blob/596ac1f29ce6769d47717903fa95215dadd94333/app/src/main/kotlin/io/github/mangi/eta/ui/navigation/AppRoute.kt) 中的 44 个路由。表中列出 Theta 的实际入口、共享布局和功能差异。单独的路由可以对应 Theta 的页签、面板或设置项。此表记录设计对应关系，截图与功能测试需要分别验证。

这里只比较功能路径，不把 Eta 的 44 个路由当作 Theta 的页面清单或设计规范。后续设计、实现与评审按 [Theta UI 规范](UI_DESIGN.md)使用 [Miuix Skill](https://github.com/compose-miuix-ui/miuix-skills)。Theta 的当前入口见 UI 规范；[逐页审计](refactoring/miuix-page-audit.md)按构建区分历史 30 个目的地与新增的输入预测页，不能借旧截图宣称新功能已验收。

[输入预测](INPUT_PREDICTION.md)另参考 [ItosEO/Eta PR #1](https://github.com/ItosEO/Eta/pull/1) 的交互。Theta 默认关闭，不引入其长文本展开编辑器或原始提示词；目标条按用户提供的 Codex 截图收窄并贴合输入框，行为继续由 Theta 负责。

| Eta 路由 | Theta 入口或能力 | 实现与差异 |
| --- | --- | --- |
| Home | 聊天首页 | 分时问候、居中团子、折叠快捷提问和限宽输入栏。输入框可选择插话或排队。点击待发预览可撤回编辑，附带文件的插话在本轮正常结束后优先发送。具体接入条件见[聊天协议](PROTOCOL.md)。空白普通聊天首页可显示[关注主题简报](FOCUS_BRIEFINGS.md)，由用户选择是否加入草稿。 |
| Browser | 内置浏览器 | 聊天内浏览器保留接管确认，支持[等待、选择与勾选等操作](BROWSER_CONTROLS.md)。 |
| Terminal | 终端 | 启动表单、共享文件夹和会话列表。会话目录使用分段筛选和连续列表，输出区域保持等宽字体。 |
| Tools | 工具权限 | 从权限页进入授权和规则管理，按全部、已有授权和自定义规则筛选。展开后修改风险和询问选项。 |
| WebToolsSettings | 联网搜索 | 在[联网搜索](WEB_PROFILES.md)中分别配置搜索和网页读取，支持预览请求和结果。 |
| ImageGenSettings | 生图设置 | 按[图像模型能力](IMAGE_SERVICES.md)展示可用尺寸和参考图上限，分开管理生成和编辑请求。 |
| ImageGenGallery | 生图画廊 | 跨会话搜索、缩略图和全屏预览。删除需要确认。 |
| Skills | 技能管理 | 按来源和名称查看技能，区分加载失败与空目录。插件来源在「扩展与插件」管理。 |
| ScheduledTasks | 定时任务 | 状态筛选和任务卡片使用统一边距，空状态支持新建和模板。 |
| ScheduledTaskDetail | 任务详情 | 任务概览、控制、历史和笔记由任务中心承载，采用折叠顶栏和分组卡片。 |
| ScheduledTaskEditor | 任务编辑 | 全屏编辑页，按计划、事件、工具和运行条件分组，保留时间和日期选择器。 |
| Subagents | 子代理 | 模型、推理、并发和步数限制分组，可选只读执行和继承已完成的父会话内容。 |
| ConversationTitleSettings | 会话标题 | 管理自动标题、生成策略、长度、模型与推理选项。 |
| AssistantOverlaySettings | 悬浮助手 | 悬浮入口、快捷工作流与进度显示共用设置容器，保留系统权限跳转。 |
| Characters | 角色与人设 → 我的角色 | 从聊天顶栏也可进入角色库。支持搜索、收藏与两至四列角色卡，Miuix 使用 2∶3 封面。 |
| CharacterDetail | 角色详情 | 从角色卡进入现有角色详情与故事操作，保留收藏和新会话入口。 |
| CharacterEditor | 角色编辑 | 沿用角色编辑器、头像选择和世界书表单，保存与放弃修改仍独立处理。 |
| CharacterPersona | 助手人设 | 由角色与人设页的第二个页签承载。 |
| CharacterMemory | 角色记忆 | 在角色卡中管理[跨故事记忆](CHARACTER_MEMORY.md)。独立开关，与单篇剧情笔记和个人记忆分开。 |
| Permissions | 设备权限 | 按来源独立管理[个人检索](PERSONAL_SEARCH.md)、[活动摘要](ACTIVITY_SUMMARY.md)、[跨应用函数](APP_FUNCTIONS.md)与[设备设置](DEVICE_SETTINGS.md)，保留系统权限跳转。 |
| SystemEnhance | 系统增强 | 设备权限与后台诊断保留无障碍增强、Root 和虚拟屏的独立授权。按机型导入 [ColorOS](https://github.com/ByteJuno/theta-plugin-coloros) 或 [HyperOS](https://github.com/ByteJuno/theta-plugin-hyperos) 插件。每种系统使用一个 APK，唤醒和一圈即搜分别开启。 |
| Settings | 设置 | 八个静态分组、简中、繁中及英语标题搜索和动态插件入口，Miuix 常规行不放前导图标。 |
| AppearanceSettings | 外观与主题 | 在统一设置页展示预览、界面风格、缩放、深浅模式、配色及插件主题。 |
| SpeechSettings | 语音与朗读 | 输入和朗读入口置顶，保留朗读开关、语速、试音和唤醒设置。 |
| SpeechRecognition | 语音输入（ASR） | 在「语音与朗读」配置[听写与校对](VOICE_TRANSCRIPTION.md)。音频文件转写从聊天的加号菜单进入。 |
| SpeechSynthesis | 语音朗读（TTS） | [朗读引擎](VOICE_READING.md)单独配置。Gemini、MiniMax 可按账号加载音色，分类、搜索、试听和保存分开。 |
| SpeechOss | 录音对象存储 · OSS | 在「语音与朗读」单独配置[录音对象存储](SPEECH_OSS.md)，导入文件时确认整段转写。 |
| DataBackup | 备份与迁移 | 按范围选择、导出、自动备份与恢复分组，导入保留预览和确认。 |
| Memory | 长期记忆 | 情景记忆、核心画像与智能维护三个页签。可查看画像历史、管理[主动简报与研究笔记](FOCUS_BRIEFINGS.md)。全量清空在智能维护中。 |
| LinuxEnvironment | 运行环境与浏览器 | 分组显示运行模式、发行版、工具检查和目录信息。 |
| LocalMagpie | 本地 Magpie | 在新增服务商页打开 Magpie 插件的网关设置。未安装时在当前插件源中按完整插件 ID 和代码类型定位，可返回全部插件。停用或恢复模式下引导至插件管理。Root、Linux 和远程网关均由插件管理。 |
| SharedFolders | 共享文件夹 | 从终端的共享文件夹入口打开管理面板，保留已有的授权选择流程。 |
| Workspace | 工作区 | 目录搜索、文件操作栏、空状态和按路径加载的连续文件行。 |
| LinuxFiles | Linux 文件 | 在[运行环境](LINUX_PROFILES.md)内只读浏览当前已安装环境的文件。终端、共享文件夹和工作区保留各自入口。 |
| ModelProviders | 服务商与模型 | 默认绑定与已配置服务商分组。在[ChatGPT 订阅预览](CHATGPT_PLAN.md)中管理账号和查看用量，在聊天输入框下方切换模型。 |
| CommunityCatalog | 社区目录 | 从 models.dev 预览并导入模型，显示内置、缓存或在线来源。仍可使用预设和插件模板。 |
| CommunityCatalogProvider | 社区服务商 | 在目录的服务商详情中核对地址、协议、模型名称、能力、发布日期和参考价格，可多选并复核后导入。 |
| McpServers | MCP 连接 | 调用记录入口、连续连接组、空状态和预设组。 |
| McpServerDetail | MCP 详情 | 连接配置和认证编辑共用全屏表单，列表保留启用与登录操作。 |
| McpServerHost | MCP 服务端 | 整合在「外部控制与远程互联」，保留本机服务和局域网开关。 |
| McpServerCalls | MCP 调用记录 | 方向、筛选和按调用标识加载的连续列表。 |
| ModelProviderDetail | 服务商详情 | 连接和模型使用分段选择，保留可用性检查、密钥遮罩和保存校验。 |
| ModelProviderNew | 新增服务商 | 按类型列出预设、插件模板和自定义连接，提供 [Vertex AI](VERTEX_AI.md) 设置和 Magpie 插件入口。 |
| ModelEditor | 模型编辑 | 由服务商模型页及模型编辑面板承载，保留协议参数和默认模型绑定。 |
