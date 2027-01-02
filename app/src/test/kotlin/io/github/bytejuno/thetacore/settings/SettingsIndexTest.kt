package io.github.bytejuno.thetacore.settings

import org.junit.Assert.*
import org.junit.Test

class SettingsIndexTest {
    private fun matches(query: String) = filterSettings(query) { "" }.flatMap { it.entries }.map { it.destination }

    @Test fun permissionKeywordsChooseTheSpecificSectionAndMixedSearchShowsEverything() {
        for ((query, expected) in listOf("shizuku" to DeviceSection.VIRTUAL, "后台屏幕" to DeviceSection.VIRTUAL,
            "后台" to DeviceSection.BACKGROUND, "电池" to DeviceSection.BACKGROUND,
            "电池优化" to DeviceSection.BACKGROUND, "battery" to DeviceSection.BACKGROUND,
            "background" to DeviceSection.BACKGROUND,
            "无障碍 增强" to DeviceSection.ACCESSIBILITY, "digital assistant" to DeviceSection.OPTIONAL,
            "通知使用权" to DeviceSection.LISTENER, "Read Notifications" to DeviceSection.LISTENER,
            "通知渠道" to DeviceSection.DELIVERY, "notification channels" to DeviceSection.DELIVERY,
            "Root" to DeviceSection.CONTROL, "虚拟屏 Root" to DeviceSection.ALL, "权限" to DeviceSection.ALL)) {
            assertTrue(SettingsDestination.DEVICE_PERMISSIONS in matches(query))
            assertEquals(query, expected, deviceSectionFor(query))
        }
        assertEquals(DeviceSection.ALL, deviceSectionFor(""))
    }

    @Test fun featureNamesFindTheExistingSettingsPages() {
        for ((destination, queries) in mapOf(
            SettingsDestination.PROVIDERS to listOf("models.dev", "Vertex AI", "ChatGPT", "Magpie"),
            SettingsDestination.VOICE to listOf("聽寫後自動校對", "自动校对", "proofread dictation", "千問 OSS"),
            SettingsDestination.MEMORY to listOf("主動簡報", "主动简报", "研究筆記", "daily briefings"),
            SettingsDestination.INPUT_PREDICTION to listOf("输入预测", "輸入預測", "input prediction"),
            SettingsDestination.HOST_CAPABILITIES to listOf("Debian", "Linux SSH"),
            SettingsDestination.LANGUAGE to listOf("繁中", "繁體中文", "traditional Chinese"),
        )) for (query in queries) assertEquals(query, listOf(destination), matches(query))
    }

    @Test fun traditionalChineseLabelsAndAliasesOpenTheRelevantPages() {
        for ((destination, queries) in mapOf(
            SettingsDestination.PLUGINS to listOf("外掛簽名", "外掛 簽名", "外掛市場", "指令碼"),
            SettingsDestination.REMOTE_CONTROL to listOf("區域網路", "Tailscale", "監聽連接埠", "遠端控制 存取權杖"),
            SettingsDestination.VOICE to listOf("千問即時聽寫", "豆包即時聽寫", "即時聽寫"),
            SettingsDestination.PROVIDERS to listOf("Vertex 存取權杖"),
            SettingsDestination.MCP to listOf("MCP 權杖", "伺服器 呼叫記錄"),
            SettingsDestination.IMAGE_GENERATION to listOf("參考圖 解析度", "生圖設定"),
            SettingsDestination.WEB_SEARCH to listOf("網頁讀取", "自訂讀取"),
            SettingsDestination.APPEARANCE to listOf("介面大小", "字體大小"),
            SettingsDestination.TERMINAL to listOf("共用資料夾", "共享資料夾"),
            SettingsDestination.WORKSPACE to listOf("工作區 匯入", "檔案 搜尋"),
            SettingsDestination.BACKUP to listOf("備份 還原"),
            SettingsDestination.AUTOMATION to listOf("排程", "定時任務"),
            SettingsDestination.CHARACTERS to listOf("角色庫", "人設 世界書"),
            SettingsDestination.CHAT_TITLES to listOf("自動標題"),
            SettingsDestination.GALLERY to listOf("圖片畫廊"),
            SettingsDestination.USAGE to listOf("費用 帳單"),
        )) for (query in queries) assertEquals(query, listOf(destination), matches(query))
        assertEquals(DeviceSection.OPTIONAL, deviceSectionFor("使用情形"))
    }

    @Test fun searchesForDisplaySettingsOpenControlAndRespectMixedQueries() {
        for (term in listOf("亮度", "顯示與熱點", "螢幕逾時", "自动息屏时间", "screen timeout", "hotspot")) {
            assertTrue(term, SettingsDestination.DEVICE_PERMISSIONS in matches(term))
            assertEquals(term, DeviceSection.CONTROL, deviceSectionFor(term))
        }
        assertEquals(DeviceSection.ALL, deviceSectionFor("熱點 電池"))
        assertEquals(DeviceSection.ACCESSIBILITY, deviceSectionFor("無障礙"))
        assertEquals(DeviceSection.LISTENER, deviceSectionFor("讀取通知"))
    }

