package io.github.bytejuno.thetacore.ui.theme

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/** Guards host UI screens against introducing raw Material 3 controls outside shared primitives. */
class UiConsistencyGuardTest {
    private val allowlist = setOf(
        "HyperComponents.kt",
        "HostThetaUiKit.kt",
        "Md3SettingsCards.kt",
        "Md3SettingsShell.kt",
        "MiuixSettingsCards.kt",
        "MiuixSettingsShell.kt",
        "Md3ChatShell.kt",
        "MiuixChatShell.kt",
        "ChatReadingChrome.kt",
        "FloatingProgressWindow.kt",
        "OverlayResultCardWindow.kt",
        "VirtualDisplayPreviewPanel.kt",
    )

    private val rawControlPattern = Regex(
        """\b(AlertDialog|ModalBottomSheet|OutlinedTextField|TextField|DropdownMenu|Button|FilledTonalButton|OutlinedButton|FilterChip|Switch|Checkbox|Slider|LinearProgressIndicator|CircularProgressIndicator|HorizontalDivider)\s*\(""",
    )

    @Test
    fun businessUiUsesThetaPrimitivesInsteadOfRawMaterialControls() {
        val candidates = listOf(
            File("src/main/kotlin/io/github/bytejuno/thetacore"),
            File("app/src/main/kotlin/io/github/bytejuno/thetacore"),
        )
        val root = candidates.firstOrNull { it.isDirectory }
            ?: error("Could not locate app source root from ${File(".").absolutePath}")

        val violations = mutableListOf<String>()
        root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && it.name !in allowlist }
            .forEach { file ->
                var inBlockComment = false
                file.readLines(Charsets.UTF_8).forEachIndexed { index, rawLine ->
                    var line = rawLine
                    if (inBlockComment) {
                        val end = line.indexOf("*/")
                        if (end < 0) return@forEachIndexed
                        line = line.substring(end + 2)
                        inBlockComment = false
                    }
                    val blockStart = line.indexOf("/*")
                    if (blockStart >= 0) {
                        val blockEnd = line.indexOf("*/", blockStart + 2)
                        if (blockEnd >= 0) {
                            line = line.removeRange(blockStart, blockEnd + 2)
                        } else {
                            line = line.substring(0, blockStart)
                            inBlockComment = true
                        }
                    }
                    val trimmed = line.trim()
                    if (trimmed.startsWith("//") || trimmed.startsWith("*")) return@forEachIndexed
                    val lineNoString = trimmed.replace(Regex("\"(?:\\\\.|[^\"])*\""), "\"\"")
                    val codePart = lineNoString.substringBefore("//")
                    val match = rawControlPattern.find(codePart)
                    if (match != null) {
                        violations += "${file.relativeTo(root).path}:${index + 1}: ${match.value.trim()} -> ${trimmed}"
                    }
                }
            }

        assertTrue(
            "Found raw Material 3 controls outside shared primitives:\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }
}
