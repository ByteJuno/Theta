package io.github.bytejuno.thetacore.provider

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.settings.*
import io.github.bytejuno.thetacore.ui.theme.ThetaActionGroup
import io.github.bytejuno.thetacore.ui.theme.ThetaLinearProgress
import io.github.bytejuno.thetacore.ui.theme.ThetaPrimaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.*

private fun Context.openPlanPage(address: String): Boolean = try {
    startActivity(Intent(Intent.ACTION_VIEW, address.toUri()).addCategory(Intent.CATEGORY_BROWSABLE))
    true
} catch (_: ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    false
}

@Composable
internal fun PlanUsageRow(inSettings: Boolean = false, enabled: Boolean = true) {
    val context = LocalContext.current
    val strings = uiStrings()
    var failed by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(strings.get(if (inSettings) R.string.plan_usage_account else R.string.plan_in_use),
            Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        ThetaTextButton(enabled = enabled, onClick = {
            failed = !context.openPlanPage(PLAN_USAGE_URL)
        }) { Text(strings.get(R.string.plan_manage_usage)) }
    }
    if (failed) SettingsHintText(strings.get(R.string.plan_browser_failed))
}

@Composable
internal fun ChatGptAccountCard(sessions: ChatGptSessions, enabled: Boolean) {
    val strings = uiStrings()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var page by remember { mutableStateOf<PlanLoginPage?>(null) }
    val accounts by sessions.accounts.collectAsState()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableIntStateOf(0) }
    var pending by remember { mutableStateOf<Job?>(null) }

    var canCancel by remember { mutableStateOf(false) }
    fun perform(login: Boolean = false, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        canCancel = login
        error = 0
        pending = scope.launch {
            try {
                action()
            } catch (_: PlanCatalogFailure) {
                error = R.string.plan_catalog_failure
            } catch (_: PlanDenied) {
                error = R.string.plan_permission
            } catch (_: TimeoutCancellationException) {
                error = R.string.plan_timeout
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                error = R.string.plan_failure
            } finally {
                busy = false
                pending = null
            }
        }
    }

    fun openPage() {
        page?.open { address ->
            error = if (context.openPlanPage(address)) 0 else R.string.plan_browser_failed
        }
    }
    fun login(id: String?) = perform(login = true) {
        sessions.signIn(id) { next ->
            page = next
            if (next != null) openPage() else error = 0
        }
    }
    LaunchedEffect(sessions) { perform { sessions.load() } }
    SettingsSectionTitle(strings.get(R.string.plan_title))
    SettingsCard {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SettingsHintText(strings.get(R.string.plan_explain))
            accounts.forEach { account ->
                Text(strings.get(R.string.plan_status, account.label, when {
                    !account.signedIn -> strings.get(R.string.plan_out)
                    account.count == 0 -> strings.get(R.string.plan_no_models)
                    else -> strings.get(R.string.plan_count, account.count)
                }))
                ThetaActionGroup {
                    ThetaTextButton(enabled = enabled && !busy, onClick = { login(account.id) }) {
                        Text(strings.get(R.string.plan_reconnect))
                    }
                    if (account.signedIn) {
                        ThetaTextButton(enabled = enabled && !busy, onClick = {
                            perform { sessions.refreshModels(account.id) }
                        }) { Text(strings.get(R.string.plan_models)) }
                        ThetaTextButton(enabled = enabled && !busy, contentColor = MaterialTheme.colorScheme.error, onClick = {
                            perform { if (!sessions.signOut(account.id)) error = R.string.plan_remote }
                        }) { Text(strings.get(R.string.plan_sign_out)) }
                    }
                }
            }
            if (accounts.any { it.signedIn }) PlanUsageRow(inSettings = true, enabled = enabled && !busy)
            if (busy) {
                ThetaLinearProgress()
                if (canCancel) ThetaActionGroup {
                    if (page != null) ThetaTextButton(enabled = enabled, onClick = ::openPage) {
                        Text(strings.get(R.string.plan_reopen))
                    }
                    ThetaTextButton(onClick = {
                        page = null
                        error = 0
                        pending?.cancel()
                    }) { Text(strings.get(R.string.plan_cancel)) }
                }
            } else {
                ThetaPrimaryButton(enabled = enabled, onClick = { login(null) }, modifier = Modifier.fillMaxWidth()) { Text(strings.get(R.string.plan_sign_in)) }
            }
            if (error != 0) SettingsHintText(strings.get(error))
        }
    }
}
