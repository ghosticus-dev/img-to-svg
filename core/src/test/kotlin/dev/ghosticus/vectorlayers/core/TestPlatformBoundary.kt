package dev.ghosticus.vectorlayers.core

import java.io.File
import kotlin.test.*

/**
 * Keeps the engine shareable between the Android app and a future desktop app: core's main
 * sources may use only the JDK APIs that both platforms provide, plus kotlinx.serialization.
 * Platform services (decoding, rendering, file dialogs, lifecycle) belong behind adapters.
 */
class TestPlatformBoundary {
    private val forbidden = listOf("android.", "androidx.", "java.awt", "javax.imageio", "javax.swing", "javafx.", "org.jetbrains.skia")

    @Test fun coreUsesNoPlatformSpecificApis() {
        val sources = File("src/main/kotlin").walkTopDown().filter { it.extension == "kt" }.toList()
        assertTrue(sources.size > 10, "core sources not found from ${File(".").absolutePath}")
        val offenders = sources.flatMap { file ->
            file.readLines().withIndex()
                .filter { (_, line) -> line.trimStart().startsWith("import ") && forbidden.any { line.contains(" $it") } }
                .map { (i, line) -> "${file.name}:${i + 1}: ${line.trim()}" }
        }
        assertTrue(offenders.isEmpty(), "Platform imports in core:\n" + offenders.joinToString("\n"))
    }
}
