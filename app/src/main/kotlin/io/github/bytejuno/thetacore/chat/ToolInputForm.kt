package io.github.bytejuno.thetacore.chat

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.plugin.ToolInputRequest
import io.github.bytejuno.thetacore.ui.theme.ThetaCheckbox
import io.github.bytejuno.thetacore.ui.theme.ThetaFilterChip
import io.github.bytejuno.thetacore.ui.theme.ThetaPrimaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.ui.theme.ThetaTextField
import io.github.bytejuno.thetacore.uiStrings
import kotlinx.serialization.json.*

@Composable
internal fun ToolInputForm(request: ToolInputRequest, respond: (JsonObject?) -> Unit) {
    val strings = uiStrings()
    val definitions = remember(request.id) { toolInputFields(request.schema) }
    val draft = LocalToolInputDrafts.current[request.id]
    var values by draft::values
    var submitted by draft::submitted
    val answer = remember(request.id, values) { toolInputAnswer(request.schema, values) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(strings.get(R.string.tool_input_title), style = MaterialTheme.typography.titleSmall)
        Text(strings.get(R.string.tool_input_notice))
        Text(request.prompt)
        if (definitions == null) Text(strings.get(R.string.tool_input_unsupported), color = MaterialTheme.colorScheme.error)
        definitions?.forEach { (key, field) ->
            val label = toolInputLabel(key, field)
            val choices = toolInputChoices(field)
            when {
                choices != null -> {
                    Text(label)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        choices.forEach { choice ->
                            val value = choice
                            ThetaFilterChip(selected = values[key] == value, onClick = { values = values + (key to value) },
                                label = value, enabled = !submitted)
                        }
                    }
                }
                toolInputBoolean(field) -> Row(verticalAlignment = Alignment.CenterVertically) {
                    ThetaCheckbox(toolInputChecked(values[key]), { values = values + (key to it.toString()) }, enabled = !submitted)
                    Text(label)
                }
                else -> ThetaTextField(values[key].orEmpty(), { values = values + (key to it) },
                    enabled = !submitted, modifier = Modifier.fillMaxWidth(), label = { Text(label) })
            }
        }
        if (definitions != null && answer == null) Text(strings.get(R.string.tool_input_invalid))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ThetaPrimaryButton(enabled = !submitted && answer != null, onClick = { submitted = true; respond(answer) }) {
                Text(strings.get(R.string.tool_input_send))
            }
            ThetaTextButton(enabled = !submitted, onClick = { submitted = true; respond(null) }) {
                Text(strings.get(R.string.tool_input_decline))
            }
        }
    }
}
