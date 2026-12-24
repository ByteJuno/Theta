package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.ledger.CharacterChat
import io.github.bytejuno.thetacore.agent.ledger.LocalCharacter
import io.github.bytejuno.thetacore.ui.theme.*
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun CharacterOpening(character: CharacterChat, compact: Boolean) {
    val strings = uiStrings()
    val greeting = remember(character) { character.expand(character.greeting.ifBlank { character.card.description }) }
    var expanded by remember(character) { mutableStateOf(false) }
    var clipped by remember(greeting, compact) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StoryAvatar(character.card.name, LocalStoryPortrait.current, Modifier.size(44.dp))
            Text(character.card.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (greeting.isNotBlank()) Text(greeting, style = MaterialTheme.typography.bodyLarge,
            maxLines = if (expanded) Int.MAX_VALUE else if (compact) 3 else 10, overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (!expanded) clipped = it.hasVisualOverflow })
        if (clipped || expanded) ThetaTextButton(onClick = { expanded = !expanded }) {
            Text(strings.get(if (expanded) R.string.chat_nav_collapse_message else R.string.chat_nav_expand_message))
        }
    }
}

@Composable
internal fun CharacterStoryEditor(sessionId: String, character: CharacterChat,
    save: suspend (String, CharacterChat, String, String, String) -> Boolean, append: String? = null, dismiss: () -> Unit) {
    val original = retain(sessionId) { character }
    key(sessionId) {
        StorySheet(original, false, dismiss, submit = { edited ->
            save(sessionId, original, edited.userName, edited.userDescription, edited.notes)
        }, success = dismiss, append = append)
    }
}

@Composable
internal fun CharacterStartSheet(profile: LocalCharacter, actions: CharacterLibraryActions, dismiss: () -> Unit,
    started: () -> Unit, tools: @Composable RowScope.() -> Unit) {
    key(profile.id) {
        StorySheet(CharacterChat(profile.id, profile.card), true, dismiss, submit = { edited ->
            actions.start(profile, edited.userName, edited.userDescription, edited.greeting)
            true
        }, success = started, tools = tools)
    }
}

@Composable
private fun StorySheet(original: CharacterChat, starting: Boolean, dismiss: () -> Unit,
    submit: suspend (CharacterChat) -> Boolean, success: () -> Unit, append: String? = null,
    tools: @Composable RowScope.() -> Unit = {}) {
    val strings = uiStrings()
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val greetings = remember(original) {
        (listOf(original.greeting) + original.card.alternatives).filter { it.isNotBlank() }.distinct().ifEmpty { listOf("") }
    }
    var choice by rememberSaveable { mutableIntStateOf(0) }
    var name by rememberSaveable { mutableStateOf(original.userName) }
    var profile by rememberSaveable { mutableStateOf(original.userDescription) }
    var notes by retain(original) { mutableStateOf(original.withExcerpt(append)) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableIntStateOf(0) }
    val edited = original.copy(userName = name.trim(), userDescription = profile, notes = notes,
        greeting = if (starting) greetings[choice % greetings.size] else original.greeting)
    val valid = remember(edited) { runCatching { edited.checked() }.isSuccess }
    val inset = if (LocalThetaThemeTokens.current.hyper) 0.dp else 16.dp
    ThetaBottomSheet(onDismissRequest = { if (!busy) dismiss() }, skipPartiallyExpanded = true) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = inset)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(if (starting) original.card.name else strings.get(if (append == null) R.string.character_story
                    else R.string.character_story_add), Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (!busy) tools()
            }
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (starting) {
                    val text = edited.greeting.ifBlank { original.card.description }
                    if (text.isNotBlank()) Surface(color = colors.surfaceContainerHigh, shape = MaterialTheme.shapes.large) {
                        Column(Modifier.fillMaxWidth().padding(16.dp)) {
                            Text(edited.expand(text), style = MaterialTheme.typography.bodyLarge)
                            if (greetings.size > 1) Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(strings.get(R.string.character_greeting_choice, choice % greetings.size + 1, greetings.size),
                                    Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                                ThetaTextButton(onClick = { choice = (choice + 1) % greetings.size }, enabled = !busy) {
                                    Text(strings.get(R.string.character_next_greeting))
                                }
                            }
                        }
                    }
                }
                Text(strings.get(if (starting) R.string.character_help else R.string.character_story_hint),
                    style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                if (append == null) {
                    ThetaTextField(name, { name = it }, Modifier.fillMaxWidth(), enabled = !busy, singleLine = true,
                        label = { Text(strings.get(R.string.character_player)) })
                    ThetaTextField(profile, { profile = it }, Modifier.fillMaxWidth(), enabled = !busy, maxLines = 5,
                        label = { Text(strings.get(R.string.character_profile)) })
                }
                if (!starting) ThetaTextField(notes, { notes = it }, Modifier.fillMaxWidth(), enabled = !busy,
                    minLines = if (append == null) 3 else 6, maxLines = 8, label = { Text(strings.get(R.string.character_notes)) })
                if (!starting) Text(strings.get(R.string.character_notes_size, notes.codePointCount(0, notes.length)),
                    Modifier.align(Alignment.End), style = MaterialTheme.typography.labelMedium,
                    color = if (valid) colors.onSurfaceVariant else colors.error)
            }
            if (!valid || error != 0) Text(strings.get(if (!valid) R.string.character_invalid else error), color = colors.error)
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ThetaTextButton(onClick = dismiss, enabled = !busy) { Text(strings.get(R.string.cancel)) }
                ThetaPrimaryButton(modifier = Modifier.weight(1f), enabled = !busy && valid && (starting || edited != original),
                    onClick = {
                        if (busy) return@ThetaPrimaryButton
                        busy = true
                        scope.launch {
                            try {
                                if (submit(edited)) success() else error = R.string.character_story_changed
                            } catch (e: CancellationException) { throw e }
                            catch (_: Exception) { error = R.string.character_error }
                            finally { busy = false }
                        }
                    }) { Text(strings.get(if (starting) R.string.character_start else R.string.chat_save)) }
            }
        }
    }
}
