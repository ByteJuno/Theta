package io.github.bytejuno.thetacore.chat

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
    val context = LocalContext.current
    var copied by remember(block.text) { mutableStateOf(false) }
    val copyLabel = strings.get(R.string.markdown_copy_code)
    val copyFailed = strings.get(R.string.markdown_copy_failed)
    val chunks = remember(block.text) { markdownCodeChunks(block.text) }
    Surface(
        Modifier.fillMaxWidth(),
        color = colors.surfaceContainerLow,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(0.7.dp, colors.outlineVariant.copy(alpha = 0.45f)),
    ) {
        Column {
            Row(
                Modifier.fillMaxWidth().height(36.dp).background(colors.surfaceContainerHigh.copy(alpha = 0.55f))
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
                    Text(
                        strings.get(if (copied) R.string.markdown_copied else R.string.markdown_copy_code),
                        style = MaterialTheme.typography.labelSmall, color = colors.primary,
                        modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button) {
                            copied = runCatching {
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                clipboard.setPrimaryClip(ClipData.newPlainText(copyLabel, block.text))
                            }.isSuccess
                            if (!copied) Toast.makeText(context, copyFailed, Toast.LENGTH_SHORT).show()
                        }.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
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
}
