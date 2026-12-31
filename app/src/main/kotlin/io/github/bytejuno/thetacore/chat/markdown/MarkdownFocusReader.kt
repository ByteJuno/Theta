package io.github.bytejuno.thetacore.chat.markdown

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings

/** A separate selection root and scroll state keep the chat's reading position intact. */
@Composable
internal fun MarkdownFocusReader(title: String, copyLabel: String, copyText: () -> String,
    close: () -> Unit, content: @Composable () -> Unit) {
    if (!LocalThetaPageActive.current) return
    val strings = uiStrings()
    val context = LocalContext.current
    val failure = strings.get(R.string.markdown_copy_failed)
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = LocalThetaThemeTokens.current.canvas) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    ThetaIconButton(close) { Icon(painterResource(R.drawable.ic_settings_back), strings.get(R.string.chat_close)) }
                    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    ThetaIconButton(onClick = {
                        if (!copyMarkdownText(context, copyLabel, copyText())) Toast.makeText(context, failure, Toast.LENGTH_SHORT).show()
                        else Toast.makeText(context, strings.get(R.string.markdown_copied), Toast.LENGTH_SHORT).show()
                    }) { Icon(thetaIconPainter(R.drawable.ic_chat_copy), copyLabel) }
                }
                ThetaDivider()
                Box(Modifier.weight(1f).fillMaxWidth()) { SelectionContainer { content() } }
            }
        }
    }
}

internal fun copyMarkdownText(context: Context, label: String, text: String): Boolean = runCatching {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
}.isSuccess

/** Copy displayed labels only, never a hidden link target. */
internal fun MarkdownBlock.Table.visibleTableText(): String = buildString {
    fun row(cells: List<MarkdownTableCell>) {
        cells.forEachIndexed { index, cell ->
            if (index > 0) append('\t')
            cell.runs.forEach { append(it.text) }
        }
    }
    if (headers.isNotEmpty()) row(headers)
    rows.forEachIndexed { index, cells ->
        if (index > 0 || headers.isNotEmpty()) append('\n')
        row(cells)
    }
}
