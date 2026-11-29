package io.github.bytejuno.thetacore.chat

import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.agent.run.ExportRedactor

@Composable
internal fun rememberSessionExporter(host: ThetaApplication, locked: () -> Boolean): (String) -> Unit {
    val resolver = LocalContext.current.contentResolver
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    val latestLocked by rememberUpdatedState(locked)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(SESSION_MARKDOWN_MIME)) { uri ->
        val id = pending
        pending = null
        if (uri != null && id != null) host.chat.sessions.export(id,
            redactor = { ExportRedactor(host.providerSettings.exportSecrets() + host.imageSettings.exportSecrets() + host.mcp.exportSecrets()) },
            output = { requireNotNull(resolver.openOutputStream(uri, SESSION_EXPORT_WRITE_MODE)).bufferedWriter(Charsets.UTF_8) },
            cleanup = { DocumentsContract.deleteDocument(resolver, uri) })
    }
    return { id -> if (!latestLocked() && pending == null) {
        pending = id
        // Never leak a custom title (possibly containing a secret) through the suggested filename.
        launcher.launch(sessionExportFilename())
    } }
}
