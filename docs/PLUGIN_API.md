# Theta 插件 API

v0.4，支持 API 等级 1 与 API 等级 2（宿主兼容范围 `THETA_MIN_API_LEVEL = 1` .. `THETA_API_LEVEL = 2`），2026-12-04。背景和取舍见 [DESIGN.md](DESIGN.md)，模型和工具调用的完整约定见 [PROTOCOL.md](PROTOCOL.md)。

## 1. 约定

- 回调默认在后台线程，`@Composable` 除外。
- 所有 `suspend` 函数都要响应取消，宿主停用插件时会取消。
- 初始化、清理和单次调用有时限；模型流使用协议规定的超时，`EntryAdapter.attach` 的常驻监听期不设总超时。超时判定失败，不保证终止非协作代码，所以不要在回调里阻塞线程。
- 宿主受管调用的可捕获异常应归因到插件；不承诺捕获任意线程、JNI 或 Compose 组合期异常。受管协程异常恢复与 Compose 崩溃后的冷启动恢复仍是未完成的 S1 验收门槛。
- 同一插件内扩展的 `id` 不能重复。全局 ID 是 `插件ID/扩展ID`。

## 2. 清单

dex 和 Hook 插件放在 `assets/theta-plugin.json`，数据插件放在 zip 根目录。

```json
{
  "schema": 1,
  "id": "io.github.alice.gemini",
  "name": "Gemini 原生协议",
  "version": "1.2.0",
  "versionCode": 12,
  "type": "dex",
  "apiLevel": 1,
  "entry": "io.github.alice.gemini.GeminiPlugin",
  "provides": ["provider", "settings"],
  "declares": ["network"],
  "requires": { "root": false, "lsposed": false },
  "hooks": []
}
```

| 字段 | 说明 |
|---|---|
| `id` | 全局唯一，建议用反向域名 |
| `versionCode` | 递增整数，只能升不能降 |
| `type` | `data`、`dex` 或 `hook` |
| `apiLevel` | 编译时用的 API 等级 |
| `entry` | 实现 `ThetaPlugin` 的类，数据插件不需要 |
| `provides` | 提供的扩展类型，用于“扩展”页面展示 |
| `declares` | 用到的能力。只用于告知用户，不做强制 |
| `hooks` | 见第 5 节。声明了受限目标的插件不能安装 |

## 3. 入口

```kotlin
interface ThetaPlugin {
    /** 注册扩展。不要做耗时工作。超时判定启用失败，宿主撤销已有注册并标记待重启。 */
    suspend fun onEnable(ctx: PluginContext)

    /** 释放宿主管不到的资源，关闭数据库和文件。超时判定清理失败，宿主继续撤销注册并标记待重启。 */
    suspend fun onDisable() {}
}

interface PluginContext {
    val pluginId: String
    val hostApiLevel: Int
    val appContext: Context
    val scope: CoroutineScope     // 停用时取消
    val dataDir: File             // 插件私有目录
    val assets: PluginAssets      // 读取插件包内的 assets/
    val prefs: PluginPrefs        // 普通设置
    val secrets: PluginSecrets    // 密钥，存在内核的加密存储里
    val strings: PluginStrings    // 随语言切换的文字
    val blobs: BlobStore          // 图片、音频等大内容（API 等级 2，带默认桩实现）
    val models: ModelBridge       // 模型推理直通桥（API 等级 2，带默认桩实现）
    val terminal: TerminalBridge  // 本地终端 / Linux 环境 / Root / Shizuku 桥（API 等级 2，带默认桩实现）
    val workspace: WorkspaceBridge // 共享工作区与任意设备文件直通桥（API 等级 2，带默认桩实现）
    val screen: ScreenBridge      // 屏幕观测、控屏与后台虚拟屏桥（API 等级 2，带默认桩实现）
    val browser: BrowserBridge    // 内置共享浏览器桥，含主线程底层 WebView 访问（API 等级 2，带默认桩实现）
    val sessions: SessionBridge   // 会话与多子 Agent 编排桥（API 等级 2，带默认桩实现）
    val keepAlive: KeepAliveBridge // 宿主管理的插件后台运行租约
    val log: PluginLog

    fun register(extension: Extension): Registration
    fun onCleanup(action: () -> Unit): Registration   // 登记自己开的线程、广播接收器等
}

interface Extension { val id: String }

/** 撤销宿主注册。不代表插件的代码已经停止。 */
interface Registration { fun revoke() }

interface BlobStore {
    suspend fun put(mimeType: String, data: InputStream): BlobRef
    suspend fun open(ref: BlobRef): InputStream
}
```

