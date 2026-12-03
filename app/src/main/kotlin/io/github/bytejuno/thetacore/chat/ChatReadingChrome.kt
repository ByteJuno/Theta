package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.ApprovalMode
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.uiStrings
import top.yukonga.miuix.kmp.squircle.squircleSurface

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatReadingTopBar(snapshot: ChatUiSnapshot, enabled: Boolean, openDrawer: () -> Unit,
    openModel: () -> Unit, newSession: () -> Unit, modeAction: @Composable () -> Unit) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    val model = snapshot.models.catalog.model(snapshot.models.catalog.bindings.activeChatModelRef)
    CenterAlignedTopAppBar(
        colors = TopAppBarDefaults.topAppBarColors(containerColor = tokens.canvas),
        navigationIcon = {
            IconButton(onClick = openDrawer) {
                if (tokens.hyper) {
                    Surface(shape = CircleShape, color = tokens.composerContainer, modifier = Modifier.size(40.dp)) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(painterResource(R.drawable.ic_chat_menu), strings.get(R.string.chat_open_drawer), Modifier.size(20.dp))
                        }
                    }
                } else {
                    Icon(painterResource(R.drawable.ic_chat_menu), strings.get(R.string.chat_open_drawer), Modifier.size(22.dp))
                }
            }
        },
        title = {
            val titleContent: @Composable () -> Unit = {
                Column(
                    Modifier.widthIn(max = 220.dp).heightIn(min = 48.dp)
                        .padding(horizontal = if (tokens.hyper) 16.dp else 10.dp, vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(model?.label ?: strings.get(R.string.chat_profile_unconfigured),
                            Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleSmall,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Icon(painterResource(R.drawable.ic_chat_chevron_down), null, Modifier.size(14.dp), tint = colors.onSurfaceVariant)
                    }
                    Text(snapshot.persona.label ?: strings.get(R.string.reading_default_assistant),
                        style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (tokens.hyper) {
                Box(
                    Modifier
                        .squircleSurface(color = tokens.composerContainer, cornerRadius = 22.dp)
                        .clickable(enabled = !snapshot.models.saving && !snapshot.persona.busy, role = Role.Button, onClick = openModel),
                ) { titleContent() }
            } else {
                Surface(onClick = openModel, enabled = !snapshot.models.saving && !snapshot.persona.busy,
                    shape = tokens.statusShape, color = tokens.canvas) { titleContent() }
            }
        },
        actions = {
            modeAction()
            IconButton(enabled = enabled, onClick = newSession) {
                if (tokens.hyper) {
                    Surface(shape = CircleShape, color = tokens.composerContainer, modifier = Modifier.size(40.dp)) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(painterResource(R.drawable.ic_chat_new), strings.get(R.string.chat_new), Modifier.size(20.dp))
                        }
                    }
                } else {
                    Icon(painterResource(R.drawable.ic_chat_new), strings.get(R.string.chat_new), Modifier.size(22.dp))
                }
            }
        },
        windowInsets = WindowInsets(0, 0, 0, 0),
    )
}

@Composable
internal fun ChatAssistantLabel() {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Image(painterResource(R.drawable.ic_theta_mark), null, Modifier.size(24.dp))
        Text(uiStrings().get(R.string.app_name), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
    }
}

@Composable
internal fun ChatComposerMode(mode: ApprovalMode, open: () -> Unit, modifier: Modifier = Modifier) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val label = when (mode) {
        ApprovalMode.BALANCED -> R.string.reading_balanced_mode
        ApprovalMode.STRICT -> R.string.reading_strict_mode
        ApprovalMode.FULL_AUTO -> R.string.reading_auto_mode
    }
    TextButton(onClick = open, modifier = modifier.heightIn(min = 48.dp),
        contentPadding = PaddingValues(horizontal = 4.dp),
        colors = ButtonDefaults.textButtonColors(contentColor = if (mode == ApprovalMode.FULL_AUTO) colors.error else colors.onSurfaceVariant)) {
        Text(strings.get(label), style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
