package io.github.bytejuno.thetacore.provider

import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.agent.provider.openai.OpenAiParameters
import io.github.bytejuno.thetacore.agent.provider.openai.OpenAiChatConfig
import io.github.bytejuno.thetacore.chat.ProviderSettingsForm
import org.junit.Assert.*
import org.junit.Test

class ProviderEditorDraftsTest {
    @Test fun headerDraftsRejectDuplicatesBeforeMapConversionAndClassifyReservedNames() {
        assertEquals(mapOf("X-Team" to "alpha"), validateHeaderDrafts(listOf(HeaderDraft(key = " X-Team ", value = " alpha "))).headers)
        assertEquals(R.string.provider_header_reserved_error, validateHeaderDrafts(listOf(HeaderDraft(key = "AUTHORIZATION", value = "secret"))).error)
        assertEquals(R.string.provider_header_invalid_error, validateHeaderDrafts(listOf(HeaderDraft())).error)
        assertNull(validateHeaderDrafts(listOf(HeaderDraft(key = "X-Team", value = "a"), HeaderDraft(key = "x-team", value = "b"))).headers)
        assertNull(validateHeaderDrafts(List(33) { HeaderDraft(key = "X-$it", value = "a") }).headers)
        assertTrue(validVersionDraft("2023-06-01")); assertFalse(validVersionDraft("bad version"))
    }

    @Test fun modelDraftValidatesBoundsJsonAndProtocolSpecificTemperature() {
        val model = EnabledModel("m", parameters = OpenAiParameters(maxOutputTokens = 2048, reasoningLevel = "high"))
        val draft = ModelGenerationDraft.from(model).copy(temperature = "1.5", topP = "0.9", parallel = true,
            stops = "END\nSTOP", levels = "low, high", extra = "{\"seed\":42}")
        assertNull(draft.resolved(model, "anthropic"))
        val chat = requireNotNull(draft.resolved(model, "openai-chat"))
        assertEquals(1.5, chat.parameters.temperature!!, 0.0)
        assertEquals(2048, chat.parameters.maxOutputTokens)
        assertEquals(listOf("END", "STOP"), chat.parameters.stopSequences)
        assertEquals(listOf("low", "high"), chat.reasoningLevels)
        assertEquals("{\"seed\":42}", chat.extraBodyJson)
        assertTrue(requireNotNull(draft.resolved(model, "openai-responses")).parameters.stopSequences.isEmpty())
        listOf("NaN", "Infinity", "-1", "2.1").forEach { assertNull(draft.copy(temperature = it).resolved(model, "openai-chat")) }
        assertNull(draft.copy(topP = "1.1").resolved(model, "openai-chat"))
        assertNull(draft.copy(extra = "[]").resolved(model, "openai-chat"))
        assertNull(draft.copy(extra = " ".repeat(16_385)).resolved(model, "openai-chat"))
        assertNull(draft.copy(levels = "low,low").resolved(model, "openai-chat"))
        assertTrue(validContextDraft("1024")); assertTrue(validContextDraft("10000000"))
        assertFalse(validContextDraft("1023")); assertFalse(validContextDraft("10000001"))
        assertTrue(validOutputDraft("")); assertFalse(validOutputDraft("0"))
    }

    @Test fun presetProjectionRetainsModelMetadataAndVisionOverrides() {
        val base = BuiltinProviderPresets.all.first()
        val preset = base.copy(compat = OpenAiChatConfig.Compat(), starterModels = listOf(
            BuiltinStarterModel("text", "Text", 128_000, 2048, listOf("low"), false)))
        val model = preset.models().single()
        assertEquals("Text", model.alias); assertEquals(128_000, model.contextWindow)
        assertEquals(2048, model.parameters.maxOutputTokens); assertEquals(listOf("low"), model.reasoningLevels)
        assertFalse(requireNotNull(model.compat).supportsImageInput)
        assertEquals(base.starterModels.map { it.modelId }, base.models().map { it.modelId })
    }

    @Test fun pickerFiltersDisabledProvidersAndPurposeAndRetainsMetadataAndDefaultOrdering() {
        fun provider(id: String, enabled: Boolean = true) = ConfiguredProvider(
            ProviderConnection(id, id, "https://example.invalid/v1", enabled = enabled), listOf(
                EnabledModel("chat", contextWindow = 128_000, reasoningLevels = listOf("high")),
                EnabledModel("paint", chat = false, image = true)))
        val catalog = ProviderCatalog(listOf(provider("a"), provider("b"), provider("off", false)),
            ModelBindings(ModelRef("b", "chat")))
        val choices = catalog.choices(ModelPurpose.CHAT, "")
        assertEquals(listOf("b", "a"), choices.map { it.ref.providerId })
        assertEquals(128_000, choices.first().contextWindow); assertTrue(choices.first().hasReasoning)
        assertEquals(listOf(ModelRef("a", "chat")), catalog.choices(ModelPurpose.CHAT, " CHAT ", "a").map { it.ref })
        assertTrue(catalog.choices(ModelPurpose.CHAT, "", "off").isEmpty())
        assertEquals(listOf(ModelRef("a", "paint")), catalog.choices(ModelPurpose.IMAGE, "", "a").map { it.ref })
        val defaultCatalog = ProviderCatalog(listOf(provider("a"), provider("b")))
        assertEquals(2, defaultCatalog.choices(ModelPurpose.CHAT, "").size)
    }

    @Test fun draftConnectionCarriesOptionsAndDoesNotReuseCredentialsAtChangedEndpoint() {
        val settings = io.github.bytejuno.thetacore.agent.provider.openai.OpenAiProviderSettings("p", "https://example.invalid/v1", "m")
        val form = ProviderSettingsForm.loaded(settings).copy(profileId = "p", profileName = "Provider")
        assertTrue(form.canTest(""))
        assertFalse(form.copy(endpoint = "https://other.invalid/v1").canTest(""))
        assertFalse(form.canTest("bad key"))
        assertTrue(form.copy(noAuth = true).canTest(""))
        val connection = form.draftConnection("openai-responses", mapOf("X-Team" to "a"), "2023-06-01", false)
        assertFalse(connection.enabled); assertEquals("a", connection.customHeaders["X-Team"])
        assertEquals("2023-06-01", connection.anthropicVersion)
    }
}
