package io.github.bytejuno.thetacore.sdk

import androidx.compose.runtime.Composable

/**
 * Optional native presentation for an [ExternalSessionGroup]. Keep [SessionDetail] for older
 * hosts. Present is scoped to the admitted plugin page. Use effects keyed by the remote ID to
 * subscribe and cancel work. The host never exposes its local conversation or execution context.
 */
interface RemoteSessionProvider : ExternalSessionGroup {
    @Composable
    fun Present(sessionId: String, host: RemoteSessionHost)
}

interface RemoteSessionHost {
    /** Replace the selected ID within this group, including after a server-side resume. */
    fun select(sessionId: String)
    fun close()

    /** Protocol-specific UI (queue, completion suggestions) sits directly above the editor. */
    @Composable
    fun Conversation(
        state: RemoteConversation,
        actions: RemoteConversationActions,
        accessories: @Composable () -> Unit = {},
    )
}

/** ID is opaque and scoped to the provider instance. Never include credentials. */
data class RemoteConversation(
    val sessionId: String,
    val title: String,
    val subtitle: String,
    val messages: List<RemoteChatItem>,
    val approvals: List<RemoteApproval> = emptyList(),
    val loading: Boolean = false,
    val running: Boolean = false,
    val busy: Boolean = false,
    val readOnly: Boolean = false,
    val notice: String = "",
    val error: String = "",
    val model: String = "",
    val details: List<String> = emptyList(),
    val draft: String = "",
)

enum class RemoteChatKind { USER, ASSISTANT, REASONING, TOOL, NOTICE }
enum class RemoteToolState { UNKNOWN, RUNNING, SUCCEEDED, FAILED }

data class RemoteChatItem(
    val id: String,
    val kind: RemoteChatKind,
    val text: String,
    val title: String = "",
    val detail: String = "",
    val toolState: RemoteToolState = RemoteToolState.UNKNOWN,
    val timestampMillis: Long? = null,
    val inspect: (() -> Unit)? = null,
)

data class RemoteQuestion(
    val id: String,
    val prompt: String,
    val options: List<String> = emptyList(),
    val multiple: Boolean = false,
    val descriptions: List<String> = emptyList(),
)

data class RemoteChoice(val id: String, val label: String, val primary: Boolean = false, val reject: Boolean = false)

/** The provider must recheck the request and session immediately before dispatch. */
data class RemoteApproval(
    val id: String,
    val title: String,
    val detail: String,
    val choices: List<RemoteChoice>,
    val questions: List<RemoteQuestion> = emptyList(),
    val respond: suspend (choiceId: String, answers: Map<String, List<String>>) -> Unit,
)

/** Semantic icon roles let the host render its own icon set in both themes. */
enum class RemoteActionIcon { MORE, SESSIONS, FILES, CHANGES, DESKTOP, TERMINAL, WEB, DELIVERY, DRAFTS, SCHEDULE, CLEAR }

/** Actions require write access by default. Only side-effect-free navigation opts out. */
data class RemoteChatAction(
    val label: String,
    val writes: Boolean = true,
    val icon: RemoteActionIcon = RemoteActionIcon.MORE,
    val invoke: () -> Unit,
)

/**
 * Null actions are unsupported. Callbacks run on Main and must switch dispatcher for blocking IO.
 * The provider owns the draft. Clear it only after acknowledged delivery to the intended session.
 */
data class RemoteConversationActions(
    val edit: (String) -> Unit,
    val send: (suspend (String) -> Unit)? = null,
    val stop: (suspend () -> Unit)? = null,
    val refresh: (() -> Unit)? = null,
    val older: (() -> Unit)? = null,
    val configure: (() -> Unit)? = null,
    val create: (() -> Unit)? = null,
    val shortcuts: List<RemoteChatAction> = emptyList(),
    /** An explicit resume/takeover replaces all other writes. A server read-only lock still wins. */
    val requestControl: RemoteChatAction? = null,
)
