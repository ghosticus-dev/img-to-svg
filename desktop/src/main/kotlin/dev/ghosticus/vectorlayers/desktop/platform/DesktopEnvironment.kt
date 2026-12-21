package dev.ghosticus.vectorlayers.desktop.platform

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.time.Instant
import java.util.Properties

val isMac = System.getProperty("os.name").startsWith("Mac")

/**
 * Where the desktop app keeps its data, and its small settings file.
 *
 * Projects live in a per-user folder, `%LOCALAPPDATA%\Img-to-SVG\projects` on Windows, so a
 * portable copy of the app can be moved, replaced or run from removable media without losing the
 * library. The folder can be changed with `--data-dir <path>`, the `imgtosvg.dataDir` system
 * property or the `IMG_TO_SVG_DATA_DIR` environment variable, for example to keep everything on
 * a USB drive next to the app.
 */
class DesktopEnvironment(val dataDir: Path) {
    val projectsDir: Path = dataDir.resolve("projects")
    private val settingsFile = dataDir.resolve("settings.properties")
    private val logFile = dataDir.resolve("logs").resolve("img-to-svg.log")
    private val settings = Properties()

    init {
        Files.createDirectories(projectsDir)
        try {
            if (Files.isRegularFile(settingsFile)) Files.newInputStream(settingsFile).use { settings.load(it) }
        } catch (e: IOException) {
            // A damaged settings file only loses preferences; it is rewritten on the next change.
        }
    }

    @Synchronized
    fun setting(key: String): String? = settings.getProperty(key)

    @Synchronized
    fun setSetting(key: String, value: String?) {
        if (value == null) settings.remove(key) else settings.setProperty(key, value)
        try {
            val tmp = settingsFile.resolveSibling("settings.properties.tmp")
            Files.newOutputStream(tmp).use { settings.store(it, "Img-to-SVG desktop settings") }
            Files.move(tmp, settingsFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: IOException) {
            log("settings not saved: ${e.message}")
        }
    }

    /** Appends a line to the local log (conversion timings, failures). Never leaves the machine. */
    @Synchronized
    fun log(message: String) {
        try {
            Files.createDirectories(logFile.parent)
            if (Files.exists(logFile) && Files.size(logFile) > 2_000_000)
                Files.move(logFile, logFile.resolveSibling("img-to-svg.old.log"), StandardCopyOption.REPLACE_EXISTING)
            Files.write(logFile, "${Instant.now()} $message\n".toByteArray(Charsets.UTF_8),
                StandardOpenOption.CREATE, StandardOpenOption.APPEND)
        } catch (e: IOException) {
            // Logging must never break the app.
        }
    }

    companion object {
        const val APP_NAME = "Img-to-SVG"

        fun resolveDataDir(explicit: String? = null): Path {
            val chosen = explicit
                ?: System.getProperty("imgtosvg.dataDir")
                ?: System.getenv("IMG_TO_SVG_DATA_DIR")
            if (!chosen.isNullOrBlank()) return Paths.get(chosen).toAbsolutePath().normalize()
            if (isMac) return Paths.get(System.getProperty("user.home"), "Library", "Application Support", APP_NAME)
            val local = System.getenv("LOCALAPPDATA")
            if (!local.isNullOrBlank()) return Paths.get(local, APP_NAME)
            return Paths.get(System.getProperty("user.home"), ".img-to-svg")
        }
    }
}
