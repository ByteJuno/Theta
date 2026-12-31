package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.thetaCorner
import io.github.bytejuno.thetacore.ui.theme.thetaShape
import io.github.bytejuno.thetacore.ui.theme.EditorialLineHeightStyle
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.ThetaMonospace
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.thetaPress
import io.github.bytejuno.thetacore.chat.markdown.ThetaMarkdownStyle
import io.github.bytejuno.thetacore.chat.markdown.rememberThetaMarkdownStyle
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Copy
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.squircle.squircleSurface
import androidx.compose.foundation.interaction.MutableInteractionSource
import io.github.bytejuno.thetacore.chat.markdown.MarkdownFocusReader
import io.github.bytejuno.thetacore.chat.markdown.copyMarkdownText
import io.github.bytejuno.thetacore.ui.theme.ThetaIconButton
import io.github.bytejuno.thetacore.ui.theme.thetaIconPainter
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.uiStrings

import io.github.bytejuno.thetacore.chat.markdown.MarkdownBlock
import io.github.bytejuno.thetacore.chat.markdown.markdownCodeChunks
import io.github.bytejuno.thetacore.chat.markdown.markdownOverflow

@Composable
internal fun ChatCodeBlockCard(
    block: MarkdownBlock.Code,
    mdStyle: ThetaMarkdownStyle = rememberThetaMarkdownStyle(),
) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val tokens = LocalThetaThemeTokens.current
    val copySource = remember { MutableInteractionSource() }
    val context = LocalContext.current
    var copied by remember(block.text) { mutableStateOf(false) }
    val copyLabel = strings.get(R.string.markdown_copy_code)
    val copyFailed = strings.get(R.string.markdown_copy_failed)
    val chunks = remember(block.text) { markdownCodeChunks(block.text) }
    val language = block.language.ifBlank { strings.get(R.string.markdown_code) }
    var reading by remember { mutableStateOf(false) }
    val height = LocalWindowInfo.current.containerSize.height
    val limit = with(LocalDensity.current) { (height.toDp() * 0.32f).coerceIn(120.dp, 264.dp) }
    if (reading) MarkdownFocusReader(language, copyLabel, { block.text }, { reading = false }) {
        // Wrap in the reader, but preserve original line widths and sideways scrolling inline.
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
            items(chunks.size) { index -> Text(chunks[index], style = mdStyle.code, color = mdStyle.bodyInk) }
        }
    }
    val content: @Composable () -> Unit = {
        Column {
            DisableSelection {
                Row(
                    Modifier.fillMaxWidth().background(mdStyle.codeHeaderBackground).padding(start = 14.dp, end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        language,
                        modifier = Modifier.weight(1f),
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 0.sp, lineHeightStyle = EditorialLineHeightStyle),
                        fontFamily = ThetaMonospace,
                        color = colors.onSurfaceVariant,
                    )
                    ThetaIconButton({ reading = true }) {
                        Icon(painterResource(R.drawable.ic_quick_expand), strings.get(R.string.focus_open_code),
                            Modifier.size(18.dp), tint = colors.primary)
                    }
                    Row(
                        modifier = Modifier.thetaPress(true, copySource).clip(thetaShape(Corner.TAG))
                            .clickable(role = Role.Button, interactionSource = copySource,
                                indication = if (tokens.hyper) null else ripple()) {
                            copied = copyMarkdownText(context, copyLabel, block.text)
                            if (!copied) Toast.makeText(context, copyFailed, Toast.LENGTH_SHORT).show()
                        }.sizeIn(minWidth = 48.dp, minHeight = 48.dp).padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        if (tokens.hyper && !copied) {
                            Icon(rememberSymbolPainter(MiuixIcons.Symbol.Copy), null, Modifier.size(14.dp), tint = colors.primary)
                        } else {
                            Icon(thetaIconPainter(if (copied) R.drawable.ic_chat_copied else R.drawable.ic_chat_copy), null, Modifier.size(14.dp), tint = colors.primary)
                        }
                        Text(strings.get(if (copied) R.string.markdown_copied else R.string.markdown_copy_code),
                            style = MaterialTheme.typography.labelMedium, color = colors.primary)
                    }
                }
            }
            val scroll = rememberScrollState()
            val vertical = rememberScrollState()
            Box(Modifier.fillMaxWidth().heightIn(max = limit).padding(horizontal = 4.dp)
                .markdownOverflow(vertical, mdStyle.markerInk, vertical = true).markdownOverflow(scroll, mdStyle.markerInk)
                .verticalScroll(vertical)) {
                Column(Modifier.fillMaxWidth().horizontalScroll(scroll).padding(horizontal = 10.dp, vertical = 12.dp)) {
                    chunks.forEach { chunk ->
                        Text(chunk, style = mdStyle.code, color = mdStyle.bodyInk, softWrap = false)
                    }
                }
            }
        }
    }
    if (tokens.hyper) {
        WithSafeSquircle {
            Box(Modifier.fillMaxWidth().squircleSurface(
                color = mdStyle.codeBackground,
                cornerRadius = thetaCorner(Corner.TILE))) { content() }
        }
    } else Surface(Modifier.fillMaxWidth(),
        color = mdStyle.codeBackground,
        shape = thetaShape(Corner.TILE),
        border = BorderStroke(0.5.dp, mdStyle.borderColor)) { content() }

}
