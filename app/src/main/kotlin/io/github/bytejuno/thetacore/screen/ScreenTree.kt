package io.github.bytejuno.thetacore.screen

import kotlinx.serialization.json.*
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.util.concurrent.atomic.AtomicLong

internal const val SCREEN_NODE_LIMIT = 160
internal const val SCREEN_OBSERVE_DEFAULT_NODES = 80
internal const val SCREEN_AFTER_ACTION_NODES = 40
internal const val SCREEN_TREE_BYTES = 24 * 1024
internal const val SCREEN_SCAN_LIMIT = 2000

internal data class ScreenBounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val centerX: Int get() = left + width / 2
    val centerY: Int get() = top + height / 2
    val valid: Boolean get() = right > left && bottom > top
    val area: Long get() = width.toLong() * height.toLong()
}

internal data class ScreenNode(
    val packageName: String,
    val className: String,
    val text: String,
    val description: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val visible: Boolean,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val password: Boolean = false,
    val resourceId: String = "",
    val checkable: Boolean = false,
    val checked: Boolean = false,
    val selected: Boolean = false,
    val longClickable: Boolean = false,
    val focused: Boolean = false,
    val enabled: Boolean = true,
    val hint: String = "",
    val clickBounds: ScreenBounds? = null,
    val longClickBounds: ScreenBounds? = null,
    val scrollBounds: ScreenBounds? = null,
    val windowId: Int? = null,
) {
    val bounds: ScreenBounds get() = ScreenBounds(left, top, right, bottom)
    val centerX: Int get() = left + (right - left) / 2
    val centerY: Int get() = top + (bottom - top) / 2
}

internal data class IndexedScreenNode(
    val index: Int,
    val node: ScreenNode,
)

internal data class CompactTreeResult(
    val json: JsonObject,
    val packageName: String,
    val kept: List<IndexedScreenNode>,
    val truncated: Boolean,
    val containsPassword: Boolean = false,
)

internal data class ScreenObservationSnapshot(
    val observationId: String,
    val packageName: String,
    val displayWidth: Int,
    val displayHeight: Int,
    val nodes: List<IndexedScreenNode>,
    val truncated: Boolean,
    val signature: List<String>,
) {
    fun nodeAt(index: Int): IndexedScreenNode? = nodes.firstOrNull { it.index == index }
}

internal data class ScreenDiffSummary(
    val screenChanged: Boolean?,
    val packageChanged: Boolean?,
)

internal object ScreenObservationIds {
    private val counter = AtomicLong(0L)
    fun next(): String = "obs_${counter.incrementAndGet()}"
}

internal fun shortScreenText(text: String, max: Int = 180): String {
    val end = text.offsetByCodePoints(0, minOf(text.codePointCount(0, text.length), max))
    return text.substring(0, end)
}

internal fun screenNodeSignature(nodes: List<IndexedScreenNode>): List<String> =
    nodes.map { (_, n) ->
        "${n.packageName}|${n.className.substringAfterLast('.')}|${n.resourceId.substringAfter(":id/")}|" +
            "${if (n.password) "<pw>" else n.text}|${if (n.password) "" else n.description}|" +
            "${n.left},${n.top},${n.right},${n.bottom}|${n.checked}|${n.selected}|${n.focused}|" +
            "${n.enabled}|${n.windowId}|${if (n.password) "" else n.hint}"
    }

internal fun computeScreenDiff(
    before: ScreenObservationSnapshot?,
    after: ScreenObservationSnapshot?,
): ScreenDiffSummary {
    if (before == null || after == null || before.nodes.isEmpty() || after.nodes.isEmpty()) {
        return ScreenDiffSummary(null, null)
    }
    val pkgChanged = if (before.packageName.isBlank() || after.packageName.isBlank()) null
        else before.packageName != after.packageName
    val common = minOf(before.signature.size, after.signature.size)
    val changed = when {
        pkgChanged == true -> true
        before.signature.take(common) != after.signature.take(common) -> true
        before.truncated || after.truncated -> null
        else -> before.signature.size != after.signature.size
    }
    return ScreenDiffSummary(screenChanged = changed, packageChanged = pkgChanged)
}