开始停用时，宿主先持久化停用意愿，再原子关闭 `PluginContext` 的登记入口，撤销已有注册并取消作用域；启用失败也进入关闭与撤销流程。`register` 和 `onCleanup` 都与关闭操作同步：已成功登记的内容必须纳入清理，关闭后调用会抛 `PluginClosedException`。`onCleanup` 登记失败时，插件负责立即释放尚未交接的资源。宿主在独立清理任务中调用 `onDisable`，再逆序执行 cleanup，不能重新登记扩展。有界的是等待时间，不保证非协作回调完成，也不强停线程或 JNI。

已批准的原生 dex 生命周期维持全信任同进程执行，不改变以上接口：同一 ID 一旦在当前进程尝试加载，无论成功、失败或超时，都不在重启前创建第二个实例；重新启用只保存下次冷启动意愿。更新包写入新路径，保留旧运行实例，冷启动才启用新版本。已加载插件卸载先保存删除标记（tombstone），撤销登记和取消作用域，冷启动再删除包；数据默认保留，只有明确选择才删除。安全模式跳过加载也必须冷启动，向已有进程发恢复请求不卸载代码。不承诺热卸载或类加载器 GC，回收观察不能解除进程内门控。

`dataDir`、`prefs`、`secrets` 是设计中更新回滚能恢复的全部数据，边界见 DESIGN.md 第 6 节。当前实现只快照 `dataDir`；原验收历史、生命周期要求变更及未完成门槛见 DESIGN.md 第 11 节和 S1_VALIDATION.md。

示例：

```kotlin
class HelloPlugin : ThetaPlugin {
    override suspend fun onEnable(ctx: PluginContext) {
        ctx.register(EchoTool())
    }
}
```

## 4. 扩展点

### 模型提供商和工具

`ModelProvider` 和 `Tool` 是最核心的两个扩展点，接口和完整的调用约定见 [PROTOCOL.md](PROTOCOL.md)：

- 模型侧：模型信息、请求、消息、流式事件、结束原因、错误和重试、用量、回放数据。
- 工具侧：命名、Schema、调用状态、审批、执行、结果、超时和崩溃恢复。
- MCP 和四种 API 协议的映射。

### 入口适配器

把一个触发方式接到 Theta 上，比如语音助手、快捷方式、耳机按键。

```kotlin
interface EntryAdapter : Extension {
    val displayName: String
    fun isAvailable(device: DeviceInfo): Boolean
    suspend fun attach(host: EntryHost)    // 一直挂着，取消时退出
}

interface EntryHost {
    fun ready()    // 初始化完成；每次 attach 仅调用一次
    suspend fun open(request: EntryRequest): EntrySession
}

interface EntrySession {
    val events: Flow<SessionEvent>
    suspend fun send(text: String)
    fun close()
}

sealed interface SessionEvent {
    interface Text : SessionEvent { val delta: String }
    interface ToolActivity : SessionEvent { val toolName: String; val state: String }
    interface NeedsApproval : SessionEvent { val summary: String }
    interface Finished : SessionEvent
    interface Failed : SessionEvent { val message: String }
}
```

入口适配器看到的是整理过的会话事件，不是模型的原始事件。

`attach` 在插件作用域的独立子任务中运行。完成监听器注册后调用 `host.ready()`，之后持续挂起到停用，并在 `finally` 中释放监听器。初始化默认限时 30 秒；逾期未 ready 则取消任务并判定挂接失败，迟到的 ready 不改变失败状态。ready 之后不设监听期总超时，也不因长时间没有输入判失败。正常停用引发的取消不计作插件错误；意外返回或抛异常则将入口标为不可用，不自动反复重启。

