package io.github.bytejuno.thetacore.screen

/** Keep this identity local. Never expose hidden/password content in failures. */
internal fun ScreenNode.sameTarget(other: ScreenNode) =
    packageName == other.packageName && windowId == other.windowId &&
        className == other.className && resourceId == other.resourceId &&
        text == other.text && description == other.description && hint == other.hint &&
        editable == other.editable && password == other.password && clickable == other.clickable &&
        longClickable == other.longClickable && scrollable == other.scrollable &&
        checkable == other.checkable && checked == other.checked && selected == other.selected

internal fun ScreenObservationSnapshot.confirmTarget(
    original: ScreenNode,
    fresh: CompactTreeResult,
    width: Int,
    height: Int,
): ScreenNode? {
    if (width != displayWidth || height != displayHeight || packageName.isBlank() ||
        packageName != fresh.packageName || original.packageName != packageName || !original.enabled) return null
    val matches = fresh.kept.map { it.node }.filter { original.sameTarget(it) }
    val exact = matches.filter { it.bounds == original.bounds }
    val target = if (exact.isNotEmpty()) exact.singleOrNull() else {
        // Missing rows in a partial snapshot could contain another identical label.
        if (truncated || fresh.truncated || original.password ||
            (original.text.isBlank() && original.description.isBlank() && original.hint.isBlank()) ||
            nodes.count { original.sameTarget(it.node) } != 1 ||
            fresh.kept.any { (_, n) ->
                n.bounds == original.bounds || (n.clickable && n.bounds.area <= original.bounds.area * 2 &&
                    original.centerX in n.left until n.right && original.centerY in n.top until n.bottom)
            }) return null
        matches.singleOrNull()
    } ?: return null
    return target.takeIf { it.visible && it.enabled && it.centerX in 0 until width && it.centerY in 0 until height }
}

private data class ScrollAnchor(val id: String, val label: String, val description: String, val role: String)

private fun ScreenObservationSnapshot.anchors(area: ScreenBounds?): Map<ScrollAnchor, ScreenNode> =
    nodes.map { it.node }.filter {
        !it.password && (it.text.isNotBlank() || it.description.isNotBlank()) &&
            it.packageName == packageName && !it.scrollable &&
            (area == null || it.centerX in area.left until area.right && it.centerY in area.top until area.bottom)
    }.groupBy { ScrollAnchor(it.resourceId, it.text, it.description, it.className) }
        .mapNotNull { (key, group) -> group.singleOrNull()?.let { key to it } }.toMap()

internal enum class ScrollEvidence { MOVED, OPPOSITE, UNCHANGED, UNVERIFIED }

internal fun scrollEvidence(
    before: ScreenObservationSnapshot?,
    after: ScreenObservationSnapshot,
    action: ScreenAction,
    event: ScreenScrollEvent? = null,
): ScrollEvidence {
    if (before == null || before.packageName.isBlank() || before.packageName != after.packageName ||
        before.displayWidth != after.displayWidth || before.displayHeight != after.displayHeight) {
        return ScrollEvidence.UNVERIFIED
    }
    val area = action.targetBounds ?: action.optionalNumber("index")?.let { index ->
        before.nodeAt(index)?.node?.let { it.scrollBounds ?: it.bounds }
    }
    val now = after.anchors(area)
    val directions = before.anchors(area).mapNotNull { (id, old) ->
        val new = now[id] ?: return@mapNotNull null
        if (old.windowId != new.windowId) return@mapNotNull null
        val delta = when (action.optionalText("direction")) {
            "down" -> old.centerY - new.centerY
            "up" -> new.centerY - old.centerY
            "right" -> old.centerX - new.centerX
            "left" -> new.centerX - old.centerX
            else -> return@mapNotNull null
        }
        when {
            delta >= 4 -> 1
            delta <= -4 -> -1
            else -> null
        }
    }
    // A window event cannot by itself distinguish sibling lists, so only trust an
    // unambiguous container that is still visible on the same display after dispatch.
    fun ScreenObservationSnapshot.matchesScrollWindow(e: ScreenScrollEvent): Boolean {
        if (truncated || e.packageName != packageName || e.windowId < 0) return false
        val list = nodes.singleOrNull { it.node.scrollable && it.node.windowId == e.windowId }?.node ?: return false
        return area == null || area == list.bounds
    }
    val eventDelta = event?.takeIf { before.matchesScrollWindow(it) && after.matchesScrollWindow(it) }?.let {
        when (action.optionalText("direction")) {
            "down" -> it.dy.toLong()
            "up" -> -it.dy.toLong()
            "right" -> it.dx.toLong()
            "left" -> -it.dx.toLong()
            else -> 0L
        }
    } ?: 0L
    return when {
        eventDelta > 0 && directions.any { it < 0 } || eventDelta < 0 && directions.any { it > 0 } -> ScrollEvidence.UNVERIFIED
        eventDelta > 0 || directions.size >= 2 && directions.all { it > 0 } -> ScrollEvidence.MOVED
        eventDelta < 0 || directions.size >= 2 && directions.all { it < 0 } -> ScrollEvidence.OPPOSITE
        computeScreenDiff(before, after).screenChanged == false -> ScrollEvidence.UNCHANGED
        else -> ScrollEvidence.UNVERIFIED
    }
}
