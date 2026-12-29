package io.github.bytejuno.thetacore.browser

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ui.theme.ThetaDialog
import io.github.bytejuno.thetacore.ui.theme.ThetaTextField
import io.github.bytejuno.thetacore.uiStrings

internal enum class BrowserDialogKind { ALERT, CONFIRM, PROMPT }

internal data class BrowserDialog(val id: Long, val kind: BrowserDialogKind, val site: String, val message: String, val initial: String)

/** Main thread only. A stale response must never settle a subsequent page's request. */
internal class BrowserDialogs {
    private var nextId = 0L
    private var callback: ((Boolean, String) -> Unit)? = null
    var current: BrowserDialog? = null
        private set
    var observer: (BrowserDialog?) -> Unit = {}

    fun open(kind: BrowserDialogKind, source: String, message: String, initial: String, settle: (Boolean, String) -> Unit): Long {
        cancel()
        val dialog = BrowserDialog(++nextId, kind, browserSite(source), message.take(2048), initial.take(2048))
        callback = settle
        current = dialog
        observer(dialog)
        return dialog.id
    }

    fun respond(id: Long, accept: Boolean, input: String = "", user: Boolean = false): Boolean {
        val dialog = current ?: return false
        if (id != dialog.id || accept && !user && dialog.kind != BrowserDialogKind.ALERT) return false
        val settle = callback ?: return false
        callback = null
        current = null
        observer(null)
        settle(accept, if (accept && dialog.kind == BrowserDialogKind.PROMPT) input.take(2048) else "")
        return true
    }

    fun cancel() { current?.let { respond(it.id, false) } }
}

@Composable
internal fun BrowserDialogPanel(dialog: BrowserDialog, respond: (Long, Boolean, String) -> Unit) {
    val strings = uiStrings()
    var input by remember(dialog.id) { mutableStateOf(dialog.initial) }
    val title = when (dialog.kind) {
        BrowserDialogKind.PROMPT -> R.string.browser_dialog_prompt
        BrowserDialogKind.CONFIRM -> R.string.browser_dialog_confirm
        else -> R.string.browser_dialog_alert
    }
    ThetaDialog(title = strings.get(title), onDismissRequest = { respond(dialog.id, false, "") },
        dismissLabel = strings.get(R.string.cancel), confirmLabel = strings.get(R.string.browser_dialog_confirm_action),
        onConfirm = { respond(dialog.id, true, input) }) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(strings.get(R.string.browser_dialog_site, dialog.site.ifBlank { strings.get(R.string.browser_dialog_unknown) }),
                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Text(dialog.message)
            if (dialog.kind == BrowserDialogKind.PROMPT) {
                Text(strings.get(R.string.browser_dialog_warning), style = MaterialTheme.typography.bodySmall)
                ThetaTextField(input, { if (it.length <= 2048) input = it }, modifier = Modifier.fillMaxWidth(), maxLines = 4)
            }
        }
    }
}
