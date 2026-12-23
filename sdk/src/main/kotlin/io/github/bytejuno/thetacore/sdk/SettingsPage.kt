package io.github.bytejuno.thetacore.sdk

import androidx.compose.runtime.Composable

/** 插件的设置页，从“扩展”页面或宿主一级“设置”页面进入。 */
interface SettingsPage : Extension {
    val title: String

    /** 可选摘要，在宿主一级设置页或扩展列表副标题中展示。 */
    val summary: String? get() = null

    /** 是否挂载到宿主一级“设置”页面的“插件设置”分组中。 */
    val showInHostSettings: Boolean get() = true

    @Composable
    fun Content()
}
