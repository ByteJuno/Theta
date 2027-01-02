package io.github.bytejuno.thetacore.web

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.settings.SettingsCard
import io.github.bytejuno.thetacore.settings.SettingsCardDivider
import io.github.bytejuno.thetacore.settings.SettingsDisclosure
import io.github.bytejuno.thetacore.settings.SettingsOptions
import io.github.bytejuno.thetacore.settings.SettingsRadioRow
import io.github.bytejuno.thetacore.settings.SettingsRadioGroup
import io.github.bytejuno.thetacore.ui.theme.ThetaSecretTextField
import io.github.bytejuno.thetacore.ui.theme.ThetaSecondaryButton
import io.github.bytejuno.thetacore.ui.theme.ThetaTextField
import io.github.bytejuno.thetacore.uiStrings

internal fun WebProfile.canKeepKey(saved: WebProfile?) =
    saved != null && service == saved.service && endpoint.trim() == saved.endpoint &&
        headers == saved.headers && saved.key.isNotEmpty()

internal fun WebProfile.resolved(saved: WebProfile?, removeKey: Boolean): WebProfile {
    val secret = if (!removeKey && key.isBlank() && canKeepKey(saved)) saved!!.key else key
    return copy(endpoint = endpoint.trim(), key = secret)
}

@Composable
internal fun WebProfileEditor(
    draft: WebProfile,
    saved: WebProfile?,
    fetch: Boolean,
    enabled: Boolean,
    removeKey: Boolean,
    onRemoveKey: (Boolean) -> Unit,
    update: (WebProfile) -> Unit,
) {
    val strings = uiStrings()
    var visible by remember(draft.service, draft.endpoint) { mutableStateOf(false) }
    var sample by remember(draft.service) { mutableStateOf("") }
    var result by remember(draft, sample) { mutableStateOf<String?>(null) }
    var preview by remember(draft, removeKey) { mutableStateOf<String?>(null) }
    val custom = draft.service == WebService.CUSTOM
    val directBody = fetch && custom && draft.readerFormat != ReaderFormat.JSON
    val keep = draft.canKeepKey(saved) && !removeKey
    @Composable fun field(id: Int, value: String, max: Int = 256, hint: Int? = null, lines: Boolean = false,
        change: (String) -> WebProfile) {
        ThetaTextField(
            value = value,
            onValueChange = { if (it.length <= max) update(change(it)) },
            label = { Text(strings.get(id)) },
            supportingText = if (hint == null) null else ({ Text(strings.get(hint)) }),
            singleLine = !lines, enabled = enabled, modifier = Modifier.fillMaxWidth(),
        )
    }
    field(R.string.web_service_endpoint, draft.endpoint, 4096,
        if (custom) R.string.web_service_url_hint else R.string.web_deep_base) {
        draft.copy(endpoint = it, key = "")
    }
    ThetaSecretTextField(
        value = draft.key, onValueChange = { if (it.length <= 4096) update(draft.copy(key = it)) },
        visible = visible, onToggleVisible = { visible = !visible },
        toggleDescription = strings.get(if (visible) R.string.provider_key_hide else R.string.provider_key_show),
        enabled = enabled, modifier = Modifier.fillMaxWidth(),
        label = { Text(strings.get(if (fetch) R.string.web_fetch_key else R.string.web_key)) },
        supportingText = { Text(strings.get(when {
            keep -> R.string.web_keep_key
            custom -> R.string.web_optional_key
            else -> R.string.web_key_hint
        })) },
    )
    if (custom && draft.canKeepKey(saved) && draft.key.isBlank()) {
        ThetaSecondaryButton(onClick = { onRemoveKey(!removeKey) }, enabled = enabled) {
            Text(strings.get(if (removeKey) R.string.web_restore_key else R.string.web_remove_key))
        }
    }
    if (custom) {
        SettingsCard {
            SettingsOptions(strings.get(R.string.web_http_method), listOf(true, false), draft.post, enabled,
                { strings.get(if (it) R.string.web_post else R.string.web_get) }) { update(draft.copy(post = it)) }
        }
        SettingsDisclosure(strings.get(R.string.web_request_options), enabled = enabled) {
            field(R.string.web_headers, draft.headers, 2048, R.string.web_headers_hint, true) {
                draft.copy(headers = it)
            }
            if (draft.post) {
                field(R.string.web_json_template, draft.body, 4096,
                    if (fetch) R.string.web_fetch_template_hint else R.string.web_search_template_hint, true) {
                    draft.copy(body = it)
                }
            } else Text(strings.get(if (fetch) R.string.web_get_url_hint else R.string.web_get_query_hint),
                style = MaterialTheme.typography.bodySmall)
        }
        if (fetch) {
            Text(strings.get(R.string.web_reader_format), style = MaterialTheme.typography.titleSmall)
            SettingsRadioGroup {
                ReaderFormat.entries.forEachIndexed { index, format ->
                    if (index > 0) SettingsCardDivider()
                    SettingsRadioRow(
                        label = strings.get(when (format) {
                            ReaderFormat.JSON -> R.string.web_reader_json
                            ReaderFormat.TEXT -> R.string.web_reader_text
                            ReaderFormat.HTML -> R.string.web_reader_html
                        }),
                        selected = draft.readerFormat == format, enabled = enabled,
                        onClick = { update(draft.copy(readerFormat = format)) },
                    )
                }
            }
        }
        if (directBody) {
            Text(strings.get(R.string.web_reader_type_hint, draft.readerFormat.accept), style = MaterialTheme.typography.bodySmall)
        } else SettingsDisclosure(strings.get(R.string.web_response_mapping), enabled = enabled) {
            Text(strings.get(R.string.web_field_hint), style = MaterialTheme.typography.bodySmall)
            if (!fetch) {
                field(R.string.web_field_results, draft.resultsPath) { draft.copy(resultsPath = it) }
                field(R.string.web_field_url, draft.urlPath) { draft.copy(urlPath = it) }
            }
            field(R.string.web_field_title, draft.titlePath) { draft.copy(titlePath = it) }
            field(if (fetch) R.string.web_field_content else R.string.web_field_snippet, draft.textPath) {
                draft.copy(textPath = it)
            }
        }
    }
    SettingsDisclosure(strings.get(R.string.web_test_tools), enabled = enabled) {
        ThetaSecondaryButton(
            enabled = enabled, modifier = Modifier.fillMaxWidth(),
            onClick = {
                preview = runCatching {
                    val profile = draft.resolved(saved, removeKey)
                    profile.validate(fetch)
                    profile.preview(fetch)
                }.getOrElse { strings.get(R.string.web_save_error) }
            },
        ) { Text(strings.get(R.string.web_preview)) }
        preview?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        if (custom) {
            ThetaTextField(
                value = sample, onValueChange = { if (it.length <= 16_384) sample = it },
                enabled = enabled, modifier = Modifier.fillMaxWidth(), maxLines = 5,
                label = { Text(strings.get(if (directBody) R.string.web_sample_body else R.string.web_sample_json)) },
            )
            ThetaSecondaryButton(enabled = enabled && sample.isNotBlank(), modifier = Modifier.fillMaxWidth(),
                onClick = {
                    result = runCatching { draft.previewResult(sample, fetch) }
                        .getOrElse { strings.get(if (directBody) R.string.web_sample_body_error else R.string.web_sample_error) }
                },
            ) { Text(strings.get(R.string.web_sample_result)) }
            result?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}
