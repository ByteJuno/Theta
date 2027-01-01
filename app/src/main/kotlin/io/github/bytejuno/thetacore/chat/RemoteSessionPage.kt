package io.github.bytejuno.thetacore.chat

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.sdk.*
import io.github.bytejuno.thetacore.sdk.ui.LocalThetaPageBack
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal class RemoteRoute(
    val provider: RemoteSessionProvider,
    val id: String,
    val close: () -> Unit,
    val current: () -> Boolean,
)

// Provider equality is identity-based even if two plugins implement value equality.
private class ProviderIdentity(private val provider: RemoteSessionProvider) {
    override fun equals(other: Any?) = other is ProviderIdentity && other.provider === provider
    override fun hashCode() = System.identityHashCode(provider)
}

internal val LocalRemoteRoute = compositionLocalOf<RemoteRoute?> { null }

internal class RemotePresentation(
    val state: RemoteConversation,
    val drawer: ChatUiSnapshot,
    val navigation: ChatUiActions,
    val label: String,
    val availability: ChatComposerAvailability,
    val configure: (() -> Unit)?,
    val create: (() -> Unit)?,
    val refresh: (() -> Unit)?,
    val older: (() -> Unit)?,
    val shortcuts: List<RemoteChatAction>,
    val accessories: @Composable () -> Unit,
    val respond: (RemoteApproval, RemoteChoice, Map<String, List<String>>) -> Unit,
    val scroll: LazyListState,
    val rows: List<RemoteTimelineRow>,
    val expanded: Set<String>,
    val toggle: (String) -> Unit,
    val jump: (Int?) -> Unit,
    val error: String?,
)

internal fun RemoteConversation.writable() = !loading && !busy && !readOnly

internal fun RemoteConversation.availability(actions: RemoteConversationActions): ChatComposerAvailability {
    val edit = writable() && actions.requestControl == null
    val send = edit && actions.send != null && draft.isNotBlank()
    return ChatComposerAvailability(edit, false, send, edit && running && actions.stop != null && !send)
}

@Composable
internal fun RemoteSessionPage(route: RemoteRoute, local: ChatUiSnapshot, navigation: ChatUiActions) {
    val provider = route.provider
    key(ProviderIdentity(provider), route.id) {
        val latestRoute by rememberUpdatedState(route)
        val latestNavigation by rememberUpdatedState(navigation)
        val latestDrawer by rememberUpdatedState(local)
        val host = remember {
            object : RemoteSessionHost {
                var attached = true
                fun active() = attached && latestRoute.current()
                override fun close() {
                    if (active()) latestRoute.close()
                }
                override fun select(sessionId: String) {
                    if (active() && sessionId.isNotBlank() && sessionId != route.id) {
                        latestNavigation.openExternalSession(provider, sessionId)
                    }
                }
                @Composable
                override fun Conversation(
                    state: RemoteConversation,
                    actions: RemoteConversationActions,
                    accessories: @Composable () -> Unit,
                ) {
                    if (state.sessionId != route.id) {
                        androidx.compose.material3.Text(uiStrings().get(R.string.remote_failure))
                        return
                    }
                    NativeConversation(latestRoute, latestDrawer, latestNavigation, state, actions, accessories, ::active)
                }
            }
        }
        DisposableEffect(host) { onDispose { host.attached = false } }
        BackHandler { host.close() }
        CompositionLocalProvider(LocalThetaPageBack provides host::close, LocalRemoteRoute provides route) {
            provider.Present(route.id, host)
        }
    }
}

