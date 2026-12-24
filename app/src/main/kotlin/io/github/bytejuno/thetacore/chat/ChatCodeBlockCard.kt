package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.thetaCorner
import io.github.bytejuno.thetacore.ui.theme.thetaShape
import top.yukonga.miuix.kmp.squircle.squircleSurface
import io.github.bytejuno.thetacore.ui.theme.hyperPressScale
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.interaction.MutableInteractionSource
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.uiStrings

import io.github.bytejuno.thetacore.chat.markdown.MarkdownBlock
import io.github.bytejuno.thetacore.chat.markdown.markdownCodeChunks

@Composable
internal fun ChatCodeBlockCard(block: MarkdownBlock.Code) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    val isDark = colors.surface.luminance() < 0.5f
    val copySource = remember { MutableInteractionSource() }
    val context = LocalContext.current
    var copied by remember(block.text) { mutableStateOf(false) }
    val copyLabel = strings.get(R.string.markdown_copy_code)
    val copyFailed = strings.get(R.string.markdown_copy_failed)
    val chunks = remember(block.text) { markdownCodeChunks(block.text) }
    val content: @Composable () -> Unit = {
        Column {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).background(colors.surfaceContainerHigh.copy(alpha = 0.55f))
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    block.language.ifBlank { strings.get(R.string.markdown_code) },
                    modifier = Modifier.weight(1f),
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = colors.onSurfaceVariant,
                )
                DisableSelection {
                    Row(
                        modifier = Modifier.hyperPressScale(true, copySource).clip(thetaShape(Corner.TAG))
                            .clickable(role = Role.Button, interactionSource = copySource,
                                indication = if (tokens.hyper) null else ripple()) {
                            copied = runCatching {
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                clipboard.setPrimaryClip(ClipData.newPlainText(copyLabel, block.text))
                            }.isSuccess
                            if (!copied) Toast.makeText(context, copyFailed, Toast.LENGTH_SHORT).show()
                        }.sizeIn(minWidth = 48.dp, minHeight = 44.dp).padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(painterResource(R.drawable.ic_chat_copy), null, Modifier.size(14.dp), tint = colors.primary)
                        Text(strings.get(if (copied) R.string.markdown_copied else R.string.markdown_copy_code),
                            style = MaterialTheme.typography.labelSmall, color = colors.primary)
                    }
                }
            }
            Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp).horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 10.dp)) {
                chunks.forEach { chunk ->
                    Text(chunk, fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall, fontSize = 13.sp, lineHeight = 19.sp, softWrap = false)
                }
            }
        }
    }
    if (tokens.hyper) {
        WithSafeSquircle {
            Box(Modifier.fillMaxWidth().squircleSurface(
                color = if (isDark) colors.surfaceContainerLow else colors.surfaceContainerLowest,
                cornerRadius = thetaCorner(Corner.TILE))) { content() }
        }
    } else Surface(Modifier.fillMaxWidth(),
        color = if (isDark) colors.surfaceContainerLow else colors.surfaceContainerLowest,
        shape = thetaShape(Corner.TILE),
        border = BorderStroke(0.5.dp, colors.outlineVariant.copy(alpha = 0.28f))) { content() }

}
