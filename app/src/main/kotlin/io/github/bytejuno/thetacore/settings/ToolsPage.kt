package io.github.bytejuno.thetacore.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

@Composable
internal fun ToolsPage(title: String, back: () -> Unit, actions: @Composable () -> Unit,
    content: @Composable ColumnScope.() -> Unit) {
    SettingsBackSurface(back) {
        if (LocalThetaThemeTokens.current.hyper) {
            MiuixSettingsShell(title, back, headerAction = actions, contentUnderTopBar = true) {
                val topPadding = LocalSettingsTopBarPadding.current.calculateTopPadding()
                val onOverscroll = LocalSettingsOverscrollCallback.current
                Box(Modifier.fillMaxSize().scrollEndHaptic().overScrollVertical(onOffsetChanged = { onOverscroll?.invoke(it) })) {
                    Column(
                        Modifier.fillMaxSize().padding(top = topPadding)
                            .wrapContentWidth().widthIn(max = SettingsReadingWidth).fillMaxWidth(),
                        content = content,
                    )
                }
            }
        } else {
            Md3SettingsShell(title, back, rememberScrollState(), headerAction = actions, content = content)
        }
    }
}