@Composable
private fun NativeConversation(
    route: RemoteRoute,
    local: ChatUiSnapshot,
    navigation: ChatUiActions,
    state: RemoteConversation,
    commands: RemoteConversationActions,
    accessories: @Composable () -> Unit,
    active: () -> Boolean,
) {
    val scope = rememberCoroutineScope()
    val strings = uiStrings()
    var mutating by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    val latest by rememberUpdatedState(state)
    val callbacks by rememberUpdatedState(commands)
    val scroll = rememberLazyListState()
    val visible = state.copy(busy = state.busy || mutating, readOnly = state.readOnly || commands.requestControl != null)
    val availability = visible.availability(commands)
    fun writable() = active() && !mutating && latest.writable() && callbacks.requestControl == null
    fun write(operation: suspend () -> Unit) {
        if (!writable()) return
        mutating = true
        failure = null
        scope.launch {
            try {
                if (active() && latest.writable() && callbacks.requestControl == null) operation()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                failure = strings.get(R.string.remote_failure)
            } finally {
                mutating = false
            }
        }
    }
    fun leave(action: () -> Unit) {
        if (active()) {
            route.close()
            action()
        }
    }
    // Only the drawer receives the local navigation callbacks. A remote message, slash command,
    // approval or draft can never fall through to the local agent or its tools.
    val drawerActions = navigation.copy(
        newSession = { leave(navigation.newSession) },
        selectSession = { id -> leave { navigation.selectSession(id) } },
        openConversationMatch = navigation.openConversationMatch?.let { open ->
            { group, query, hit -> leave { open(group, query, hit) } }
        },
        followUpArchivedSession = { id -> leave { navigation.followUpArchivedSession(id) } },
        promoteArchivedSession = { id -> leave { navigation.promoteArchivedSession(id) } },
        plugins = { leave(navigation.plugins) },
        settings = { leave(navigation.settings) },
        providers = { leave(navigation.providers) },
        characters = navigation.characters?.let { { leave(it) } },
        personas = { leave(navigation.personas) },
        automation = { leave(navigation.automation) },
        workspace = { leave(navigation.workspace) },
        memory = { leave(navigation.memory) },
        generatedGallery = navigation.generatedGallery?.let { { leave(it) } },
        openTerminal = navigation.openTerminal?.let { { leave(it) } },
        openSkills = navigation.openSkills?.let { { leave(it) } },
        openExternalSession = { group, id -> if (active()) navigation.openExternalSession(group, id) },
    )
    var expanded by remember { mutableStateOf(emptySet<String>()) }
    val rows = remember(visible.messages, expanded, visible.running) { remoteTimeline(visible.messages, expanded, visible.running) }
    val remote = RemotePresentation(
        visible, local, drawerActions,
        listOf(route.provider.groupTitle, state.subtitle, state.model).filter(String::isNotBlank)
            .distinctBy(String::lowercase).joinToString(strings.get(R.string.remote_separator)),
        availability,
        commands.configure?.takeIf { visible.writable() }?.let { { if (writable()) it() } },
        commands.create?.takeUnless { visible.busy }?.let { { if (active() && !mutating) it() } },
        commands.refresh?.takeUnless { mutating || state.loading }?.let { { if (active() && !mutating) it() } },
        commands.older?.let { { if (active()) it() } },
        listOfNotNull(commands.requestControl?.takeIf { state.writable() && !mutating }?.let { acquire ->
            acquire.copy(invoke = {
                if (active() && !mutating && latest.writable()) callbacks.requestControl?.invoke?.invoke()
            })
        }) + commands.shortcuts.filter { !it.writes || visible.writable() }.map { shortcut ->
            shortcut.copy(invoke = { if (active() && (!shortcut.writes || writable())) shortcut.invoke() })
        },
        accessories,
        respond = { request, choice, answers ->
            write {
                if (latest.approvals.any { it === request } && choice in request.choices) {
                    request.respond(choice.id, answers)
                }
            }
        },
        scroll = scroll,
        rows = rows,
        expanded = expanded,
        toggle = { key -> expanded = if (key in expanded) expanded - key else expanded + key },
        jump = { index -> scope.launch { scroll.animateScrollToItem(rows.scrollTarget(index, visible.hasStatusRow)) } },
        error = failure,
    )
    val times = remember(state.messages) {
        state.messages.mapIndexedNotNull { i, item -> item.timestampMillis?.let { i.toLong() to it } }.toMap()
    }
    val snapshot = ChatUiSnapshot(
        chat = ChatState(sessionId = route.id, loading = state.loading, active = state.running,
            forkBlocked = true, messageTimes = times),
        models = io.github.bytejuno.thetacore.provider.ModelSelectionState(), approval = ChatApprovalSettings(),
        persona = ChatPersonaState(), stream = "",
        draft = ChatDraftSnapshot(state.draft, emptyList(), null), enabledPlugins = 0, remote = remote,
    )
    val actions = ChatUiActions(
        newSession = remote.create ?: {}, selectSession = {}, deleteSession = {}, moreSessions = {},
        older = {}, latest = {}, olderReplies = {}, continueSavedStep = {},
        edit = { if (writable()) callbacks.edit(it) },
        speechEdits = SpeechEdits(append = { if (writable()) callbacks.edit(latest.draft + it.edited) }),
        removeImage = {}, gallery = {}, camera = {},
        send = {
            val text = state.draft
            if (availability.send && latest.draft == text) write {
                if (latest.draft == text) callbacks.send?.invoke(text)
            }
        },
        stop = { if (availability.stop && latest.running) write { callbacks.stop?.invoke() } },
        plugins = {}, settings = {}, providers = {}, selectModel = {}, selectPersona = {}, reloadPersona = {},
        decide = { _, _, _ -> }, resolve = { _, _, _ -> }, recover = { _, _, _, _ -> }, input = { _, _, _ -> },
        userImage = { _, _ -> null }, generatedImage = { _, _ -> null },
    )
    io.github.bytejuno.thetacore.ui.theme.ThetaSelectionFade(route.id) {
        DefaultChatSurface(snapshot, actions)
    }
}