### 输出位置

内核发布任务进度，由选中的输出位置展示。默认是普通通知。

```kotlin
interface OutputSurface : Extension {
    val displayName: String
    val priority: Int
    fun isAvailable(device: DeviceInfo): Boolean
    fun show(task: TaskProgress)
    fun clear(taskId: String)
}
```

### 设置页

每个插件可以注册设置页，由“扩展”页面进入。

```kotlin
interface SettingsPage : Extension {
    val title: String
    @Composable fun Content()
}
```

### API 等级 2 扩展点（Open-3）

在严格保持 API 等级 1 二进制兼容的前提下（不删除或修改既有方法签名、新增 `PluginContext` 成员均带默认实现、新增公开类型均采用接口 + 构建器/工厂函数而非 `data class`、且 `sdk/` 保持零新增 Maven 依赖与 MITNC-1.0 许可），API 等级 2 正式开放以下全链路扩展点：

#### 1. 第三方模型提供商（`io.github.bytejuno.thetacore.sdk.protocol.ModelProvider`）

模型协议与流式事件类型统一放在 `io.github.bytejuno.thetacore.sdk.protocol` 子包（与 `io.github.bytejuno.thetacore.sdk.*` 共享宿主类加载器及 ProGuard 公开 API 保留规则）。插件通过 `ctx.register(MyModelProvider())` 注册自定义模型协议、私有网关或本地端侧引擎（如 GGUF/ONNX）。宿主自动聚合所有已启用插件的 `ModelProvider` 及其 `listModels` 列表到模型选择器，并直接桥接进 `agent-core` 的流式推理与工具调用循环：

```kotlin
interface ModelProvider : Extension {
    val displayName: String
    val authMethods: List<AuthMethod> get() = listOf(AuthMethod.None)
    suspend fun listModels(auth: Credentials): List<ModelInfo>
    fun executionMode(request: ChatRequest): ModelExecutionMode = ModelExecutionMode.MAY_EXECUTE_SERVER_TOOLS
    fun canReplay(data: ReplayData, targetModel: String): Boolean = false
    fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent>
}
```

配套公开接口与工厂函数包括 `modelInfo { ... }`、`toolSupport { ... }`、`chatRequest(model) { ... }`、`ModelEvents` 与 `modelEventFlow { ... }`，支持文本增量、推理增量、工具调用、媒体输出（`MediaPart`）、回放载荷（`ReplayData`）、用量（`TokenUsage`）及终态/错误事件。

已选插件提供商停用、所选模型下架或冷启动元数据尚未加载时，保留原选择并报告模型不可用，不静默切回此前的静态提供商；元数据恢复后继续使用原模型，或由用户明确重新选择。

调用回放时，`ContentPart.ToolCall.binding` 和请求中配对的 `ToolResult.binding` 暴露完整的 `CallBinding`：`provider`、`requestId`、`responseId`、`index`、`wireId` 和内部 `callId`。绑定随历史持久化，重开会话后仍可读取。`callId` 是内核独立生成的 UUID，工具结果用同一个内部 ID 配对；提供商按 PROTOCOL §3.5 使用完整绑定还原原协议调用/结果标识，不能把 `wireId` 当作全局幂等键。旧的 `toolCallPart(callId, ...)` 工厂及缺省 `binding = null` 继续兼容；带绑定的重载保留原始身份，回放载荷保持独立。

#### 2. 全链路读写钩子（`AgentHook`）

按 `priority` 从高到低链式执行（同优先级按 `pluginId` 与扩展 `id` 确定性排序），所有方法均有默认透传实现；单个钩子抛异常时自动隔离跳过，不阻断主循环：

