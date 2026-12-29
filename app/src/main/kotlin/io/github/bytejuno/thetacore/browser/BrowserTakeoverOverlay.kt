package io.github.bytejuno.thetacore.browser

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.webkit.WebChromeClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.chat.markdown.openMarkdownLink
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.Search
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter

internal fun parseBrowserFileChooserResult(resultCode: Int, data: Intent?): Array<Uri>? {
    if (resultCode != Activity.RESULT_OK || data == null) return null
    val clip = data.clipData
    if (clip != null && clip.itemCount > 0) {
        val uris = (0 until clip.itemCount).mapNotNull { clip.getItemAt(it)?.uri }
        if (uris.isNotEmpty()) return uris.toTypedArray()
    }
    data.data?.let { return arrayOf(it) }
    data.dataString?.takeIf { it.isNotBlank() }?.let { return arrayOf(Uri.parse(it)) }
    return runCatching { WebChromeClient.FileChooserParams.parseResult(resultCode, data) }.getOrNull()
}

/** Keep the same WebView mounted while editing, searching, and navigating between pages. */
@Composable
internal fun BrowserTakeoverOverlay(controller: SharedBrowserController) {
    val state by controller.state.collectAsState()
    if (!state.recoverySuspended) state.dialog?.let { BrowserDialogPanel(it, controller::respondToDialog) }
    if (!state.takeoverActive) return
    val isCompactPhone = LocalConfiguration.current.smallestScreenWidthDp < 600
    LaunchedEffect(controller, state.takeoverId) {
        if (isCompactPhone) {
            runCatching { controller.enterTakeoverViewport(BrowserViewportPreset.MOBILE) }
        }
    }
    var pendingFileResult by remember { mutableStateOf<((Array<Uri>?) -> Unit)?>(null) }
    val fileChooserLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val callback = pendingFileResult
        pendingFileResult = null
        callback?.invoke(parseBrowserFileChooserResult(result.resultCode, result.data))
    }
    DisposableEffect(controller) {
        controller.setFileChooserHandler { intent, onResult ->
            pendingFileResult?.invoke(null)
            pendingFileResult = onResult
            try {
                fileChooserLauncher.launch(intent)
                true
            } catch (_: Exception) {
                pendingFileResult = null
                false
            }
        }
        onDispose {
            pendingFileResult?.invoke(null)
            pendingFileResult = null
            controller.setFileChooserHandler(null)
        }
    }
    BrowserReader(controller, state) {
        AndroidView(modifier = Modifier.fillMaxSize(), factory = { context ->
            FrameLayout(context).also(controller::attachToContainer)
        }, onRelease = controller::detachFromContainer)
    }
}

