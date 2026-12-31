package io.github.bytejuno.thetacore.memory

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.settings.*
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun LearningProposalsScreen(
    coordinator: LearningProposalCoordinator,
    onBack: () -> Unit,
) {
    val strings = uiStrings()
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val book by coordinator.store.data.collectAsState(initial = LearningProposalBook())

    var historyTab by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<LearningProposal?>(null) }
    var draftText by remember { mutableStateOf(String()) }
    var draftCategory by remember { mutableStateOf(String()) }

    val pending = remember(book.proposals) {
        book.proposals.filter { it.status == ProposalStatus.PENDING || it.status == ProposalStatus.FAILED }
    }
    val resolved = remember(book.proposals) {
        book.proposals.filter { it.status == ProposalStatus.APPROVED || it.status == ProposalStatus.REJECTED }
    }
    val visible = if (historyTab) resolved else pending

    fun runAction(block: suspend () -> String?) {
        if (busy) return
        busy = true
        notice = null
        scope.launch {
            try {
                notice = withContext(Dispatchers.IO) { block() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                notice = strings.get(R.string.memory_storage_error)
            } finally {
                busy = false
            }
        }
    }

    SettingsPage(
        title = strings.get(R.string.learning_proposals_title),
        onBack = onBack,
        canGoBack = !busy,
    ) {
        ThetaSegmentedTabs(
            labels = listOf(
                strings.get(R.string.learning_tab_pending, pending.size),
                strings.get(R.string.learning_tab_history, resolved.size),
            ),
            selectedIndex = if (historyTab) 1 else 0,
            onSelect = { historyTab = it == 1 },
            enabled = !busy,
            compact = true,
            contentPadding = PaddingValues(0.dp),
        )
        SettingsTabBody(historyTab) {
            if (!historyTab && pending.count { it.status == ProposalStatus.PENDING } > 1) {
                ThetaSecondaryButton(
                    onClick = {
                        runAction {
                            val (ok, fail) = coordinator.approveAllPending()
                            strings.get(R.string.learning_batch_notice, ok, fail)
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(strings.get(R.string.learning_approve_all))
                }
            }
            if (historyTab && resolved.isNotEmpty()) {
                ThetaSecondaryButton(
                    onClick = {
                        runAction {
                            val removed = coordinator.store.clearResolved()
                            strings.get(R.string.learning_cleared_notice, removed)
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(strings.get(R.string.learning_clear_history))
                }
            }
            if (busy) ThetaLinearProgress(Modifier.fillMaxWidth())
            notice?.let { message ->
                Text(
                    message,
                    Modifier.padding(horizontal = 4.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.primary,
                )
            }
            if (visible.isEmpty()) {
                SettingsEmptyStateCard(
                    icon = R.drawable.ic_settings_memory,
                    title = strings.get(if (historyTab) R.string.learning_empty_history_title else R.string.learning_empty_pending_title),
                    message = strings.get(if (historyTab) R.string.learning_empty_history_hint else R.string.learning_empty_pending_hint),
                    actionLabel = null,
                    actionEnabled = false,
                    onAction = {},
                )
            } else {
                visible.forEach { proposal ->
                    key(proposal.id) {
                        SettingsCard {
                            Column(
                                Modifier.fillMaxWidth().padding(tokens.pageInset),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    SettingsStatusBadge(strings.get(proposalKindLabel(proposal.kind)), positive = proposal.kind == LearningProposalKind.SKILL_CREATE)
                                    SettingsStatusBadge(
                                        strings.get(proposalStatusLabel(proposal.status)),
                                        positive = proposal.status == ProposalStatus.APPROVED,
                                    )
                                }
                                Text(proposal.title, style = MaterialTheme.typography.titleMedium)
                                if (proposal.rationale.isNotBlank()) {
                                    Text(proposal.rationale, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                                }
                                if (proposal.kind == LearningProposalKind.SKILL_CREATE) {
                                    if (proposal.skillDescription.isNotBlank()) {
                                        Text(proposal.skillDescription, style = MaterialTheme.typography.bodyMedium)
                                    }
                                    SettingsCodeBlock(proposal.skillMarkdown.take(600))
                                } else if (proposal.content.isNotBlank()) {
                                    Text(proposal.content, style = MaterialTheme.typography.bodyMedium)
                                }
                                proposal.appliedRef?.let { ref ->
                                    Text(
                                        strings.get(R.string.learning_applied_ref, ref),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.primary,
                                    )
                                }
                                proposal.errorMessage?.let { err ->
                                    Text(err, style = MaterialTheme.typography.bodySmall, color = colors.error)
                                }
                                if (proposal.status == ProposalStatus.PENDING || proposal.status == ProposalStatus.FAILED) {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        ThetaPrimaryButton(
                                            onClick = {
                                                runAction {
                                                    val result = coordinator.approve(proposal.id)
                                                    if (result.status == ProposalStatus.APPROVED) {
                                                        strings.get(R.string.learning_applied_notice)
                                                    } else result.errorMessage
                                                }
                                            },
                                            enabled = !busy,
                                            modifier = Modifier.testTag(MemoryUiKeys.PROPOSAL_APPROVE),
                                        ) {
                                            Text(strings.get(if (proposal.status == ProposalStatus.FAILED) R.string.learning_retry else R.string.learning_approve))
                                        }
                                        if (proposal.kind != LearningProposalKind.MEMORY_DELETE) {
                                            ThetaSecondaryButton(
                                                onClick = {
                                                    editing = proposal
                                                    draftText = if (proposal.kind == LearningProposalKind.SKILL_CREATE) proposal.skillMarkdown else proposal.content
                                                    draftCategory = proposal.category
                                                },
                                                enabled = !busy,
                                            ) {
                                                Text(strings.get(R.string.learning_edit_approve))
                                            }
                                        }
                                        ThetaTextButton(
                                            onClick = {
                                                runAction {
                                                    coordinator.reject(proposal.id)
                                                    strings.get(R.string.learning_rejected_notice)
                                                }
                                            },
                                            enabled = !busy,
                                            modifier = Modifier.testTag(MemoryUiKeys.PROPOSAL_REJECT),
                                        ) {
                                            Text(strings.get(R.string.learning_reject))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    editing?.let { target ->
        val isSkill = target.kind == LearningProposalKind.SKILL_CREATE
        ThetaDialog(
            title = strings.get(R.string.learning_edit_dialog_title),
            onDismissRequest = { if (!busy) editing = null },
            confirmLabel = strings.get(R.string.learning_approve),
            onConfirm = {
                val edited = draftText
                val editedCat = draftCategory
                editing = null
                runAction {
                    val result = coordinator.approve(
                        id = target.id,
                        editedContent = if (isSkill) null else edited,
                        editedCategory = if (target.kind == LearningProposalKind.MEMORY_ADD || target.kind == LearningProposalKind.MEMORY_UPDATE) editedCat else null,
                        editedMarkdown = if (isSkill) edited else null,
                    )
                    if (result.status == ProposalStatus.APPROVED) strings.get(R.string.learning_applied_notice)
                    else result.errorMessage
                }
            },
            confirmEnabled = !busy && draftText.isNotBlank(),
            dismissLabel = strings.get(R.string.cancel),
            onDismiss = { if (!busy) editing = null },
            wide = true,
        ) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (target.kind == LearningProposalKind.MEMORY_ADD || target.kind == LearningProposalKind.MEMORY_UPDATE) {
                    ThetaTextField(
                        draftCategory,
                        { if (it.length <= 64) draftCategory = it },
                        Modifier.fillMaxWidth(),
                        singleLine = true,
                        enabled = !busy,
                        label = { Text(strings.get(R.string.memory_category)) },
                    )
                }
                ThetaTextField(
                    draftText,
                    {
                        val limit = if (isSkill) MAX_PROPOSAL_SKILL_MARKDOWN_CHARS else 2000
                        if (it.length <= limit) draftText = it
                    },
                    Modifier.fillMaxWidth().testTag(MemoryUiKeys.PROPOSAL_EDIT_INPUT),
                    minLines = if (isSkill) 6 else 3,
                    enabled = !busy,
                    label = {
                        Text(strings.get(if (isSkill) R.string.learning_edit_skill_markdown else R.string.memory_content))
                    },
                )
            }
        }
    }
}

private fun proposalKindLabel(kind: LearningProposalKind): Int = when (kind) {
    LearningProposalKind.MEMORY_ADD -> R.string.learning_kind_memory_add
    LearningProposalKind.MEMORY_UPDATE -> R.string.learning_kind_memory_update
    LearningProposalKind.MEMORY_DELETE -> R.string.learning_kind_memory_delete
    LearningProposalKind.MEMORY_BLOCK -> R.string.learning_kind_memory_block
    LearningProposalKind.SKILL_CREATE -> R.string.learning_kind_skill
}

private fun proposalStatusLabel(status: ProposalStatus): Int = when (status) {
    ProposalStatus.PENDING -> R.string.learning_status_pending
    ProposalStatus.APPROVED -> R.string.learning_status_approved
    ProposalStatus.REJECTED -> R.string.learning_status_rejected
    ProposalStatus.FAILED -> R.string.learning_status_failed
}
