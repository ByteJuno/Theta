package io.github.bytejuno.thetacore.provider

import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.ThetaApplication
import io.github.bytejuno.thetacore.settings.*
import io.github.bytejuno.thetacore.ui.theme.ThetaActionGroup
import io.github.bytejuno.thetacore.ui.theme.ThetaLinearProgress
import io.github.bytejuno.thetacore.ui.theme.ThetaPrimaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.*
import androidx.compose.material3.MaterialTheme

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChatGptAccountCard(host: ThetaApplication, enabled: Boolean) {
    val strings = uiStrings()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sessions = host.chatGpt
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

    fun login(id: String?) = perform(login = true) {
        sessions.signIn(id) { url ->
            context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE))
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
            if (busy) {
                ThetaLinearProgress()
                if (canCancel) ThetaTextButton(onClick = { pending?.cancel() }) { Text(strings.get(R.string.plan_cancel)) }
            } else {
                ThetaPrimaryButton(enabled = enabled, onClick = { login(null) }, modifier = Modifier.fillMaxWidth()) { Text(strings.get(R.string.plan_sign_in)) }
            }
            if (error != 0) SettingsHintText(strings.get(error))
        }
    }
}
