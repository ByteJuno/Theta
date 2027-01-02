package io.github.bytejuno.thetacore.settings

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.TRADITIONAL_CHINESE
import io.github.bytejuno.thetacore.UiStrings
import java.util.Locale

internal data class SettingsEntry(val label: Int, val destination: SettingsDestination, val icon: Int, val aliases: String)
internal data class HubSection(val title: Int, val entries: List<SettingsEntry>)

// Aliases are search-only input, never rendered. Do not index values, credentials or chat data.
internal val hubSections = listOf(
    HubSection(R.string.hub_providers, listOf(
        SettingsEntry(R.string.providers_title, SettingsDestination.PROVIDERS, R.drawable.ic_settings_models,
            "模型 服务商 对话 生图 接口 密钥 服務商 金鑰 存取權杖 访问令牌 模型目录 模型目錄 社区目录 社群目錄 models.dev Vertex AI ChatGPT Magpie API key provider model image base url catalog"),
        SettingsEntry(R.string.usage_title, SettingsDestination.USAGE, R.drawable.ic_settings_usage,
            "用量 統計 費用 帳單 價格 快取 统计 token 费用 成本 账单 价格 单价 缓存 消耗 usage cost pricing billing tokens spend"),
    )),
    HubSection(R.string.hub_conversations, listOf(
        SettingsEntry(R.string.titles_page, SettingsDestination.CHAT_TITLES, R.drawable.ic_chat_edit,
            "自動標題 對話標題 重新命名 自动标题 会话标题 重命名 首轮 提问 摘要 auto title chat rename"),
        SettingsEntry(R.string.prediction_title, SettingsDestination.INPUT_PREDICTION, R.drawable.ic_step_keyboard,
            "输入预测 輸入預測 补全 補全 空格 空白鍵 下一句 input prediction autocomplete suggestion"),
        SettingsEntry(R.string.memory_title, SettingsDestination.MEMORY, R.drawable.ic_settings_memory,
            "记忆 記憶 偏好 主动简报 主動簡報 每日简报 每日簡報 关注主题 關注主題 研究笔记 研究筆記 遗忘 遺忘 memory memories daily briefings focus research notes forget"),
    )),
    HubSection(R.string.hub_extensions, listOf(
        SettingsEntry(R.string.skills_title, SettingsDestination.SKILLS, R.drawable.ic_settings_skills,
            "技能 技能管理 插件 外掛 skill skills"),
        SettingsEntry(R.string.mcp_title, SettingsDestination.MCP, R.drawable.ic_settings_mcp,
            "MCP 连接 服务器 連線 伺服器 呼叫記錄 Bearer 令牌 權杖 工具调用记录 调用历史 server endpoint tool calls history"),
        SettingsEntry(R.string.subagents_title, SettingsDestination.SUBAGENTS, R.drawable.ic_theta_agent,
            "子代理 子智能体 子任务 子任務 子智能體 只读 唯讀 继承历史 繼承歷史 read-only readonly inherit history 协作 并发 并行 分派 步数 推理 subagents delegation parallel concurrency reasoning steps"),
        SettingsEntry(R.string.identity_title, SettingsDestination.CHARACTERS, R.drawable.ic_settings_identities,
            "角色库 角色庫 助手 人设 人設 劇情 世界書 assistant persona 角色卡 剧情 世界书 酒馆 character card story roleplay SillyTavern PNG JSON"),
        SettingsEntry(R.string.automation_title, SettingsDestination.AUTOMATION, R.drawable.ic_settings_automation,
            "定時任務 自動化 排程 定时任务 自动化 计划 准时唤醒 运行条件 schedule automation timer precise wakeup task readiness"),
        SettingsEntry(R.string.plugins_title, SettingsDestination.PLUGINS, R.drawable.ic_drawer_plugins,
            "插件 扩展 市场 扩展市场 脚本 签名 外掛 外掛市場 擴充套件 指令碼 外掛簽名 Hook plugin plugins extension extensions market script"),
    )),
    HubSection(R.string.hub_utilities, listOf(
        SettingsEntry(R.string.chat_approval_settings, SettingsDestination.SAFETY, R.drawable.ic_settings_safety,
            "工具 权限 授权 规则 禁用 safety approval tools rules"),
        SettingsEntry(R.string.web_title, SettingsDestination.WEB_SEARCH, R.drawable.ic_settings_web,
            "联网搜索 搜索引擎 浏览器 网页阅读 網頁閱讀 網頁讀取 搜尋引擎 自訂讀取 web search browser DuckDuckGo Brave Tavily SearXNG API key"),
        SettingsEntry(R.string.image_settings_title, SettingsDestination.IMAGE_GENERATION, R.drawable.ic_theta_image_create,
            "生图设置 图像生成 画图 生圖設定 圖像生成 繪圖 長寬比 解析度 參考圖 編輯 宽高比 比例 分辨率 参考图 编辑 Gemini OpenAI xAI 硅基 火山 通义 image generation settings aspect ratio resolution reference edit"),
        SettingsEntry(R.string.gallery_title, SettingsDestination.GALLERY, R.drawable.ic_chat_gallery,
            "图片画廊 生图 图片作品 圖片畫廊 圖片作品 AI image gallery generated pictures"),
        SettingsEntry(R.string.host_cap_title, SettingsDestination.HOST_CAPABILITIES, R.drawable.ic_theta_runtime,
            "主机能力 Linux 环境 目录 浏览器 環境 目錄 瀏覽器 environment browser directory proot Alpine Debian Ubuntu SSH Python Node.js"),
        SettingsEntry(R.string.drawer_workspace, SettingsDestination.WORKSPACE, R.drawable.ic_settings_workspace,
            "工作区 文件 文件夹 搜索 导入 导出 工作區 檔案 資料夾 搜尋 匯入 匯出 workspace files folder import export"),
        SettingsEntry(R.string.console_title, SettingsDestination.TERMINAL, R.drawable.ic_theta_terminal,
            "终端 命令 控制台 后台进程 終端機 共用資料夾 共享資料夾 掛載 共享文件夹 起始目录 挂载 shell terminal console command shared folders mount"),
    )),
    HubSection(R.string.hub_general, listOf(
        SettingsEntry(R.string.settings_appearance, SettingsDestination.APPEARANCE, R.drawable.ic_settings_appearance,
            "主題 外觀 介面大小 訊息字體 字體大小 動態配色 主题 外观 深色 浅色 夜间 显示 字号 消息字体 缩放 界面大小 强调色 壁纸 动态配色 色板风格 单色 鲜明 纯黑 深灰 夜间底色 横滑 右滑返回 预测性返回手势 swipe back predictive gestures accent palette style wallpaper colors monochrome vibrant CMF black charcoal Hyper Miuix Material dark light theme appearance display size font text scale"),
        SettingsEntry(R.string.language_title, SettingsDestination.LANGUAGE, R.drawable.ic_settings_language,
            "语言 語言 中文 英文 简体中文 简中 繁体中文 繁中 簡體中文 繁體中文 language locale English simplified traditional Chinese"),
        SettingsEntry(R.string.voice_title, SettingsDestination.VOICE, R.drawable.ic_voice_mic,
            "语音 語音 聽寫 即時聽寫 千問即時聽寫 豆包即時聽寫 实时听写 千问实时 豆包实时 朗讀 語音辨識 語音識別 語音合成 自动校对 自動校對 听写后自动校对 聽寫後自動校對 文件转写 檔案轉寫 音频转写 音訊轉寫 千問 豆包 DeepSeek OSS proofread dictation automatically transcription 默认助手 自动听写 系统助手 朗读 听写 声音 自动朗读 语音合成 音色 试听 风格 语音识别 千问 小米 热词 试说 Qwen MiMo MiniMax Gemini OpenAI microphone voice system assistant dictation ASR TTS read aloud speech synthesis"),
        SettingsEntry(R.string.backup_title, SettingsDestination.BACKUP, R.drawable.ic_settings_backup,
            "備份 還原 資料 匯出 匯入 备份 恢复 数据 导出 导入 backup restore export import"),
    )),
    HubSection(R.string.hub_assistant, listOf(
        SettingsEntry(R.string.floating_progress_title, SettingsDestination.FLOATING_PROGRESS, R.drawable.ic_settings_overlay,
            "悬浮窗 悬浮球 悬浮助手 透明度 单击操作 贴边 助手入口 助手唤醒页 助手唤醒 唤醒后显示 完整对话 唤醒后打开 主页面 透明助手页 唤醒助手 屏幕建议 助手模型 快捷小窗 小窗模型 桌面小组件 快捷设置磁贴 控制中心 选中文字 划词 快捷提问 进度条 实时通知 流体云 floating ball opacity tap action wakeup destination main page transparent assistant screen quick window quick settings tile home screen widget selection model overlay live update capsule"),
        SettingsEntry(R.string.remote_ctrl_title, SettingsDestination.REMOTE_CONTROL, R.drawable.ic_settings_remote,
            "远程控制 遠端控制 区域网 局域网 监听端口 访问令牌 區域網路 監聽連接埠 網路介面 存取權杖 Tailscale Intent Bearer remote control LAN"),
    )),
    HubSection(R.string.settings_safety, listOf(
        SettingsEntry(R.string.device_permissions_title, SettingsDestination.DEVICE_PERMISSIONS, R.drawable.ic_settings_device,
            "权限 设备 權限 裝置 device permission"),
    )),
    HubSection(R.string.theta_about_section, listOf(
        SettingsEntry(R.string.theta_about, SettingsDestination.ABOUT, R.drawable.ic_chat_task,
            "关于 關於 版本 构建 提交 检查更新 檢查更新 version build commit git theta check for updates"),
    )),
)