```kotlin
interface AgentHook : Extension {
    val priority: Int get() = 0
    suspend fun beforeModelRequest(ctx: ModelRequestHookContext): ModelRequestPatch? = null
    suspend fun beforeToolCall(ctx: ToolCallHookContext): ToolCallDecision = ToolCallDecision.Proceed
    suspend fun afterToolCall(ctx: ToolResultHookContext): ToolResult? = null
    suspend fun onCompactContext(ctx: ContextCompactionHookContext): String? = null
}
```

- `beforeModelRequest`：读取、注入或改写系统提示词、上下文消息列表、工具目录、思考档位、采样参数及 `extraBody`。
- `beforeToolCall` / `afterToolCall`：透传（`Proceed`）、改写工具参数（`ToolCallDecision.rewriteArgs`）、短路直接返回自定义 `ToolResult`（`ToolCallDecision.shortCircuit`），或在执行后改写 `ToolResult`。
- `onCompactContext`：接管长对话上下文压缩与摘要；返回 `null` 时按优先级继续回退，最终回退至内核默认分块压缩。

#### 3. 多子 Agent 模板与并发编排（`SubagentTemplate` & `SessionBridge`）

```kotlin
interface SubagentTemplate : Extension {
    val displayName: String
    val description: String
    val systemPrompt: String
    val preferredProviderId: String? get() = null
    val preferredModelId: String? get() = null
    val allowedTools: Set<String>? get() = null
    val reasoningLevel: String? get() = null
    val maxSteps: Int? get() = null
}
```

- 每个已注册的 `SubagentTemplate` 自动作为委派工具 `subagent/<templateId>` 暴露到工具目录。
- 模板 ID 在当前宿主目录中全局唯一：先取得登记的插件保留该 ID，其他插件的同名登记被拒绝并记录错误，不覆盖已有模板。插件须撤销自己的旧登记后再替换；撤销按插件及登记身份核对。被拒绝的插件可在 ID 释放后重新登记；不可用的 `templateId` 不会静默降级为无模板运行。
- 宿主同时内置通用工具 `host/subagent_run`，支持主 Agent 单任务或 `tasks` 数组并发扇出派生多个子任务并指定提示词、模型与允许工具子集。
- `PluginContext.sessions`（`SessionBridge`）允许插件创建/列出会话、发送消息、派生并等待单个或并发多个子 Agent 运行，并通过共享 `PluginContext.blobs`（`BlobStore` / `BlobRef`）在父子运行间无缝传递大对象结果。
- SDK Blob 使用宿主现有 AndroidX SQLite 分块存储，与工具结果共用校验、隔离及 `host/blob_read` 读取路径；父子运行保留原始 Blob ID，不复制到另一个文件仓库。API 2 首次部署不迁移开发期的独立 Blob 文件。
- 普通聊天上传图片及已保存的旧附件也可通过 `PluginContext.blobs` 和 `host/blob_read` 读取，并可原样转交子任务。图片保持原 ID、历史及会话所有权，读取校验原有分块与完整内容哈希；同一旧 ID 指向不同内容时拒绝读取。删除最后一个拥有该附件的会话后引用失效，转交引用本身不延长存储寿命。
- `sendMessage` 借用聊天会话所有者：可向当前展示的空闲会话发送，运行中的同一会话使用现有单条发送队列；审批、失败或恢复会使队列保留并返回 `PAUSED`，须在 Theta 明确处理后继续。取消等待会移除尚未提交的消息，已接纳的运行继续由宿主拥有。其他会话运行中不切换会话，不绕过无人值守审批策略。
- 工具及其子任务不能调用 `sendMessage` 等待正在运行该祖先工具的会话；宿主在入队前明确报错，避免当前运行等待工具、工具又等待当前运行结束的循环。外部调用者仍可正常排队。
- 子运行争用正常占用的独占资源时可取消地等待；超时、取消或未知副作用且尚未实际退出的实例仍保留租约并暂停后续接纳。
- 若资源由正在等待该子运行的祖先工具持有，子运行明确返回 `PAUSED` 并说明祖先资源冲突；不会提前释放祖先租约。此判断使用宿主调用链，不信任插件传入的父会话 ID。准备阶段返回前取消也会关闭新会话句柄、释放冻结目录及模型绑定，已保存的会话仍可重开。
- 同一工具可通过结构化协程并行调用多个 `runSubagent` / `runSubagents`。宿主在工具等待子任务且没有插件代码执行时让出执行容量；任何插件续体（包括取消清理）恢复前重新取得容量，实际退出屏障仍保留。
- 子任务模型覆盖按字段解析：只给 `modelId` 时使用当前聊天提供商，只给 `providerId` 时使用当前聊天模型 ID；不存在的组合明确失败，不回退为默认模型。模板偏好先补齐请求中缺省的字段。插件聊天模型的默认选择和显式子任务选择都保留独立配置的图片模型快照，配置变更只影响后续运行。


