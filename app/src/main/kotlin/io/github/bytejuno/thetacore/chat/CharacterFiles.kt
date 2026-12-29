package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.ledger.CharacterCard
import io.github.bytejuno.thetacore.agent.ledger.CharacterLore
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.Base64
import java.util.zip.CRC32
import kotlinx.serialization.json.*

internal data class ImportedCharacter(val card: CharacterCard, val favorite: Boolean, val image: ByteArray?)

/** Decode locally. The original JSON is retained for unknown card fields, never passed to the model. */
internal object CharacterFiles {
    const val jsonType = "application/json"
    const val pngType = "image/png"
    const val writeMode = "wt"
    val portraitTypes get() = arrayOf("image/*")
    val importTypes get() = arrayOf(jsonType, "text/plain", pngType, "application/octet-stream")
    val wordBoundary = Regex("\\s+")
    fun fileName(name: String): Pair<String, String> {
        val base = name.replace(Regex("[^\\p{L}\\p{N}._-]"), "_").trim('.').ifBlank { "character" }
        return (base + ".json") to (base + ".png")
    }
    private const val MAX_JSON = 256 * 1024
    private const val MAX_PNG = 32 * 1024 * 1024
    private val magic = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)

    fun read(stream: InputStream): ImportedCharacter {
        val head = stream.readNBytes(8)
        val png = head.contentEquals(magic)
        val limit = if (png) MAX_PNG else MAX_JSON
        val data = head + stream.readNBytes(limit + 1 - head.size)
        require(data.size <= limit)
        val raw = if (png) metadata(data) else data
        require(raw.size <= MAX_JSON)
        val source = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString().removePrefix("\uFEFF")
        checkDepth(source)
        val root = Json.parseToJsonElement(source).jsonObject
        val spec = root.string("spec")
        require(spec in setOf("", "chara_card_v2", "chara_card_v3"))
        val body = if (spec.isEmpty() && "data" !in root) root else requireNotNull(root["data"] as? JsonObject)
        val book = body["character_book"] as? JsonObject
        val entries = (book?.get("entries") as? JsonArray).orEmpty()
        val lore = entries.mapIndexedNotNull { index, item -> item.jsonObject.lore(index) }
        val card = CharacterCard(name = body.string("name").trim(), description = body.string("description"),
            personality = body.string("personality"), scenario = body.string("scenario"), greeting = body.string("first_mes"),
            examples = body.string("mes_example"), instructions = body.string("system_prompt"),
            alternatives = body.strings("alternate_greetings"), tags = body.strings("tags"), author = body.string("creator"),
            lore = lore, source = root.toString(), loreDepth = book?.number("scan_depth")?.coerceIn(0, 64) ?: 6,
            importedProbabilityRules = lore.any { it.probability < 100 },
            loreBudget = book?.number("token_budget")?.coerceAtLeast(0), recursive = book?.flag("recursive_scanning") == true).checked()
        val favorite = (body["extensions"] as? JsonObject)?.flag("fav") ?: root.flag("fav") ?: false
        return ImportedCharacter(card, favorite, data.takeIf { png })
    }

    private fun JsonObject.lore(index: Int): CharacterLore? {
        if (flag("enabled") == false) return null
        val keys = strings("keys").filter(String::isNotBlank)
        val secondary = if (flag("selective") == true) strings("secondary_keys").filter(String::isNotBlank) else emptyList()
        val always = flag("constant") == true
        val text = string("content")
        if (text.isBlank() || (!always && (keys.isEmpty() || flag("selective") == true && secondary.isEmpty()))) return null
        val ext = get("extensions") as? JsonObject ?: JsonObject(emptyMap())
        // Preserve rules we cannot evaluate. Probability is evaluated per prompt below.
        val probabilityValue = ext["probability"]
        val probability = when {
            ext.flag("useProbability") == false || probabilityValue == null || probabilityValue == JsonNull -> 100
            else -> (probabilityValue as? JsonPrimitive)?.doubleOrNull?.takeIf {
                it in 0.0..100.0 && it % 1.0 == 0.0
            }?.toInt() ?: return null
        }
        if (flag("use_regex") != false && (keys + secondary).any { it.startsWith('/') && it.lastIndexOf('/') > 0 }) return null
        if (text.lineSequence().any { it.trimStart().startsWith("@@") } || string("position") !in setOf("", "before_char", "after_char")) return null
        if (ext.number("position")?.let { it !in 0..1 } == true || ext.hasExtraConditions()) return null
        return CharacterLore(keys, text, always, index, secondary, flag("case_sensitive") ?: ext.flag("case_sensitive") ?: false,
            number("priority") ?: 0, number("insertion_order") ?: 0, ext.number("scan_depth")?.coerceIn(0, 64),
            ext.number("position")?.let { it == 0 } ?: (string("position") == "before_char"),
            ext.flag("match_whole_words") == true, probability)
    }

    private fun JsonObject.hasExtraConditions(): Boolean {
        val rules = listOf("selectiveLogic", "sticky", "cooldown", "delay", "delay_until_recursion", "group",
            "automation_id", "triggers", "vectorized", "match_persona_description", "match_character_description",
            "match_character_personality", "match_character_depth_prompt", "match_scenario", "match_creator_notes",
            "exclude_recursion", "prevent_recursion", "ignore_budget")
        return rules.any { key -> when (val value = get(key)) {
            null, JsonNull -> false
            is JsonArray -> value.isNotEmpty()
            is JsonObject -> value.isNotEmpty()
            is JsonPrimitive -> value.content.isNotBlank() && value.booleanOrNull != false && value.doubleOrNull != 0.0
        } }
    }

    private fun JsonObject.number(name: String) = (get(name) as? JsonPrimitive)?.intOrNull
    private fun JsonObject.flag(name: String) = (get(name) as? JsonPrimitive)?.booleanOrNull
    private fun JsonObject.string(name: String): String {
        val item = get(name) ?: return ""
        if (item == JsonNull) return ""
        require(item is JsonPrimitive && item.isString)
        return item.content
    }
    private fun JsonObject.strings(name: String): List<String> {
        val items = get(name) ?: return emptyList()
        if (items == JsonNull) return emptyList()
        return items.jsonArray.map { require(it is JsonPrimitive && it.isString); it.content }
    }
    private fun checkDepth(value: String) {
        var depth = 0
        var quoted = false
        var escaped = false
        for (ch in value) when {
            escaped -> escaped = false
            quoted && ch == '\\' -> escaped = true
            ch == '"' -> quoted = !quoted
            !quoted && (ch == '{' || ch == '[') -> require(++depth <= 40)
            !quoted && (ch == '}' || ch == ']') -> require(--depth >= 0)
        }
        require(!quoted && depth == 0)
    }

    fun export(card: CharacterCard, favorite: Boolean): ByteArray {
        card.checked()
        val original = if (card.source.isBlank()) JsonObject(emptyMap()) else Json.parseToJsonElement(card.source).jsonObject
        val previous = original["data"] as? JsonObject ?: original
        val body = previous.toMutableMap()
        val changes = mapOf("name" to card.name, "description" to card.description, "personality" to card.personality,
            "scenario" to card.scenario, "first_mes" to card.greeting, "mes_example" to card.examples,
            "system_prompt" to card.instructions, "creator" to card.author)
        changes.forEach { (name, value) -> body[name] = JsonPrimitive(value) }
        body["alternate_greetings"] = JsonArray(card.alternatives.map(::JsonPrimitive))
        body["tags"] = JsonArray(card.tags.map(::JsonPrimitive))
        for (name in listOf("creator_notes", "character_version", "post_history_instructions")) body.putIfAbsent(name, JsonPrimitive(""))
        val extensions = (body["extensions"] as? JsonObject).orEmpty()
        body["extensions"] = JsonObject(extensions + ("fav" to JsonPrimitive(favorite)))
        val book = body["character_book"] as? JsonObject
        if (card.lore.isNotEmpty() || book != null || card.loreDepth != 6 || card.loreBudget != null || card.recursive) {
            val entries = (book?.get("entries") as? JsonArray).orEmpty()
            val edited = card.lore.filter { it.sourceIndex != null }.associateBy { it.sourceIndex }
            fun encode(entry: CharacterLore, previous: JsonObject? = null, oldChance: Int = 100): JsonObject {
                val result = previous.orEmpty().toMutableMap()
                result["keys"] = JsonArray(entry.keys.map(::JsonPrimitive))
                result["constant"] = JsonPrimitive(entry.always)
                result["content"] = JsonPrimitive(entry.text)
                result["enabled"] = JsonPrimitive(true)
                result["insertion_order"] = JsonPrimitive(entry.order)
                result["priority"] = JsonPrimitive(entry.priority)
                result["case_sensitive"] = JsonPrimitive(entry.caseSensitive)
                result["selective"] = JsonPrimitive(entry.secondary.isNotEmpty())
                if (entry.secondary.isNotEmpty() || previous?.flag("selective") == true) {
                    result["secondary_keys"] = JsonArray(entry.secondary.map(::JsonPrimitive))
                }
                result["position"] = JsonPrimitive(if (entry.before) "before_char" else "after_char")
                result["use_regex"] = JsonPrimitive(false)
                val ext = (result["extensions"] as? JsonObject).orEmpty().toMutableMap()
                if (entry.depth == null) ext.remove("scan_depth") else ext["scan_depth"] = JsonPrimitive(requireNotNull(entry.depth))
                ext["match_whole_words"] = JsonPrimitive(entry.wholeWords)
                if (entry.probability != oldChance) {
                    ext["useProbability"] = JsonPrimitive(entry.probability < 100)
                    ext["probability"] = JsonPrimitive(entry.probability)
                }
                if ("case_sensitive" in ext) ext["case_sensitive"] = JsonPrimitive(entry.caseSensitive)
                if ("position" in ext) ext["position"] = JsonPrimitive(if (entry.before) 0 else 1)
                result["extensions"] = JsonObject(ext)
                return JsonObject(result)
            }
            val merged = buildJsonArray {
                entries.forEachIndexed { index, item ->
                    val old = item.jsonObject.lore(index)
                    val entry = edited[index]
                    if (old == null || old == entry) add(item)
                    else if (entry != null) add(encode(entry, item.jsonObject, old.probability))
                    else if (old.probability < 100 && !card.importedProbabilityRules) add(item)
                }
                for (entry in card.lore) if (entry.sourceIndex !in entries.indices) add(encode(entry))
            }
            val updated = book.orEmpty().toMutableMap()
            updated["entries"] = merged
            updated["scan_depth"] = JsonPrimitive(card.loreDepth)
            updated["recursive_scanning"] = JsonPrimitive(card.recursive)
            if (card.loreBudget == null) updated.remove("token_budget") else updated["token_budget"] = JsonPrimitive(requireNotNull(card.loreBudget))
            body["character_book"] = JsonObject(updated)
        }
        val v3 = original.string("spec") == "chara_card_v3"
        val root = if ("data" in original) original.toMutableMap() else mutableMapOf()
        root["spec"] = JsonPrimitive(if (v3) "chara_card_v3" else "chara_card_v2")
        root["spec_version"] = JsonPrimitive(if (v3) "3.0" else "2.0")
        root["data"] = JsonObject(body)
        body.forEach { (key, value) -> if (key in root && key != "data") root[key] = value }
        if ("fav" in root) root["fav"] = JsonPrimitive(favorite)
        return JsonObject(root).toString().toByteArray().also { require(it.size <= MAX_JSON) }
    }

    private inline fun chunks(image: ByteArray, visit: (String, Int, Int) -> Unit) {
        require(image.size in 33..MAX_PNG && image.copyOfRange(0, 8).contentEquals(magic))
        val reader = ByteBuffer.wrap(image).apply { position(8) }
        var count = 0
        var hasData = false
        while (reader.remaining() >= 12) {
            require(++count <= 16384)
            val size = reader.int
            val start = reader.position()
            require(size in 0..reader.remaining() - 8)
            val type = String(image, start, 4, Charsets.US_ASCII)
            reader.position(start + 4 + size)
            require(CRC32().apply { update(image, start, size + 4) }.value.toInt() == reader.int)
            if (count == 1) {
                require(type == "IHDR" && size == 13)
                val width = reader.getInt(start + 4)
                val height = reader.getInt(start + 8)
                require(width in 1..16384 && height in 1..16384 && width.toLong() * height <= 64_000_000)
            }
            if (type == "IDAT") hasData = true
            visit(type, start + 4, size)
            if (type == "IEND") {
                require(size == 0 && hasData && !reader.hasRemaining())
                return
            }
        }
        error("Missing PNG end")
    }

    private fun metadata(png: ByteArray): ByteArray {
        val fields = mutableMapOf<String, String>()
        chunks(png) { type, start, size ->
            if (type == "tEXt" && size >= 5) {
                val end = (start until start + minOf(size, 7)).firstOrNull { png[it] == 0.toByte() } ?: return@chunks
                val name = String(png, start, end - start, Charsets.US_ASCII)
                if (name == "chara" || name == "ccv3") {
                    require(size <= MAX_JSON * 2 && name !in fields)
                    fields[name] = String(png, end + 1, start + size - end - 1, Charsets.US_ASCII)
                }
            }
        }
        return Base64.getDecoder().decode(requireNotNull(fields["ccv3"] ?: fields["chara"]))
    }

    /** Accept only a locally re-encoded portrait; omit ancillary metadata from the source image. */
    fun withPortrait(image: ByteArray, card: CharacterCard, favorite: Boolean): ByteArray {
        val json = export(card, favorite)
        val keyword = if (Json.parseToJsonElement(json.decodeToString()).jsonObject.string("spec") == "chara_card_v3") "ccv3" else "chara"
        val field = "tEXt".toByteArray() + keyword.toByteArray() + byteArrayOf(0) + Base64.getEncoder().encode(json)
        val result = ByteArrayOutputStream()
        val out = DataOutputStream(result)
        out.write(magic)
        chunks(image) { type, start, size ->
            if (type == "IEND") {
                out.writeInt(field.size - 4)
                out.write(field)
                out.writeInt(CRC32().apply { update(field) }.value.toInt())
            }
            if (type in listOf("IHDR", "PLTE", "IDAT", "tRNS", "IEND")) out.write(image, start - 8, size + 12)
        }
        return result.toByteArray()
    }
}

internal const val MEMORY_TYPE = "text/plain"
internal const val MEMORY_FILE = "character-memory.txt"
internal const val MEMORY_MODE = "wt"