    @Test fun appFunctionSearchOnlyTargetsDevicesWithThePermissionCard() {
        for (query in listOf("AppFunctions", "app functions", "跨應用函式", "跨应用函数")) {
            assertTrue(filterSettings(query, 35) { "" }.isEmpty())
            assertEquals(DeviceSection.ALL, deviceSectionFor(query, 35))
            assertEquals(SettingsDestination.DEVICE_PERMISSIONS,
                filterSettings(query, 36) { "" }.single().entries.single().destination)
            assertEquals(DeviceSection.OPTIONAL, deviceSectionFor(query, 36))
        }
    }

    @Test fun identityAndSkillQueriesAreDistinct() {
        assertEquals(listOf(SettingsDestination.CHARACTERS), matches("助手 人设"))
        assertEquals(listOf(SettingsDestination.SKILLS), matches("技能管理"))
    }

    @Test fun wakeupHasOneSearchDestinationIncludingPreviousShortcutNames() {
        for (term in listOf("唤醒后打开", "主页面", "透明助手页", "助手唤醒页", "transparent assistant screen", "main page",
            "快捷小窗", "小窗模型", "助手模型", "quick window", "屏幕建议")) {
            assertEquals(term, listOf(SettingsDestination.FLOATING_PROGRESS), matches(term))
        }
        // A broad query can also match device permissions for the assistant and screen control.
        assertTrue(SettingsDestination.FLOATING_PROGRESS in matches("assistant screen"))
        assertFalse(SettingsDestination.VOICE in matches("assistant screen"))
    }

    @Test fun everyDirectDestinationAppearsOnce() {
        val all = matches("  ")
        assertEquals(all.distinct(), all)
        assertEquals(SettingsDestination.entries.toSet() - setOf(SettingsDestination.CHAT,
            SettingsDestination.HOME, SettingsDestination.TOOLS, SettingsDestination.PERSONAS,
            SettingsDestination.BACKGROUND), all.toSet())
    }

    @Test fun multilingualAliasesMatchAcrossWordsAndFilterOutEmptySections() {
        assertEquals(listOf(SettingsDestination.DEVICE_PERMISSIONS), matches("  虚拟屏   ROOT "))
        assertEquals(listOf(SettingsDestination.FLOATING_PROGRESS), matches("Live update"))
        assertEquals(listOf(SettingsDestination.FLOATING_PROGRESS), matches("流体云"))
        for (term in listOf("widget", "控制中心", "选中文字", "快捷设置磁贴", "quick settings tile")) {
            assertEquals(listOf(SettingsDestination.FLOATING_PROGRESS), matches(term))
        }
        assertEquals(listOf(SettingsDestination.HOST_CAPABILITIES), matches("linux"))
        assertEquals(listOf(SettingsDestination.WORKSPACE), matches("工作区 export"))
        assertEquals(listOf(SettingsDestination.TERMINAL), matches("终端 shell"))
        assertEquals(listOf(SettingsDestination.TERMINAL), matches("共享文件夹"))
        assertEquals(listOf(SettingsDestination.TERMINAL), matches("shared folders"))
        assertEquals(listOf(SettingsDestination.GALLERY), matches("图片画廊"))
        assertEquals(listOf(SettingsDestination.WEB_SEARCH), matches("网页阅读 browser"))
        assertEquals(listOf(SettingsDestination.SUBAGENTS), matches("子任务 parallel"))
        assertEquals(listOf(SettingsDestination.APPEARANCE), matches("显示 字号"))
        assertEquals(listOf(SettingsDestination.APPEARANCE), matches("font size"))
        assertEquals(listOf(SettingsDestination.APPEARANCE), matches("纯黑 强调色"))
        assertEquals(listOf(SettingsDestination.APPEARANCE), matches("accent wallpaper"))
        assertEquals(listOf(SettingsDestination.APPEARANCE), matches("色板风格"))
        assertEquals(listOf(SettingsDestination.APPEARANCE), matches("monochrome"))
        assertEquals(listOf(SettingsDestination.APPEARANCE), matches("返回手势"))
        assertEquals(listOf(SettingsDestination.APPEARANCE), matches("predictive back"))
        assertEquals(listOf(SettingsDestination.CHAT_TITLES), matches("会话标题"))
        assertEquals(listOf(SettingsDestination.GALLERY), matches("generated pictures"))
        assertEquals(listOf(SettingsDestination.CHARACTERS), matches("角色卡 世界书"))
        assertEquals(listOf(SettingsDestination.CHARACTERS), matches("character roleplay"))
        assertEquals(listOf(SettingsDestination.USAGE), matches("用量"))
        assertEquals(listOf(SettingsDestination.USAGE), matches("token 费用"))
        assertEquals(listOf(SettingsDestination.USAGE), matches("billing"))
        assertEquals(listOf(SettingsDestination.ABOUT), matches("版本"))
        assertTrue(SettingsDestination.PLUGINS in matches("插件"))
        assertTrue(SettingsDestination.PLUGINS in matches("扩展"))
        assertTrue(SettingsDestination.PLUGINS in matches("plugins"))
        assertTrue(SettingsDestination.PLUGINS in matches("extensions"))
        assertTrue(matches("unmatched-keyword").isEmpty())
    }

    @Test fun localTitlesAndCategoryNamesAlsoMatch() {
        val section = hubSections.first()
        val matching = filterSettings("unique-category") { if (it == section.title) "unique-category" else "" }
        assertEquals(listOf(section), matching)
        val row = section.entries.first()
        assertEquals(row, filterSettings("unique-name") { if (it == row.label) "unique-name" else "" }
            .single().entries.single())
    }
}