#### 4. 聊天界面扩展点与故障恢复兜底

- `SlashCommand : Extension`：在输入框输入 `/命令` 时展示自动补全建议，支持直接处理（`Handled`）、提示词展开/自动发送（`ExpandPrompt`）或提示反馈（`Message`）。
- `MessagePartRenderer : Extension`：按优先级匹配消息片段或工具卡片，提供自定义 `@Composable` 渲染。
- `ComposerAction : Extension`：在聊天输入框操作栏挂载自定义快捷按钮。按钮身份由插件 ID 与扩展 ID 共同确定；不同插件可使用相同扩展 ID。直接发送文字不会消费未提交的输入框草稿、图片或文档。
- `ChatSurface : Extension`：按优先级整页替换默认聊天界面，接收实时 `StateFlow<ChatSurfaceState>` 与完整回调（发送、停止、新建/切换会话、切换模型、打开设置与插件管理）。
- **故障恢复兜底（DESIGN.md §7.1）**：进入故障恢复模式（跳过代码插件）时，宿主自动停用所有自定义 `AgentHook` 与自定义 `ChatSurface` 并强制回退至内置 `DefaultChatSurface`，确保写崩的自定义界面永远不会锁死设置页与插件管理入口。

#### 5. 6 类宿主基础能力直通桥（Open-4）

`PluginContext` 直接开放全部 6 类宿主能力直通桥（均带默认 `UnsupportedOperationException` 桩实现以保持 API 等级 1 二进制兼容，零新增 Maven 依赖）：

| 桥属性 | 接口类型 | 能力说明 |
|---|---|---|
| `ctx.models` | `ModelBridge` | 列出宿主及插件提供的全部模型（`listModels` / `activeModel`），调用当前或任意指定模型进行流式（`stream`）或非流式（`complete` / `completeText`）推理。 |
| `ctx.terminal` | `TerminalBridge` | 在本地 Shell、按需 Linux 环境、Root（复用宿主 `RootBridge`）或 Shizuku 下执行前景命令（`exec`）与常驻后台会话（`startSession` / `listSessions` / `readSessionOutput` / `writeSessionInput` / `stopSession` / `stopAllSessions`），并查询按需 Linux 环境状态（`linuxEnvironment`）。取消、超时与故障恢复模式均按进程组清理残留子进程。 |
| `ctx.workspace` | `WorkspaceBridge` | 访问共享工作区目录（`rootDir` / `resolve`）并对任意可读写的设备路径执行分页读取（`readFile`）、写入/追加（`writeFile`）、精确片段替换（`editFile`）、目录枚举（`listDir`）、Glob 匹配（`glob`）与文本/正则检索（`grep`）。 |
| `ctx.screen` | `ScreenBridge` | 查询控屏与后台虚拟屏就绪状态（`status`），直接调用屏幕观测（`observe`）、截图（`capture`）、无障碍节点树（`uiTree`）、任意控屏动作（`executeAction`）及后台虚拟屏生命周期控制（`virtualDisplayStatus` / `setVirtualDisplayPreferred` / `stopVirtualDisplay`）。 |
| `ctx.browser` | `BrowserBridge` | 控制宿主共享离屏浏览器：打开网页（`open`）、读取正文与交互元素树及截图（`snapshot`）、点击/输入/滚动/导航（`act`）、直接执行任意 JS（`evalJs`）、读写原生持久化 Cookie（`cookies` / `setCookie`）、一键唤起或结束前台手动接管面板（`requestManualTakeover` / `finishManualTakeover`），并通过 `webViewOrNull()` / `withWebView { ... }` 在主线程直接访问底层 `android.webkit.WebView` 实例。 |
| `ctx.sessions` | `SessionBridge` | 创建/列出会话、发送消息、派生单个或并发多个子 Agent 运行，并通过 `ctx.blobs` 在父子运行间传递大对象结果。 |