internal fun compactScreenTreeWithNodes(
    nodes: List<ScreenNode>,
    sourceTruncated: Boolean = false,
    maxNodes: Int = SCREEN_NODE_LIMIT,
    observationId: String? = null,
): CompactTreeResult {
    val cappedLimit = maxNodes.coerceIn(1, SCREEN_NODE_LIMIT)
    val packageName = shortScreenText(nodes.firstOrNull { it.visible && it.packageName.isNotBlank() }?.packageName.orEmpty(), 180)
    val keptJson = mutableListOf<JsonElement>()
    val keptNodes = mutableListOf<IndexedScreenNode>()
    var truncated = sourceTruncated
    // Count the complete JSON envelope too, including escaped or multibyte package names.
    var bytes = buildJsonObject {
        observationId?.let { put("observationId", it) }
        put("package", packageName); put("nodes", JsonArray(emptyList())); put("truncated", false)
    }.toString().toByteArray(Charsets.UTF_8).size
    for (n in nodes) {
        if (!n.visible || n.right <= n.left || n.bottom <= n.top ||
            (n.text.isBlank() && n.description.isBlank() && n.hint.isBlank() &&
                !n.clickable && !n.longClickable && !n.editable && !n.scrollable &&
                n.resourceId.isBlank() && !n.checkable && !n.selected && !n.focused)) continue
        val idx = keptNodes.size
        val item = buildJsonObject {
            put("index", idx)
            put("class", shortScreenText(n.className.substringAfterLast('.'), 80))
            val resourceId = shortScreenText(n.resourceId.substringAfter(":id/"), 64)
            if (resourceId.isNotBlank()) put("resourceId", resourceId)
            if (n.checkable) put("checked", n.checked)
            if (n.selected) put("selected", true)
            if (!n.password && n.text.isNotBlank()) put("text", shortScreenText(n.text))
            if (!n.password && n.description.isNotBlank()) put("description", shortScreenText(n.description))
            if (!n.password && n.hint.isNotBlank()) put("hint", shortScreenText(n.hint, 100))
            putJsonArray("center") { add(n.centerX); add(n.centerY) }
            putJsonArray("bounds") { add(n.left); add(n.top); add(n.right); add(n.bottom) }
            if (n.clickable) put("clickable", true)
            if (n.longClickable) put("longClickable", true)
            if (n.editable) put("editable", true)
            if (n.scrollable) put("scrollable", true)
            if (n.focused) put("focused", true)
            if (!n.enabled) put("enabled", false)
            if (n.password) put("password", true)
        }
        val size = item.toString().toByteArray(Charsets.UTF_8).size + if (keptJson.isEmpty()) 0 else 1
        if (keptJson.size == cappedLimit || bytes + size > SCREEN_TREE_BYTES) { truncated = true; break }
        keptJson += item
        keptNodes += IndexedScreenNode(idx, n)
        bytes += size
    }
    val json = buildJsonObject {
        observationId?.let { put("observationId", it) }
        put("package", packageName)
        put("nodes", JsonArray(keptJson))
        put("truncated", truncated)
    }
    return CompactTreeResult(json, packageName, keptNodes, truncated, nodes.any { it.password })
}

internal fun compactScreenTree(
    nodes: List<ScreenNode>,
    sourceTruncated: Boolean = false,
    maxNodes: Int = SCREEN_NODE_LIMIT,
): JsonObject = compactScreenTreeWithNodes(nodes, sourceTruncated, maxNodes).json

internal fun parseScreenXmlWithNodes(
    xml: String,
    maxNodes: Int = SCREEN_NODE_LIMIT,
    observationId: String? = null,
): CompactTreeResult {
    require(xml.toByteArray().size <= 1024 * 1024 && !xml.contains("<!DOCTYPE", true) && !xml.contains("<!ENTITY", true))
    val parser = XmlPullParserFactory.newInstance().newPullParser()
    parser.setInput(xml.reader())
    val nodes = mutableListOf<ScreenNode>()
    var scanned = 0
    val bounds = Regex("\\[(-?\\d+),(-?\\d+)\\]\\[(-?\\d+),(-?\\d+)\\]")
    while (parser.next() != XmlPullParser.END_DOCUMENT) {
        if (parser.eventType != XmlPullParser.START_TAG || parser.name != "node") continue
        if (++scanned > SCREEN_SCAN_LIMIT) break
        fun attr(name: String) = parser.getAttributeValue(null, name).orEmpty()
        val b = bounds.matchEntire(attr("bounds"))?.groupValues?.drop(1)?.map { it.toIntOrNull() } ?: continue
        if (b.any { it == null || it !in 0..32767 }) continue
        val left = b[0]!!; val top = b[1]!!; val right = b[2]!!; val bottom = b[3]!!
        val clickable = attr("clickable") == "true"
        val longClickable = attr("long-clickable") == "true"
        val scrollable = attr("scrollable") == "true"
        val rect = ScreenBounds(left, top, right, bottom)
        nodes += ScreenNode(
            packageName = attr("package"),
            className = attr("class"),
            text = attr("text"),
            description = attr("content-desc"),
            left = left, top = top, right = right, bottom = bottom,
            visible = attr("visible-to-user") != "false",
            clickable = clickable,
            editable = attr("editable") == "true" || attr("class").endsWith("EditText"),
            scrollable = scrollable,
            password = attr("password") == "true",
            resourceId = attr("resource-id"),
            checkable = attr("checkable") == "true",
            checked = attr("checked") == "true",
            selected = attr("selected") == "true",
            longClickable = longClickable,
            focused = attr("focused") == "true",
            enabled = attr("enabled") != "false",
            clickBounds = rect.takeIf { clickable },
            longClickBounds = rect.takeIf { longClickable },
            scrollBounds = rect.takeIf { scrollable },
        )
    }
    return compactScreenTreeWithNodes(nodes, scanned > SCREEN_SCAN_LIMIT, maxNodes, observationId)
}

internal fun parseScreenXml(xml: String): JsonObject = parseScreenXmlWithNodes(xml).json
