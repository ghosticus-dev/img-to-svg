package dev.ghosticus.vectorlayers.desktop.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material3.LocalContentColor
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// The same palette as the Android app: deep teal, warm amber and paper neutrals.
private val Light = lightColorScheme(
    primary = Color(0xFF1F5F58), onPrimary = Color.White,
    primaryContainer = Color(0xFFCDE8E2), onPrimaryContainer = Color(0xFF00201C),
    secondary = Color(0xFF9A5B0E), onSecondary = Color.White,
    secondaryContainer = Color(0xFFFCE2C2), onSecondaryContainer = Color(0xFF301800),
    tertiary = Color(0xFF4B5C92),
    background = Color(0xFFF8F6F2), onBackground = Color(0xFF1C1B19),
    surface = Color(0xFFF8F6F2), onSurface = Color(0xFF1C1B19),
    surfaceVariant = Color(0xFFE5E1D9), onSurfaceVariant = Color(0xFF4A4740),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF3F0EA),
    surfaceContainer = Color(0xFFEDEAE3), surfaceContainerHigh = Color(0xFFE7E4DD),
    surfaceContainerHighest = Color(0xFFE1DED7),
    outline = Color(0xFF7B776E), outlineVariant = Color(0xFFCCC7BD),
    error = Color(0xFFB3261E), errorContainer = Color(0xFFF9DEDC), onErrorContainer = Color(0xFF410E0B)
)

private val Dark = darkColorScheme(
    primary = Color(0xFF8ED3C8), onPrimary = Color(0xFF003731),
    primaryContainer = Color(0xFF0E4A43), onPrimaryContainer = Color(0xFFCDE8E2),
    secondary = Color(0xFFF5BC70), onSecondary = Color(0xFF4A2800),
    secondaryContainer = Color(0xFF6B3F00), onSecondaryContainer = Color(0xFFFCE2C2),
    tertiary = Color(0xFFB4C4FF),
    background = Color(0xFF141413), onBackground = Color(0xFFE6E2DA),
    surface = Color(0xFF141413), onSurface = Color(0xFFE6E2DA),
    surfaceVariant = Color(0xFF3B3934), onSurfaceVariant = Color(0xFFCBC6BC),
    surfaceContainerLowest = Color(0xFF0F0F0E), surfaceContainerLow = Color(0xFF1C1C1A),
    surfaceContainer = Color(0xFF21201E), surfaceContainerHigh = Color(0xFF2B2A28),
    surfaceContainerHighest = Color(0xFF363532),
    outline = Color(0xFF959086), outlineVariant = Color(0xFF4A4740)
)

/** A denser type scale than the phone app: desktop panels are read at arm's length with a mouse. */
private val DesktopType = Typography().run {
    copy(
        titleLarge = titleLarge.copy(fontSize = 20.sp, lineHeight = 26.sp),
        titleMedium = titleMedium.copy(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
        titleSmall = titleSmall.copy(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold),
        bodyLarge = bodyLarge.copy(fontSize = 14.sp, lineHeight = 20.sp),
        bodyMedium = bodyMedium.copy(fontSize = 13.sp, lineHeight = 18.sp),
        bodySmall = bodySmall.copy(fontSize = 12.sp, lineHeight = 16.sp),
        labelLarge = labelLarge.copy(fontSize = 13.sp),
        labelMedium = labelMedium.copy(fontSize = 12.sp),
        labelSmall = labelSmall.copy(fontSize = 11.sp)
    )
}

val Mono = TextStyle(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, fontSize = 12.sp)

@Composable
fun AppTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val scheme = if (dark) Dark else Light
    // Text outside a Surface takes LocalContentColor, which defaults to black: set it to the
    // on-background color so headings stay readable in the dark theme too.
    MaterialTheme(colorScheme = scheme, typography = DesktopType) {
        CompositionLocalProvider(LocalContentColor provides scheme.onBackground, content = content)
    }
}

/** Line icons drawn for this app on a 24-unit grid (shared style with the Android app). */
object Icons {
    private fun icon(name: String, vararg paths: String, width: Float = 1.8f): ImageVector {
        val builder = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        for (d in paths) builder.addPath(
            pathData = addPathNodes(d), fill = null, stroke = SolidColor(Color.Black),
            strokeLineWidth = width, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round
        )
        return builder.build()
    }