#### 6. 插件后台运行租约（`KeepAliveBridge`）

启用的 Dex 插件可以通过 `ctx.keepAlive` 为用户开启的长连接或持续后台任务申请租约。Theta 为所有租约共用一个前台服务和一条静默通知，无需 Root。SDK 的默认实现返回 `supported = false` 和空租约集合，申请、更新和释放均可安全调用。

```kotlin
val bridge = ctx.keepAlive
if (bridge.supported) {
    val lease = bridge.acquire("connection", "设备连接", "正在连接")
    try {
        lease.updateStatus("设备连接", "已连接")
        runConnectionUntilClosed()
    } finally {
        lease.release()
    }
}
```

- `activeLeaseIds()` 返回当前插件持有的租约 ID。不同插件可以使用相同 ID。同一插件再次申请同一 ID 时，新租约替换旧租约，旧句柄的更新或释放不会影响新租约。
- 状态会显示在系统通知中，请使用适合公开展示的简短文字。插件停用、卸载或初始化失败时宿主会撤销其租约。最后一个租约释放时，前台服务退出。
- 宿主仅保存是否有活动租约。重启或宿主更新后，系统广播可触发后台插件恢复。仍启用的插件应在 `onEnable(ctx)` 读取自己的持久化设置，重新建立连接并申请租约。15 秒内没有租约时，启动服务会退出。故障恢复模式会停止租约并阻止后台恢复。
- `supported` 表示宿主提供该桥。服务启动仍受 Android 后台限制约束，插件应自行处理网络中断和重连。

#### 7. 统一宿主主题与组件（`io.github.bytejuno.thetacore.sdk.ui`）

为避免插件直接依赖不稳定或未对齐的第三方 Miuix 库（以及重复实现外观），SDK 通过宿主注入的稳定契约开放主题令牌与常用设置/交互组件，不向 `sdk/` 暴露 `top.yukonga.miuix` 或宿主机密类：

- **主题与上下文**：`ThetaUi`（`tokens`、`style`、`isHyper`、`isDark`、`onBack`、`isHostConnected`）、`ThetaUiTokens` / `thetaUiTokens { ... }`（含 `ThetaUiStyle.HYPER` / `MATERIAL3`、语义配色、间距、圆角与形状）、`LocalThetaUiTokens`、`LocalThetaUiKit`、`LocalThetaPageBack`。
- **共享组件**：`ThetaText`、`ThetaSettingsPage`、`ThetaSectionTitle`、`ThetaCard`、`ThetaItemGroup`、`ThetaHintText`、`ThetaDivider`、`ThetaStatusBadge`、`ThetaEmptyStateCard`、`ThetaSwitchRow`、`ThetaRadioRow`、`ThetaLinkRow`、`ThetaSwitch`、`ThetaCheckbox`、`ThetaSlider`、`ThetaPrimaryButton`、`ThetaSecondaryButton`、`ThetaTonalButton`、`ThetaFilterChip`、`ThetaSegmentedTabs`、`ThetaTextField`、`ThetaCircularProgress`、`ThetaLinearProgress`、`ThetaDialog`、`ThetaConfirmDialog`、`ThetaBottomSheet`、`ThetaDropdownMenu`。
- **自动继承宿主风格**：在宿主内渲染时，Hyper 风格自动调用真实 Miuix 组件（含安全 squircle 降级与触感反馈），Material 3 风格自动调用原生 Expressive 组件，并同步浅色/深色/纯黑底色、强调色/动态取色/主题包与显示缩放。宿主展示 `SettingsPage` / `ExternalSessionGroup.SessionDetail` 时自动注入 `LocalThetaPageBack` 并避免状态栏/导航栏双重留白。
- **独立回退**：脱离宿主（如预览或单元测试）时自动使用 `FallbackThetaUiKit`（仅依赖 Compose Foundation/UI），不会抛异常。

