package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.thetaShape
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.UiStyle

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun Md3ComposerIsland(compact: Boolean, snapshot: ChatUiSnapshot, actions: ChatUiActions,
    autoStartVoiceToken: Int = 0, openModel: (() -> Unit)? = null, modifier: Modifier = Modifier,
    layered: Boolean = true) {
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    Surface(color = tokens.composerContainer, shape = thetaShape(Corner.DOCK),
        border = tokens.cardBorder(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.62f)),
        modifier = modifier.fillMaxWidth().semantics { contentDescription = strings.get(R.string.chat_shell_island) }) {
        ChatComposerContent(compact, snapshot, actions, autoStartVoiceToken, layered, openModel)
    }
}

// Preserve the quick-entry and external host call site while the full-screen shells own their layout.
@Composable
internal fun ChatComposerSurface(compact: Boolean, snapshot: ChatUiSnapshot, actions: ChatUiActions,
    autoStartVoiceToken: Int = 0) {
    var choosing by rememberSaveable(snapshot.chat.sessionId) { mutableStateOf(false) }
    val openModel = { choosing = true }
    if (choosing) ChatModelSheet(snapshot, actions) { choosing = false }
    when (LocalThetaThemeTokens.current.uiStyle) {
        UiStyle.HYPER -> MiuixComposerCabin(compact, snapshot, actions, autoStartVoiceToken, openModel, layered = false)
        UiStyle.MATERIAL3 -> Md3ComposerIsland(compact, snapshot, actions, autoStartVoiceToken, openModel, layered = false)
    }
}