    val Add = icon("add", "M12 5v14M5 12h14", width = 2.2f)
    val Back = icon("back", "M19 12H5M11 6l-6 6 6 6")
    val Home = icon("home", "M4 11l8-7 8 7", "M6 9.5V20h12V9.5")
    val More = icon("more", "M12 5h0.01M12 12h0.01M12 19h0.01", width = 3f)
    val Merge = icon("merge", "M12 3l8 4.5-8 4.5-8-4.5 8-4.5Z", "M12 15v6M9 18l3 3 3-3")
    val PanelClose = icon("panel_close", "M4 5h16v14H4Z", "M9 5v14", "M16.5 9l-3 3 3 3")
    val PanelOpen = icon("panel_open", "M4 5h16v14H4Z", "M9 5v14", "M13.5 9l3 3-3 3")
    val Undo = icon("undo", "M9 14L4 9l5-5M4 9h11a5 5 0 0 1 0 10h-3")
    val Redo = icon("redo", "M15 14l5-5-5-5M20 9H9a5 5 0 0 0 0 10h3")
    val Eye = icon("eye", "M2 12s3.5-7 10-7 10 7 10 7-3.5 7-10 7S2 12 2 12Z", "M12 9a3 3 0 1 0 0 6a3 3 0 1 0 0-6Z")
    val EyeOff = icon("eye_off", "M2 12s3.5-7 10-7c2 0 3.7 0.6 5.1 1.5M22 12s-3.5 7-10 7c-2 0-3.7-0.6-5.1-1.5", "M4 4l16 16")
    val Lock = icon("lock", "M6 11h12v10H6Z", "M8.5 11V7.5a3.5 3.5 0 0 1 7 0V11")
    val LockOpen = icon("lock_open", "M6 11h12v10H6Z", "M8.5 11V7.5a3.5 3.5 0 0 1 6.6-1.6")
    val Fit = icon("fit", "M4 9V4h5M15 4h5v5M20 15v5h-5M9 20H4v-5")
    val ZoomIn = icon("zoom_in", "M10.5 4a6.5 6.5 0 1 0 0 13a6.5 6.5 0 1 0 0-13Z", "M15.5 15.5L20 20M10.5 7.5v6M7.5 10.5h6")
    val ZoomOut = icon("zoom_out", "M10.5 4a6.5 6.5 0 1 0 0 13a6.5 6.5 0 1 0 0-13Z", "M15.5 15.5L20 20M7.5 10.5h6")
    val Actual = icon("actual", "M4 5h16v14H4Z", "M8 9v6M12.5 9v6M16 9v6M10.25 11h0.01M10.25 13.5h0.01", width = 1.6f)
    val Layers = icon("layers", "M12 3l9 5-9 5-9-5 9-5Z", "M3 13l9 5 9-5", "M3 17.5l9 5 9-5")
    val Export = icon("export", "M12 3v12M7 8l5-5 5 5", "M5 14v6h14v-6")
    val Import = icon("import", "M12 15V3M7 10l5 5 5-5", "M5 14v6h14v-6")
    val Delete = icon("delete", "M4 7h16M9 7V4h6v3", "M6 7l1 13h10l1-13")
    val Close = icon("close", "M6 6l12 12M18 6L6 18")
    val Check = icon("check", "M5 12l5 5 9-10", width = 2.2f)
    val Edit = icon("edit", "M4 20h4L18 10l-4-4L4 16v4Z", "M13 7l4 4")
    val Up = icon("up", "M12 19V5M6 11l6-6 6 6")
    val Down = icon("down", "M12 5v14M6 13l6 6 6-6")
    val ChevronDown = icon("chevron_down", "M6 9l6 6 6-6")
    val ChevronRight = icon("chevron_right", "M9 6l6 6-6 6")
    val Dropper = icon("dropper", "M14.5 3.5l6 6-2.5 2.5-6-6 2.5-2.5Z", "M12.5 7.5L5 15v4h4l7.5-7.5")
    val Image = icon("image", "M4 5h16v14H4Z", "M4 16l5-5 4 4 3-3 4 4", "M15.5 8.5h0.01")
    val Copy = icon("copy", "M8 8h12v12H8Z", "M4 16V4h12")
    val Refresh = icon("refresh", "M20 11a8 8 0 1 0-2.3 5.7", "M20 4v7h-7")
    val Reset = icon("reset", "M4 11a8 8 0 1 1 2.3 5.7", "M4 4v7h7")
    val Folder = icon("folder", "M3 6h6l2 2h10v11H3Z")
    val Package = icon("package", "M4 7.5l8-4 8 4v9l-8 4-8-4Z", "M4 7.5l8 4 8-4M12 11.5v9")
    val Keyboard = icon("keyboard", "M3 6h18v12H3Z", "M7 10h0.01M11 10h0.01M15 10h0.01M7 14h10", width = 1.7f)
    val Save = icon("save", "M5 4h11l3 3v13H5Z", "M8 4v5h7V4M8 20v-6h8v6")
    val Base = icon("base", "M3 17.5l9 4.5 9-4.5", "M3 13l9 4.5 9-4.5L12 8.5Z")
    val Palette = icon("palette", "M12 3a9 9 0 1 0 0 18c1.5 0 2-1 2-2s-1-1.5-1-2.5 1-1.5 2-1.5h2a4 4 0 0 0 4-4c0-4.5-4-8-9-8Z",
        "M7.5 11h0.01M10 7h0.01M15 7.5h0.01")
    val Info = icon("info", "M12 3a9 9 0 1 0 0 18a9 9 0 1 0 0-18Z", "M12 11v5M12 8h0.01")
    val Warning = icon("warning", "M12 4l9 16H3Z", "M12 10v4M12 17h0.01")
}