internal enum class DeviceSection(val label: Int, val terms: String) {
    ALL(R.string.access_all, ""),
    OPTIONAL(R.string.access_common, "活动摘要 活動摘要 健康 位置 步数 步數 使用时长 使用時間 使用情形 使用情況 個人資料 聯絡人 通話 相簿 錄音 行事曆 日曆 麥克風 health location usage 个人资料 联系人 通话 相册 音频 contacts calls personal media 日历 日程 calendar 麦克风 发送通知 悬浮窗 数字助理 microphone digital assistant notifications overlay"),
    BACKGROUND(R.string.background_title, "后台 后台运行 電池 電池最佳化 背景執行 电池 电池优化 省电 保活 battery background diagnostics keepalive"),
    DELIVERY(R.string.delivery_title, "通知渠道 通知类别 通知分类 通知管道 通知類別 通知分類 任务通知 聊天结果 进度通知 定时通知 实时更新 notification channels task alerts promoted"),
    ALARMS(R.string.task_alarm_title, "精确闹钟 准时唤醒 闹钟和提醒 精確鬧鐘 鬧鐘與提醒 定时唤醒 exact alarms reminders task wakeup"),
    CONTROL(R.string.access_control, "屏幕控制 螢幕控制 控屏 Root 亮度 热点 熱點 亮度与热点 亮度與熱點 显示与热点 顯示與熱點 自动息屏时间 自动息屏时长 自动熄屏 螢幕逾時時間 自動關閉螢幕 修改系统设置 修改系統設定 brightness hotspot screen control screen timeout display and hotspot OCR 本地识别 快速控屏模型 技能回放 replay"),
    ACCESSIBILITY(R.string.access_service, "无障碍 增强 無障礙 增強 accessibility"),
    VIRTUAL(R.string.access_virtual, "虚拟屏 后台屏幕 虛擬螢幕 背景螢幕 Shizuku virtual display"),
    LISTENER(R.string.notification_access_title, "通知使用权 读取通知 通知读取 通知使用權 讀取通知 通知存取權 notification access listener read notifications"),
}

