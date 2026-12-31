package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.ui.theme.Corner
import io.github.bytejuno.thetacore.ui.theme.ThetaActionGroup
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.ui.theme.thetaCorner
import io.github.bytejuno.thetacore.ui.theme.thetaShape
import top.yukonga.miuix.kmp.squircle.squircleSurface
import io.github.bytejuno.thetacore.ui.theme.WithSafeSquircle
import io.github.bytejuno.thetacore.ui.theme.ThetaMonospace
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.chat.markdown.chatStepStyle
import io.github.bytejuno.thetacore.uiStrings
import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.agent.protocol.*
import io.github.bytejuno.thetacore.agent.mcp.MCP_PROGRESS_RUNNING
import io.github.bytejuno.thetacore.plugin.PluginToolProgress
import io.github.bytejuno.thetacore.plugin.ToolInputRequest
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.ui.theme.LocalThetaThemeTokens
import io.github.bytejuno.thetacore.ui.theme.thetaPress
import io.github.bytejuno.thetacore.ui.theme.ThetaLinearProgress
import io.github.bytejuno.thetacore.ui.theme.ThetaExpandChevron
import io.github.bytejuno.thetacore.ui.theme.ThetaPrimaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaSecondaryButton

internal fun toolState(record: InvocationRecord?): Int = when {
    record == null -> R.string.chat_tool_pending
    record.pending != null -> R.string.chat_tool_approval
    record.result?.effect == Effect.UNKNOWN || record.recoveryPending -> R.string.chat_tool_unknown
    record.state == Status.RUNNING -> R.string.chat_tool_running
    record.state == Status.SUCCEEDED -> R.string.chat_tool_complete
    record.state == Status.REJECTED -> R.string.chat_tool_rejected
    record.state == Status.CANCELLED -> R.string.chat_stopped
    record.state in setOf(Status.FAILED, Status.TIMED_OUT, Status.LOST) -> R.string.chat_tool_failed
    else -> R.string.chat_tool_pending
}
internal fun showApproval(record: InvocationRecord): Boolean = record.pending != null && !record.input.unattended

internal fun forceToolExpanded(record: InvocationRecord?, inputRequired: Boolean = false): Boolean =
    record?.pending != null ||
        record?.result?.effect == Effect.UNKNOWN ||
        record?.recoveryPending == true ||
        record?.state in setOf(Status.FAILED, Status.TIMED_OUT, Status.LOST, Status.REJECTED) ||
        record?.input?.definition?.toolKey == IMAGE_TOOL_KEY || inputRequired