```kotlin
import io.github.bytejuno.thetacore.sdk.ui.*

@Composable
override fun Content() {
    var enabled by remember { mutableStateOf(true) }
    ThetaSettingsPage(title = "我的插件") {
        ThetaSectionTitle("通用")
        ThetaCard {
            ThetaSwitchRow(
                title = "启用功能",
                checked = enabled,
                onCheckedChange = { enabled = it },
                subtitle = if (ThetaUi.isHyper) "当前为 Miuix 风格" else "当前为 Material 3 风格",
            )
        }
    }
}
```

## 5. Hook 插件

第三方 Hook 第一版只开放普通 App 进程，受限目标见 DESIGN.md 第 9 节。清单里声明要 Hook 的目标：

```json
{
  "type": "hook",
  "requires": { "root": false, "lsposed": true },
  "hooks": [
    {
      "package": "com.example.assistant",
      "entry": "io.github.alice.xiaoai.AssistantHook",
      "rules": "rules/assistant.json"
    }
  ]
}
```

```kotlin
interface HookEntry {
    fun onPackageReady(env: HookEnv)
}

interface HookEnv {
    val packageName: String
    val versionCode: Long
    val classLoader: ClassLoader
    val rules: RuleSet        // 按目标版本选出的匹配规则
    val host: HostChannel     // 回到 Theta 的调用通道，宿主校验调用方

    /** SDK 包装回调：异常会被捕获并计数，停用后放行原方法。 */
    fun hook(target: Executable, callback: HookCallback): Registration
}
```

规则文件按目标 App 的版本范围组织：

```json
{
  "schema": 1,
  "ranges": [
    { "minVersionCode": 507000000, "maxVersionCode": 507999999, "targets": { "speechEntry": { "dexkit": "..." } } }
  ]
}
```

规则可以用数据插件单独更新，这个数据插件在清单里写 `"rulesFor": "<Hook 插件 ID>"`。匹配不到当前版本时，这个 Hook 不生效，并在“扩展”页面显示“不支持这个版本”，不会盲目 Hook。

Hook 插件必须通过 `env.hook` 注册回调。绕过它的 Hook 和插件自己开的线程，不受异常保护和全局开关管理，只能靠重启目标进程退出。恢复路径见 DESIGN.md 第 7 节。

## 6. 数据插件

```
theta-plugin.json
skills/<名称>/SKILL.md
personas/<名称>.json
lang/<语言>.json
providers/<名称>.json
mcp/<名称>.json
```

提供商配置：

```json
{
  "id": "example",
  "name": "Example",
  "protocol": "openai-chat",
  "baseUrl": "https://api.example.com/v1",
  "models": [
    { "id": "example-large", "contextWindow": 128000, "reasoningLevels": ["low", "high"] }
  ],
  "compat": {
    "maxTokensField": "max_completion_tokens",
    "reasoningField": "reasoning_content",
    "replayReasoning": true,
    "streamUsage": true,
    "schemaProfile": "BASIC"
  }
}
```

`protocol` 取 `openai-chat`、`openai-responses`、`anthropic` 或 `gemini`。`models` 里的字段都可以省略，含义见 PROTOCOL.md 第 2.2 节。

`compat` 用来处理各家 OpenAI 兼容服务的差异，只对 `openai-chat` 生效：

| 字段 | 说明 |
|---|---|
| `maxTokensField` | 输出上限用哪个字段名 |
| `reasoningField` | 推理内容在响应里的字段名 |
| `replayReasoning` | 工具循环里是否要把推理内容传回去 |
| `streamUsage` | 是否在流式请求里要用量 |
| `schemaProfile` | 工具 Schema 的降级档位，见 PROTOCOL.md 第 3.3 节 |