private fun DeviceSection.keywords(apiLevel: Int): String =
    if (this == DeviceSection.OPTIONAL && apiLevel >= 36) {
        "$terms AppFunctions app functions 跨应用函数 跨應用函式"
    } else terms

/** A broad or mixed search keeps the complete page available. A specific query opens its group directly. */
internal fun deviceSectionFor(query: String, apiLevel: Int = Build.VERSION.SDK_INT): DeviceSection {
    val words = query.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
    if (words.isEmpty()) return DeviceSection.ALL
    val scores = DeviceSection.entries.associateWith { section ->
        val terms = section.keywords(apiLevel)
        val tokens = terms.split(' ').filter { it.isNotBlank() }
        words.sumOf { word ->
            when {
                tokens.any { it.equals(word, ignoreCase = true) } -> 2
                terms.contains(word, ignoreCase = true) -> 1
                else -> 0
            }
        }
    }
    val best = scores.values.max()
    if (best <= 0) return DeviceSection.ALL
    return scores.filterValues { it == best }.keys.singleOrNull() ?: DeviceSection.ALL
}

// Index only static titles. Summaries can include private names and are intentionally excluded.
internal fun settingsSearchLabels(context: Context, strings: UiStrings): Map<Int, String> {
    val resources = listOf(Locale.ENGLISH, Locale.SIMPLIFIED_CHINESE, Locale.forLanguageTag(TRADITIONAL_CHINESE))
        .map { locale ->
            context.createConfigurationContext(Configuration(context.resources.configuration).apply {
                setLocale(locale)
            }).resources
        }
    return hubSections.flatMap { section -> section.entries.map { it.label } + section.title }
        .distinct().associateWith { id ->
            (resources.map { it.getString(id) } + strings.get(id)).distinct().joinToString("\n")
        }
}

internal fun filterSettings(
    query: String,
    apiLevel: Int = Build.VERSION.SDK_INT,
    resolve: (Int) -> String,
): List<HubSection> {
    val words = query.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
    if (words.isEmpty()) return hubSections
    return hubSections.mapNotNull { section ->
        val category = resolve(section.title)
        val matches = section.entries.filter { row ->
            val title = resolve(row.label)
            words.all { word ->
                category.contains(word, true) || title.contains(word, true) || row.aliases.contains(word, true) ||
                    (row.destination == SettingsDestination.DEVICE_PERMISSIONS &&
                        DeviceSection.entries.any { it.keywords(apiLevel).contains(word, ignoreCase = true) })
            }
        }
        if (matches.isEmpty()) null else section.copy(entries = matches)
    }
}