@Composable
internal fun ToolCard(
    call: ContentPart.ToolCall,
    record: InvocationRecord?,
    progress: PluginToolProgress?,
    inputRequest: ToolInputRequest?,
    recovery: RecoveryRequest?,
    allowRootLongTerm: Boolean,
    actions: ChatUiActions,
    inTimeline: Boolean = false,
    durationMillis: Long? = null,
    callNumber: Int? = null,
    settledIssue: Boolean = false,
    onDisclosure: ((Boolean) -> Unit)? = null,
) {
    val strings = uiStrings()
    var expanded by rememberSaveable(call.binding.callId) { mutableStateOf(false) }
    val forced = forceToolExpanded(record, inputRequest != null) || recovery != null
    val visible = expanded || forced
    val toolName = builtinToolTitle(call.name, record)?.let { strings.get(it) } ?: call.name
    val title = if (callNumber != null) strings.get(R.string.timeline_call_number, toolName, callNumber) else toolName
    val toolKey = record?.input?.definition?.toolKey
    val compactObservation = inTimeline || isCompactObservationTool(record?.input?.definition?.builtinToolKey)
    val effectiveArgsJson = if (record?.input?.catalogMetaTool != null) {
        record.executionArgs ?: io.github.bytejuno.thetacore.agent.ledger.extractCatalogCallArgs(call.argsJson) ?: call.argsJson
    } else {
        call.argsJson
    }
    val argPreview = remember(toolKey, effectiveArgsJson) { toolTimelineArgPreview(toolKey, effectiveArgsJson) }
    val onExpandItem = LocalOnChatItemExpand.current
    val elapsed = durationMillis?.takeIf { it > 0 }?.let { strings.get(R.string.timeline_duration, it / 1000.0) }
    if (record != null && record.input.definition?.builtinToolKey == io.github.bytejuno.thetacore.subagent.BUILTIN_SUBAGENT_KEY &&
        actions.subagentReports != null && inputRequest == null && recovery == null && record.pending == null &&
        record.result?.effect != Effect.UNKNOWN && !record.recoveryPending && !record.restartRequired &&
        (record.state == Status.RUNNING || record.hasSubagentReceipt(record.input.sessionId))) {
        key(record.input.sessionId, record.callId) {
            SubagentCard(title, record, elapsed, actions.subagentReports)
        }
        return
    }
    // Keep the same disclosure row mounted. Only its body grows; duration, title and the
    // timeline node never move into a second card when the user inspects an operation.
    if (!visible || (compactObservation && !forced)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (compactObservation) {
                val colors = MaterialTheme.colorScheme
                val running = record?.state == Status.RUNNING
                val status = strings.get(toolState(record))
                val rowSource = remember { MutableInteractionSource() }
                val hyper = LocalThetaThemeTokens.current.hyper
                Row(
                    Modifier.fillMaxWidth()
                        .thetaPress(true, rowSource)
                        .semantics { stateDescription = status }
                        .clickable(role = Role.Button, onClickLabel = strings.get(if (expanded) R.string.chat_collapse else R.string.chat_tool_details),
                            interactionSource = rowSource, indication = if (hyper) null else ripple()) {
                            if (!expanded) onExpandItem()
                            expanded = !expanded
                            onDisclosure?.invoke(expanded)
                        }
                        .heightIn(min = TimelineRowHeight)
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        buildAnnotatedString {
                            val label = when {
                                argPreview != null -> formatTimelineToolTitle(title, argPreview)
                                record?.isTimelineSuccess() == true -> title
                                else -> strings.get(R.string.chat_tool_capsule, title, status)
                            }
                            append(label)
                            val start = label.indexOf(title)
                            if (start >= 0) addStyle(SpanStyle(color = if (running) colors.primary else colors.onSurface,
                                fontWeight = FontWeight.SemiBold), start, start + title.length)
                        },
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium.chatStepStyle(),
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (argPreview != null && record?.state != Status.SUCCEEDED) Text(status,
                        style = MaterialTheme.typography.labelSmall, color = if (running) colors.primary else colors.onSurfaceVariant)
                    if (elapsed != null) Text(elapsed, style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant)
                    ThetaExpandChevron(expanded, Modifier.padding(end = 4.dp).size(13.dp))
                }
            } else ChatToolPill(title, toolState(record)) { expanded = true }
            if (record?.state == Status.RUNNING && progress != null) {
                if (progress.text.isNotBlank()) {
                    Text(
                        if (record.input.definition?.source == Source.MCP && progress.text == MCP_PROGRESS_RUNNING)
                            strings.get(R.string.mcp_running) else progress.text,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = if (compactObservation && !expanded) 1 else Int.MAX_VALUE,
                        softWrap = !compactObservation || expanded,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                progress.fraction?.let { fraction ->
                    ThetaLinearProgress(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                }
            }
            ScreenPermissionReminder(record, actions.devicePermissions)
            if (expanded) {
                if (record?.state == Status.SUCCEEDED) {
                    SkillDiscoveryResults(record.input.definition?.builtinToolKey, record.result?.text)
                }
                TimelineToolDetails(call.name.takeUnless { it == toolName }, effectiveArgsJson, record?.result?.text)
            }
        }
        return
    }
    val attention = record?.let { it.pending != null || it.result?.effect == Effect.UNKNOWN || it.recoveryPending ||
        it.state in setOf(Status.FAILED, Status.TIMED_OUT, Status.LOST, Status.REJECTED) } == true ||
        inputRequest != null || recovery != null
    val actionRequired = record?.pending != null ||
        record?.recoveryPending == true || inputRequest != null || recovery != null
    var rawExpanded by rememberSaveable(call.binding.callId) { mutableStateOf(false) }
    val imageCall = record?.input?.definition?.toolKey == IMAGE_TOOL_KEY
    val showRaw = if (attention || imageCall) rawExpanded || actionRequired else !rawExpanded
    val summary = remember(record?.result?.text, attention, compactObservation) {
        if (attention && !compactObservation) record?.result?.text?.let(::toolFailureSummary) else null
    }
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val compactIssue = compactObservation && attention && !actionRequired && !imageCall
    // Keep the original failure label and disclosure. Only the visual emphasis changes.
    val quiet = inTimeline && settledIssue && !actionRequired && record?.result?.effect == Effect.NONE
    val alert = attention && !quiet
    val details: @Composable () -> Unit = {
        Column(if (compactIssue) Modifier.fillMaxWidth() else Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(if (compactIssue) 2.dp else 8.dp)) {
            if (!compactIssue && elapsed != null) Text(elapsed, style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant)
            if (attention) {
                val toggle = if (actionRequired) Modifier else Modifier.timelineToggle(showRaw) { rawExpanded = !showRaw }
                Row(Modifier.fillMaxWidth().then(toggle).heightIn(min = if (compactIssue) TimelineRowHeight else 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (!compactIssue && alert) Box(Modifier.size(6.dp).background(colors.error, CircleShape))
                    Text(
                        if (compactIssue && argPreview != null) formatTimelineToolTitle(title, argPreview) else title,
                        Modifier.weight(1f),
                        style = if (compactIssue) MaterialTheme.typography.bodyMedium.chatStepStyle() else MaterialTheme.typography.titleSmall,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (compactIssue && elapsed != null) Text(elapsed, style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant)
                    if (compactIssue || quiet) Text(strings.get(toolState(record)), style = MaterialTheme.typography.labelSmall,
                        color = if (quiet) colors.onSurfaceVariant else colors.error)
                    else Surface(color = colors.errorContainer, shape = CircleShape) {
                        Text(strings.get(toolState(record)), Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.labelSmall, color = colors.onErrorContainer)
                    }
                    if (!actionRequired) {
                        if (!showRaw) Text(strings.get(R.string.chat_tool_details),
                            style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                        ThetaExpandChevron(showRaw, Modifier.size(14.dp))
                    }
                }
                if (!compactIssue && !actionRequired && !showRaw && summary != null) {
                    val message = toolFailureMessageRes(summary)?.let { strings.get(it) } ?: summary
                    Text(message, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            } else {
                Row(Modifier.fillMaxWidth().timelineToggle(showRaw) {
                    if (!forced) expanded = false else rawExpanded = !rawExpanded
                }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    if (record == null || !record.state.terminal || record.pending != null) ChatRunIndicator(toolState(record))
                    else Text(strings.get(toolState(record)), style = MaterialTheme.typography.labelSmall)
                    ThetaExpandChevron(showRaw)
                }
            }
            if (record?.state == Status.SUCCEEDED) {
                SkillDiscoveryResults(record.input.definition?.builtinToolKey, record.result?.text)
            }
            if (showRaw && !compactIssue && toolName != call.name) SelectionContainer {
                Text(call.name, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            ScreenPermissionReminder(record, actions.devicePermissions)
            if (record?.state == Status.RUNNING && progress != null) {
                if (progress.text.isNotBlank()) {
                    Text(if (record.input.definition?.source == Source.MCP && progress.text == MCP_PROGRESS_RUNNING)
                        strings.get(R.string.mcp_running) else progress.text, style = MaterialTheme.typography.bodySmall)
                }
                progress.fraction?.let { fraction ->
                    ThetaLinearProgress(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                }
            }
            if (record?.state == Status.RUNNING && inputRequest != null) {
                if (record.input.definition?.builtinToolKey == io.github.bytejuno.thetacore.memory.FOCUS_UPDATE) {
                    val host = androidx.compose.ui.platform.LocalContext.current.applicationContext as? io.github.bytejuno.thetacore.ThetaApplication
                    val review = host?.focusReviews?.find(record.callId, record.input.sessionId, record.input.runId)
                    key(inputRequest.id) {
                        io.github.bytejuno.thetacore.memory.FocusReviewCard(review) { answer ->
                            actions.input(record.callId, inputRequest.id, answer)
                        }
                    }
                } else if (record.input.definition?.builtinToolKey == io.github.bytejuno.thetacore.memory.MEMORY_FORGET_KEY) {
                    val host = androidx.compose.ui.platform.LocalContext.current.applicationContext as? io.github.bytejuno.thetacore.ThetaApplication
                    val review = host?.forgetReviews?.find(record.callId, record.input.sessionId, record.input.runId)
                    key(inputRequest.id) {
                        io.github.bytejuno.thetacore.memory.ForgetReviewCard(review) { answer ->
                            actions.input(record.callId, inputRequest.id, answer)
                        }
                    }
                } else if (record.input.definition?.builtinToolKey == io.github.bytejuno.thetacore.subagent.BUILTIN_SUBAGENT_KEY) {
                    val host = androidx.compose.ui.platform.LocalContext.current.applicationContext as? io.github.bytejuno.thetacore.ThetaApplication
                    val review = host?.builtinSubagents?.forkReviews?.find(record.callId, record.input.sessionId, record.input.runId)
                    key(inputRequest.id) {
                        io.github.bytejuno.thetacore.subagent.ForkReviewCard(review) { answer ->
                            actions.input(record.callId, inputRequest.id, answer)
                        }
                    }
                } else ToolInputForm(inputRequest) { answer -> actions.input(call.binding.callId, inputRequest.id, answer) }
            }
            if (imageCall) {
                if (record.result?.text != IMAGE_COMPLETE) imageResultLabel(record)?.let { Text(strings.get(it)) }
                if (shouldLoadChatImage(record)) ChatImage(record, actions)
            }
            if (record != null && showApproval(record)) {
                val approval = requireNotNull(record.pending)
                val canGrantMultiCall = canGrantMultiCallApproval(approval, allowRootLongTerm, toolKey)
                Text(strings.get(R.string.chat_approval_warning), style = MaterialTheme.typography.titleSmall)
                val riskLabel = strings.get(when (approval.risk) {
                    Risk.READ -> R.string.chat_risk_read
                    Risk.WRITE -> R.string.chat_risk_write
                    Risk.DEVICE_CONTROL -> R.string.chat_risk_device
                    Risk.ROOT -> R.string.chat_risk_root
                })
                if (tokens.hyper) {
                    WithSafeSquircle {
                        Box(Modifier.squircleSurface(color = colors.errorContainer, cornerRadius = tokens.statusCorner)) {
                            Text(riskLabel, Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                style = MaterialTheme.typography.labelMedium, color = colors.onErrorContainer)
                        }
                    }
                } else {
                    Surface(color = colors.errorContainer, shape = tokens.statusShape) {
                        Text(riskLabel, Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            style = MaterialTheme.typography.labelMedium, color = colors.onErrorContainer)
                    }
                }
                if (toolKey == STORY_WRITE) {
                    if (clearsStoryMemory(effectiveArgsJson)) {
                        Text(strings.get(R.string.story_memory_clear_review), color = MaterialTheme.colorScheme.error)
                    }
                    SelectionContainer { Text(effectiveArgsJson) }
                } else if (toolKey == io.github.bytejuno.thetacore.utility.DEVICE_SETTINGS_KEY) {
                    SelectionContainer { Text(deviceSettingsReview(effectiveArgsJson, strings) ?: effectiveArgsJson) }
                } else if (toolKey == io.github.bytejuno.thetacore.personal.ACTIVITY_SUMMARY_KEY) {
                    SelectionContainer { Text(io.github.bytejuno.thetacore.personal.activityReview(effectiveArgsJson, strings)) }
                } else if (toolKey == io.github.bytejuno.thetacore.personal.PERSONAL_SEARCH_KEY) {
                    SelectionContainer { Text(io.github.bytejuno.thetacore.personal.personalReview(effectiveArgsJson, strings)) }
                } else if (toolKey == io.github.bytejuno.thetacore.calendar.CALENDAR_APPLY) {
                    val review = remember(effectiveArgsJson, strings) { calendarReview(effectiveArgsJson, strings) }
                    SelectionContainer { Text(review ?: effectiveArgsJson) }
                } else if (toolKey == io.github.bytejuno.thetacore.appfunctions.APP_FUNCTION_EXECUTE) {
                    Text(strings.get(R.string.app_functions_review))
                    SelectionContainer { Text(effectiveArgsJson) }
                } else SelectionContainer { Text(approval.summary.ifBlank { effectiveArgsJson }) }
                if (approval.unknownCalls.isNotEmpty()) Text(strings.get(R.string.chat_unknown_warning), color = MaterialTheme.colorScheme.error)
                if (approval.risk == Risk.ROOT && !allowRootLongTerm) {
                    Text(strings.get(R.string.chat_root_long_term_hint), style = MaterialTheme.typography.bodySmall)
                }
                io.github.bytejuno.thetacore.ui.theme.ThetaDivider(color = colors.error.copy(alpha = 0.18f))
                ThetaActionGroup {
                    ThetaPrimaryButton(onClick = { actions.decide(record.callId, approval.id, Decision.ALLOW_ONCE) }) {
                        Text(strings.get(R.string.chat_allow))
                    }
                    if (canGrantMultiCall) {
                        ThetaSecondaryButton(onClick = { actions.decide(record.callId, approval.id, Decision.ALLOW_SESSION) }) {
                            Text(strings.get(R.string.chat_allow_session))
                        }
                        ThetaSecondaryButton(onClick = { actions.decide(record.callId, approval.id, Decision.ALLOW_ALWAYS) }) {
                            Text(strings.get(R.string.chat_allow_always))
                        }
                    }
                    ThetaTextButton(onClick = { actions.decide(record.callId, approval.id, Decision.DENY) },
                        contentColor = colors.error) {
                        Text(strings.get(R.string.chat_deny))
                    }
                }
            }
            if (recovery != null && record != null && !record.input.unattended) {
                Text(strings.get(R.string.chat_recovery_warning))
                ThetaActionGroup {
                    ThetaTextButton(onClick = { actions.resolve(record.callId, recovery.id, RecoveryResolution.VERIFIED_CLEAR) }) {
                        Text(strings.get(R.string.chat_verified_clear))
                    }
                    ThetaTextButton(onClick = { actions.resolve(record.callId, recovery.id, RecoveryResolution.ACCEPTED_UNCERTAINTY) }) {
                        Text(strings.get(R.string.chat_accept_unknown))
                    }
                }
            }
            if (showRaw && compactIssue) {
                TimelineToolDetails(call.name.takeUnless { it == toolName }, effectiveArgsJson, record?.result?.text)
            } else if (showRaw) {
                Text(strings.get(R.string.chat_arguments), style = MaterialTheme.typography.labelSmall)
                ToolRawDetail(effectiveArgsJson, arguments = true)
                record?.result?.let {
                    Text(strings.get(R.string.chat_result), style = MaterialTheme.typography.labelSmall)
                    ToolRawDetail(if (imageCall) strings.get(imageResultLabel(record) ?: R.string.chat_image_failed) else it.text)
                }
            }
        }
    }
    if (compactIssue) details() else if (alert && tokens.hyper) {
        WithSafeSquircle {
            Box(Modifier.fillMaxWidth().squircleSurface(
                color = colors.errorContainer.copy(alpha = if (isDark) 0.45f else 0.38f),
                cornerRadius = tokens.cardCorner)) { details() }
        }
    } else if (alert) {
        Surface(modifier = Modifier.fillMaxWidth(), shape = thetaShape(Corner.TILE),
            color = colors.errorContainer.copy(alpha = 0.28f), contentColor = colors.onSurface,
            border = BorderStroke(0.8.dp, colors.error.copy(alpha = 0.36f))) { details() }
    } else if (tokens.hyper) {
        SettingsCard { details() }
    } else Surface(
        modifier = Modifier.fillMaxWidth(),
        color = if (colors.surface.luminance() < 0.5f)
            colors.surfaceContainer else colors.surfaceContainerLowest,
        shape = thetaShape(Corner.TILE),
        border = androidx.compose.foundation.BorderStroke(0.5.dp, colors.outlineVariant.copy(alpha = 0.25f)),
    ) { details() }
}

@Composable
private fun TimelineToolDetails(alias: String?, arguments: String, output: String?) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (alias != null) SelectionContainer {
            Text(alias, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text(strings.get(R.string.chat_arguments), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
        ToolRawDetail(arguments, arguments = true)
        if (output != null) {
            Text(strings.get(R.string.chat_result), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
            ToolRawDetail(output)
        }
    }
}

@Composable
internal fun ToolRawDetail(text: String, arguments: Boolean = false) {
    val tokens = LocalThetaThemeTokens.current
    val colors = MaterialTheme.colorScheme
    val window = LocalWindowInfo.current.containerSize
    val height = with(LocalDensity.current) { window.height.toDp() }
    val limit = if (arguments) (height * 0.14f).coerceIn(72.dp, 112.dp)
        else (height * 0.25f).coerceIn(96.dp, 192.dp)
    val content: @Composable () -> Unit = {
        val scroll = rememberScrollState()
        Box(Modifier.fillMaxWidth().heightIn(max = limit).drawWithContent {
            drawContent()
            val range = scroll.maxValue
            if (range > 0 && range != Int.MAX_VALUE) {
                val track = (size.height - 12.dp.toPx()).coerceAtLeast(0f)
                val thumb = (track * size.height / (size.height + range)).coerceIn(minOf(18.dp.toPx(), track), track)
                val x = if (layoutDirection == LayoutDirection.Ltr) size.width - 5.dp.toPx() else 3.dp.toPx()
                val y = 6.dp.toPx() + (track - thumb) * scroll.value / range
                drawRect(colors.onSurfaceVariant.copy(alpha = 0.55f), Offset(x, y), Size(2.dp.toPx(), thumb))
            }
        }.verticalScroll(scroll)) {
            SelectionContainer {
                Text(text, Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    fontFamily = ThetaMonospace, fontSize = 12.sp, lineHeight = 18.sp)
            }
        }
    }
    if (tokens.hyper) {
        WithSafeSquircle {
            Box(Modifier.fillMaxWidth().squircleSurface(color = colors.surfaceContainerHigh, cornerRadius = thetaCorner(Corner.CONTROL))) {
                CompositionLocalProvider(LocalContentColor provides colors.onSurface) { content() }
            }
        }
    } else Surface(Modifier.fillMaxWidth(), shape = thetaShape(Corner.CONTROL),
        color = colors.surfaceContainerHigh, contentColor = colors.onSurface) { content() }
}
