package dev.ghosticus.vectorlayers

import android.app.Application
import dev.ghosticus.vectorlayers.core.project.ProjectStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class ImgToSvgApplication : Application() {
    /** Projects live in app-private storage and are excluded from backup. */
    val store: ProjectStore by lazy { ProjectStore(filesDir.toPath().resolve("projects")) }

    /** Outlives screens so a pending save can finish after navigation or rotation. */
    val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
}
