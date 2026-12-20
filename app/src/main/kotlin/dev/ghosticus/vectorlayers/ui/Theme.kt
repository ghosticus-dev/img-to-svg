package dev.ghosticus.vectorlayers.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

private val Light = lightColorScheme(
    primary = Color(0xFF1F5F58),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFCDE8E2),
    onPrimaryContainer = Color(0xFF00201C),
    secondary = Color(0xFF9A5B0E),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFFCE2C2),
    onSecondaryContainer = Color(0xFF301800),
    tertiary = Color(0xFF4B5C92),
    background = Color(0xFFF8F6F2),
    onBackground = Color(0xFF1C1B19),
    surface = Color(0xFFF8F6F2),
    onSurface = Color(0xFF1C1B19),
    surfaceVariant = Color(0xFFE5E1D9),
    onSurfaceVariant = Color(0xFF4A4740),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF3F0EA),
    surfaceContainer = Color(0xFFEDEAE3),
    surfaceContainerHigh = Color(0xFFE7E4DD),
    surfaceContainerHighest = Color(0xFFE1DED7),
    outline = Color(0xFF7B776E),
    outlineVariant = Color(0xFFCCC7BD),
    error = Color(0xFFB3261E),
    errorContainer = Color(0xFFF9DEDC),
    onErrorContainer = Color(0xFF410E0B)
)

private val Dark = darkColorScheme(
    primary = Color(0xFF8ED3C8),
    onPrimary = Color(0xFF003731),
    primaryContainer = Color(0xFF0E4A43),
    onPrimaryContainer = Color(0xFFCDE8E2),
    secondary = Color(0xFFF5BC70),
    onSecondary = Color(0xFF4A2800),
    secondaryContainer = Color(0xFF6B3F00),
    onSecondaryContainer = Color(0xFFFCE2C2),
    tertiary = Color(0xFFB4C4FF),
    background = Color(0xFF141413),
    onBackground = Color(0xFFE6E2DA),
    surface = Color(0xFF141413),
    onSurface = Color(0xFFE6E2DA),
    surfaceVariant = Color(0xFF3B3934),
    onSurfaceVariant = Color(0xFFCBC6BC),
    surfaceContainerLowest = Color(0xFF0F0F0E),
    surfaceContainerLow = Color(0xFF1C1C1A),
    surfaceContainer = Color(0xFF21201E),
    surfaceContainerHigh = Color(0xFF2B2A28),
    surfaceContainerHighest = Color(0xFF363532),
    outline = Color(0xFF959086),
    outlineVariant = Color(0xFF4A4740),
)

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, content = content)
}

/** Simple line icons drawn for this app on a 24 unit grid. */
object AppIcons {
    private fun icon(name: String, vararg paths: String, width: Float = 1.8f): ImageVector {
        val builder = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        for (d in paths) builder.addPath(
            pathData = addPathNodes(d),
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = width,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        )
        return builder.build()
    }

    val Add = icon("add", "M12 5v14M5 12h14", width = 2.2f)
    val Back = icon("back", "M19 12H5M11 6l-6 6 6 6")
    val More = icon("more", "M12 5h0.01M12 12h0.01M12 19h0.01", width = 3f)
    val Undo = icon("undo", "M9 14L4 9l5-5M4 9h11a5 5 0 0 1 0 10h-3")
    val Redo = icon("redo", "M15 14l5-5-5-5M20 9H9a5 5 0 0 0 0 10h3")
    val Eye = icon("eye", "M2 12s3.5-7 10-7 10 7 10 7-3.5 7-10 7S2 12 2 12Z", "M12 9a3 3 0 1 0 0 6a3 3 0 1 0 0-6Z")
    val EyeOff = icon("eye_off", "M2 12s3.5-7 10-7c2 0 3.7 0.6 5.1 1.5M22 12s-3.5 7-10 7c-2 0-3.7-0.6-5.1-1.5", "M4 4l16 16")
    val Lock = icon("lock", "M6 11h12v10H6Z", "M8.5 11V7.5a3.5 3.5 0 0 1 7 0V11")
    val LockOpen = icon("lock_open", "M6 11h12v10H6Z", "M8.5 11V7.5a3.5 3.5 0 0 1 6.6-1.6")
    val Fit = icon("fit", "M4 9V4h5M15 4h5v5M20 15v5h-5M9 20H4v-5")
    val Layers = icon("layers", "M12 3l9 5-9 5-9-5 9-5Z", "M3 13l9 5 9-5", "M3 17.5l9 5 9-5")
    val Export = icon("export", "M12 3v12M7 8l5-5 5 5", "M5 14v6h14v-6")
    val Delete = icon("delete", "M4 7h16M9 7V4h6v3", "M6 7l1 13h10l1-13")
    val Close = icon("close", "M6 6l12 12M18 6L6 18")
    val Check = icon("check", "M5 12l5 5 9-10", width = 2.2f)
    val Edit = icon("edit", "M4 20h4L18 10l-4-4L4 16v4Z", "M13 7l4 4")
    val Up = icon("up", "M12 19V5M6 11l6-6 6 6")
    val Down = icon("down", "M12 5v14M6 13l6 6 6-6")
    val Dropper = icon("dropper", "M14.5 3.5l6 6-2.5 2.5-6-6 2.5-2.5Z", "M12.5 7.5L5 15v4h4l7.5-7.5")
    val Image = icon("image", "M4 5h16v14H4Z", "M4 16l5-5 4 4 3-3 4 4", "M15.5 8.5h0.01")
    val Copy = icon("copy", "M8 8h12v12H8Z", "M4 16V4h12")
    val Refresh = icon("refresh", "M20 11a8 8 0 1 0-2.3 5.7", "M20 4v7h-7")
    val Reset = icon("reset", "M4 11a8 8 0 1 1 2.3 5.7", "M4 4v7h7")
    val Palette = icon("palette", "M12 3a9 9 0 1 0 0 18c1.5 0 2-1 2-2s-1-1.5-1-2.5 1-1.5 2-1.5h2a4 4 0 0 0 4-4c0-4.5-4-8-9-8Z",
        "M7.5 11h0.01M10 7h0.01M15 7.5h0.01", width = 1.8f)
}
