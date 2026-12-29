package io.github.bytejuno.thetacore.provider

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.provider.gemini.VertexEndpoint
import io.github.bytejuno.thetacore.ui.theme.ThetaFilterChip
import io.github.bytejuno.thetacore.ui.theme.ThetaTextField
import io.github.bytejuno.thetacore.uiStrings

internal data class VertexDraft(val express: Boolean, val project: String, val location: String) {
    constructor(endpoint: VertexEndpoint) : this(endpoint.express, endpoint.project, endpoint.location)
    val endpoint: VertexEndpoint? = when {
        express -> VertexEndpoint()
        project.isBlank() -> null
        else -> runCatching { VertexEndpoint(project.trim(), location.trim()) }.getOrNull()
    }
}

@Composable
internal fun VertexFields(draft: VertexDraft, editable: Boolean, change: (VertexDraft) -> Unit) {
    val strings = uiStrings()
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ThetaFilterChip(draft.express, { change(draft.copy(express = true)) },
            strings.get(R.string.vertex_express), enabled = editable)
        ThetaFilterChip(!draft.express, { change(draft.copy(express = false)) },
            strings.get(R.string.vertex_project_mode), enabled = editable)
    }
    if (!draft.express) {
        ThetaTextField(draft.project, { change(draft.copy(project = it)) }, enabled = editable,
            label = { Text(strings.get(R.string.vertex_project)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
        ThetaTextField(draft.location, { change(draft.copy(location = it)) }, enabled = editable,
            label = { Text(strings.get(R.string.vertex_region)) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            supportingText = { Text(strings.get(R.string.vertex_region_hint)) })
    }
    Text(draft.endpoint?.baseUrl ?: strings.get(R.string.vertex_invalid), style = MaterialTheme.typography.bodySmall,
        color = if (draft.endpoint == null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
    Text(strings.get(if (draft.express) R.string.vertex_api_hint else R.string.vertex_token_hint),
        style = MaterialTheme.typography.bodySmall)
}