MCP 配置：

```json
{ "id": "home", "name": "家庭服务", "url": "https://mcp.example.com/mcp", "auth": "oauth" }
```

安装时，确认页会显示 `baseUrl` 和 `url` 的域名，因为它们决定 Key 和工具参数发给谁。

## 7. 构建

```kotlin
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("io.github.bytejuno.theta-plugin")
}

theta {
    id = "io.github.alice.gemini"
    apiLevel = 1
    entry = "io.github.alice.gemini.GeminiPlugin"
}
```

Gradle 插件负责：

- 引入 SDK 和对应 API 等级的 BOM。
- 生成清单。
- 不把共享库打进插件包。
- 检查用了 `R` 类或 `@Experimental*` API 的情况，有就让构建失败。

## 8. 兼容规则

插件作者要遵守：

- 不依赖内核内部类，也不用反射访问。
- 不打包共享库。
- 对 SDK 里的 `sealed` 类型写 `when` 时要加 `else`，以后可能增加新的子类型。
- 自己开的线程和注册的系统回调要用 `onCleanup` 登记，否则卸载后可能残留。
- 不要把插件的对象放进静态字段或全局单例，以减少残留引用；遵守此约定也不保证类加载器被 GC，不能据此要求热卸载或同进程重新启用。
- 不要在回调里阻塞线程。超时后宿主不再等待，但你的代码可能还在运行。
- 数据放在 `dataDir`、`prefs`、`secrets` 里，放在别处的数据回滚时恢复不了。
- `onDisable` 里关闭数据库和文件，否则更新时的快照可能不一致。

## 9. API 等级 2：Hook 运行态、混合插件与一级设置挂载

- **`PluginContext.hooks: HookStatusBridge`**（默认 `UnsupportedHookStatusBridge`）：
  插件设置页与工具可通过 `statusForPlugin(hookId)`、`statusForTarget(target)`、`listStatuses()`、`refresh()` 只读查询目标进程实际加载的 Hook 版本、运行状态（`ACTIVE`、`PENDING_RESTART`、`SCOPE_MISSING`、`QUARANTINED`、`CIRCUIT_OPEN`、`ERROR`、`DISABLED`、`NOT_PUBLISHED`、`UNKNOWN`）、是否需要重启、以及最近的诊断日志。
- **`HookEnvironment.logDiagnostic(message: String)`**：
  在目标进程内向轻量环形缓冲区写入诊断信息（最多 24 条、每条截断 240 字符），不阻塞、不抛异常。
- **系统框架作用域统一**：
  `system`、`system_server`、`android` 统一规范化到 LSPosed 作用域 `system`（兼容旧版 `android`）；`onSystemServerStarting` 会识别全部三种写法。
- **系统 Hook 平滑更新**：
  同 ID 的已启用系统框架 Hook 发布新版时，默认保留旧版继续运行至下次重启，避免更新后进入“静默失效”窗口；UI 明确展示待重启与当前运行版本。普通应用与测试目标（`HOOK_TARGET`）仍按原有机制先暂停再切换。
- **混合 APK（Dex + Hook）**：
  同一 APK 同时包含 `assets/theta-plugin.json` 和 `assets/theta-hook.json` 时，导入确认页会合并展示并可勾选同时发布内嵌 Hook；插件卡片内提供一键发布/更新与隔离重置，停用或卸载 Dex 插件会联动停用对应 ID 的 Hook。
- **宿主一级“设置”挂载**：
  `SettingsPage` 新增可选属性 `summary: String? = null` 与 `showInHostSettings: Boolean = true`。安全模式下自动隐藏；正常模式下会出现在设置首页“插件设置”分组并接入搜索框。
- **AI 可读诊断工具**：
  宿主内置只读工具 `host/hook_status`，返回连接状态、已授权作用域、当前启动计数以及各 Hook 槽位的运行态与诊断日志。