@Composable
internal fun BrowserReader(controller: SharedBrowserController, state: BrowserControllerState,
    page: @Composable () -> Unit) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val focus = LocalFocusManager.current
    val address = remember(state.url) { browserLink(state.url) }
    val site = remember(address) { browserSite(address.orEmpty()) }
    val blank = state.url.isBlank() || state.url == BLANK_PAGE
    var editing by remember { mutableStateOf(false) }
    var find by remember(state.url) { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var value by remember { mutableStateOf(TextFieldValue()) }
    var pending by remember { mutableStateOf(false) }
    val busy = pending || state.clearingData
    var confirmClear by remember(state.takeoverId) { mutableStateOf(false) }
    var error by remember { mutableIntStateOf(0) }
    fun launch(failure: Int = R.string.browser_read_error, action: suspend () -> Unit) {
        if (busy) return
        pending = true
        error = 0
        scope.launch {
            try { action() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { error = failure }
            finally { pending = false }
        }
    }
    fun exitEditor() {
        focus.clearFocus()
        editing = false
        find = false
        error = 0
    }
    fun edit() {
        if (busy) return
        val start = address.orEmpty()
        value = TextFieldValue(start, TextRange(0, start.length))
        error = 0
        editing = true
    }
    fun submit() {
        val input = value.text
        if (busy) return
        if (browserAddress(input) == null) { error = R.string.browser_read_invalid; return }
        exitEditor()
        launch { controller.visitFromAddress(input) }
    }
    fun dismiss() { scope.launch { controller.finishManualTakeover() } }
    fun back() {
        when {
            editing || find -> exitEditor()
            state.canGoBack -> launch { controller.navigateBack() }
            else -> dismiss()
        }
    }
    BackHandler { back() }
    if (confirmClear) ThetaConfirmDialog(
        title = strings.get(R.string.browser_read_clear),
        message = strings.get(R.string.browser_read_clear_description),
        confirmLabel = strings.get(R.string.browser_read_clear_confirm),
        dismissLabel = strings.get(R.string.cancel),
        confirmEnabled = !busy, destructive = true,
        onDismiss = { confirmClear = false },
        onConfirm = {
            confirmClear = false
            launch(R.string.browser_read_clear_error) {
                controller.clearFromToolbar()
                Toast.makeText(context, strings.get(R.string.browser_read_cleared), Toast.LENGTH_SHORT).show()
            }
        },
    )
    Surface(Modifier.fillMaxSize(), color = LocalThetaThemeTokens.current.canvas) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (find) {
                    FindInPage(controller, state, ::exitEditor)
                } else if (editing) {
                    BrowserIcon(R.drawable.ic_settings_back, R.string.cancel, action = ::exitEditor)
                    AddressField(value, { value = it; error = 0 }, R.string.browser_read_hint, ::submit)
                    BrowserIcon(R.drawable.ic_chat_send, R.string.browser_read_go,
                        enabled = !busy && value.text.isNotBlank(), action = ::submit)
                } else {
                    BrowserIcon(R.drawable.ic_settings_back,
                        if (state.canGoBack) R.string.host_cap_browser_back else R.string.browser_read_done, action = ::back)
                    if (state.canGoForward) BrowserIcon(R.drawable.ic_settings_back, R.string.host_cap_browser_forward,
                        rotation = 180f, enabled = !busy) { launch { controller.navigateForward() } }
                    val editLabel = strings.get(R.string.browser_read_edit)
                    val tokens = LocalThetaThemeTokens.current
                    val pillContent: @Composable () -> Unit = {
                        Row(Modifier.clickable(role = Role.Button, onClick = ::edit).semantics { contentDescription = editLabel }
                            .padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(painterResource(if (blank) R.drawable.ic_chat_search else R.drawable.ic_settings_web),
                                null, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
                            Text(site.ifBlank { strings.get(if (blank) R.string.browser_read_hint else R.string.browser_read_title) },
                                Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodyMedium, color = if (blank) colors.onSurfaceVariant else colors.onSurface)
                        }
                    }
                    if (tokens.hyper) {
                        WithSafeSquircle {
                            Box(
                                Modifier.weight(1f).heightIn(min = 48.dp)
                                    .squircleSurface(color = tokens.composerContainer, cornerRadius = tokens.capsuleCorner)
                                    .squircleBorder(0.5.dp, colors.outlineVariant.copy(alpha = 0.25f), cornerRadius = tokens.capsuleCorner),
                                contentAlignment = Alignment.CenterStart,
                            ) { pillContent() }
                        }
                    } else {
                        Surface(modifier = Modifier.weight(1f).heightIn(min = 48.dp), color = colors.surfaceContainerHigh,
                            shape = tokens.capsule) { pillContent() }
                    }
                    if (state.loading) BrowserIcon(R.drawable.ic_chat_stop, R.string.browser_read_stop) {
                        launch { controller.stopFromToolbar() }
                    } else if (!blank) BrowserIcon(R.drawable.ic_chat_refresh, R.string.host_cap_browser_reload, enabled = !busy) {
                        launch { controller.reloadPage() }
                    }
                    Box {
                        BrowserIcon(R.drawable.ic_session_more, R.string.browser_read_menu, enabled = !busy) { menu = true }
                        ThetaDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            ThetaMenuItem(text = { Text(strings.get(R.string.browser_read_find)) }, enabled = !blank,
                                onClick = { menu = false; find = true })
                            val siteModeLabel = if (state.viewportPreset == BrowserViewportPreset.DESKTOP) {
                                R.string.browser_read_mobile_site
                            } else {
                                R.string.browser_read_desktop_site
                            }
                            ThetaMenuItem(text = { Text(strings.get(siteModeLabel)) }, enabled = !busy,
                                onClick = { menu = false; launch { controller.toggleViewportPreset() } })
                            ThetaMenuItem(text = { Text(strings.get(R.string.browser_read_copy)) }, enabled = address != null,
                                onClick = {
                                    menu = false
                                    if (address != null) launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(String(), address))) }
                                })
                            ThetaMenuItem(text = { Text(strings.get(R.string.browser_read_external)) }, enabled = address != null,
                                onClick = {
                                    menu = false
                                    if (address != null) openMarkdownLink(context, address, strings.get(R.string.markdown_link_failed))
                                })
                            ThetaMenuItem(text = { Text(strings.get(R.string.browser_read_close)) }, enabled = !blank && !busy,
                                onClick = { menu = false; launch { controller.closeFromToolbar() } })
                            ThetaMenuItem(text = { Text(strings.get(R.string.browser_read_clear)) },
                                onClick = { menu = false; confirmClear = true })
                            ThetaMenuItem(text = { Text(strings.get(R.string.browser_read_done)) },
                                onClick = { menu = false; dismiss() })
                        }
                    }
                }
            }
            if (error != 0) Text(strings.get(error), Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                style = MaterialTheme.typography.bodySmall, color = colors.error)
            if (state.fromSources && !editing && !find) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(state.title, Modifier.weight(1f), color = colors.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    ThetaTextButton(onClick = ::dismiss) { Text(strings.get(R.string.browser_read_return_sources)) }
                }
            } else if (state.takeoverReason != null && !editing && !find) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(state.takeoverReason, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    ThetaTextButton(onClick = ::dismiss) { Text(strings.get(R.string.host_cap_browser_takeover_done)) }
                }
            }
            if (state.loading || state.clearingData) ThetaLinearProgress(Modifier.fillMaxWidth())
            Box(Modifier.fillMaxWidth().weight(1f)) {
                page()
                if (blank && !state.loading) Surface(Modifier.fillMaxSize(), color = LocalThetaThemeTokens.current.canvas) {
                    Column(
                        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)) {
                        Surface(shape = CircleShape, color = colors.primaryContainer) {
                            Icon(painterResource(R.drawable.ic_settings_web), null, Modifier.padding(18.dp).size(36.dp),
                                tint = colors.onPrimaryContainer)
                        }
                        Text(strings.get(R.string.browser_read_empty), style = MaterialTheme.typography.headlineSmall)
                        Text(strings.get(R.string.browser_read_engine), color = colors.onSurfaceVariant,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
                        if (!editing) ThetaPrimaryButton(onClick = ::edit, enabled = !busy) { Text(strings.get(R.string.browser_read_start)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun BrowserIcon(icon: Int, label: Int, enabled: Boolean = true, rotation: Float = 0f, action: () -> Unit) {
    ThetaIconButton(onClick = action, enabled = enabled, modifier = Modifier.size(48.dp)) {
        Icon(painterResource(icon), uiStrings().get(label), Modifier.rotate(rotation).size(22.dp))
    }
}

@Composable
private fun RowScope.AddressField(value: TextFieldValue, change: (TextFieldValue) -> Unit, hint: Int,
    submit: () -> Unit, searching: Boolean = false) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val request = remember { FocusRequester() }
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val label = strings.get(hint)
    LaunchedEffect(request) { request.requestFocus() }
    val tokens = LocalThetaThemeTokens.current
    val restingBorder = colors.outlineVariant.copy(alpha = 0.25f)
    val borderColor by animateColorAsState(if (focused) colors.primary else restingBorder, tween(160))
    val borderWidth by animateDpAsState(if (focused) 1.5.dp else 0.5.dp, tween(160))
    val iconTint by animateColorAsState(if (focused) colors.primary else colors.onSurfaceVariant, tween(160))
    val fieldContent: @Composable () -> Unit = {
        Row(
            Modifier.heightIn(min = 48.dp).padding(start = 12.dp, end = if (value.text.isNotEmpty()) 0.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (searching && tokens.hyper) {
                Icon(rememberSymbolPainter(MiuixIcons.Symbol.Search), null, Modifier.size(18.dp), tint = iconTint)
            } else {
                Icon(painterResource(if (searching) R.drawable.ic_chat_search else R.drawable.ic_settings_web),
                    null, Modifier.size(18.dp), tint = iconTint)
            }
            BasicTextField(value, change, Modifier.weight(1f).focusRequester(request)
                .semantics { contentDescription = label },
                singleLine = true,
                interactionSource = source,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface),
                cursorBrush = SolidColor(colors.primary),
                keyboardOptions = KeyboardOptions(keyboardType = if (searching) KeyboardType.Text else KeyboardType.Uri,
                    imeAction = if (searching) ImeAction.Search else ImeAction.Go, autoCorrectEnabled = false),
                keyboardActions = KeyboardActions(onGo = { submit() }, onSearch = { submit() }),
                decorationBox = { inner ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (value.text.isEmpty()) Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                        inner()
                    }
                })
            if (value.text.isNotEmpty()) {
                ThetaIconButton(onClick = { change(TextFieldValue()) }, modifier = Modifier.size(44.dp)) {
                    if (tokens.hyper) {
                        Icon(rememberSymbolPainter(MiuixIcons.Symbol.Close1), strings.get(R.string.chat_search_clear), Modifier.size(18.dp))
                    } else {
                        Icon(painterResource(R.drawable.ic_chat_remove_image), strings.get(R.string.chat_search_clear), Modifier.size(18.dp))
                    }
                }
            }
        }
    }
    if (tokens.hyper) {
        WithSafeSquircle {
            Box(
                Modifier.weight(1f)
                    .squircleSurface(color = tokens.composerContainer, cornerRadius = tokens.capsuleCorner)
                    .squircleBorder(borderWidth, borderColor, cornerRadius = tokens.capsuleCorner),
            ) { fieldContent() }
        }
    } else {
        Surface(
            Modifier.weight(1f),
            color = colors.surfaceContainerHigh,
            shape = tokens.capsule,
            border = if (focused) androidx.compose.foundation.BorderStroke(borderWidth, borderColor) else null,
        ) { fieldContent() }
    }
}

@Composable
private fun RowScope.FindInPage(controller: SharedBrowserController, state: BrowserControllerState, close: () -> Unit) {
    val strings = uiStrings()
    var query by remember { mutableStateOf(TextFieldValue()) }
    var total by remember { mutableIntStateOf(-1) }
    var active by remember { mutableIntStateOf(0) }
    val web = controller.webViewOrNull()
    DisposableEffect(web) {
        onDispose { web?.setFindListener(null); web?.clearMatches() }
    }
    LaunchedEffect(web, query.text, state.loading) {
        total = -1
        web?.clearMatches()
        if (query.text.isBlank() || state.loading || web == null) return@LaunchedEffect
        val input = query.text
        delay(140)
        web.setFindListener { position, count, complete ->
            if (complete && query.text == input) { total = count; active = position + 1 }
        }
        web.findAllAsync(input)
    }
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BrowserIcon(R.drawable.ic_settings_back, R.string.chat_close, action = close)
            AddressField(query, { query = it }, R.string.browser_read_find, { if (total > 0) web?.findNext(true) }, searching = true)
        }
        if (total >= 0) Row(Modifier.fillMaxWidth().padding(start = 16.dp).heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(if (total == 0) strings.get(R.string.browser_read_none) else strings.get(R.string.browser_read_count, active, total),
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.weight(1f))
            BrowserIcon(R.drawable.ic_chat_chevron_down, R.string.browser_read_prev, rotation = 180f,
                enabled = total > 0) { web?.findNext(false) }
            BrowserIcon(R.drawable.ic_chat_chevron_down, R.string.browser_read_next, enabled = total > 0) { web?.findNext(true) }
        }
    }
}
