package dev.ghosticus.vectorlayers.desktop.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * The app mark shared with the Android launcher icon: a dark base silhouette with two color
 * layers above it, on the brand teal. Paths are in a 108-unit square.
 */
object Logo {
    const val BACKGROUND = "M24,6 L84,6 C94,6 102,14 102,24 L102,84 C102,94 94,102 84,102 L24,102 C14,102 6,94 6,84 L6,24 C6,14 14,6 24,6 Z"
    val layers = listOf(
        0xFF1F5F58.toInt() to BACKGROUND,
        0xFF17211F.toInt() to "M36,44 C36,36 44,32 52,34 C58,28 70,30 72,40 C80,42 82,54 76,60 L76,70 C76,76 70,78 64,76 L40,76 C34,76 32,70 34,64 C28,58 30,48 36,44 Z",
        0xFFF2B544.toInt() to "M40,46 C40,40 46,37 52,39 C57,34 66,36 67,43 C73,45 74,54 70,58 L56,58 C52,62 46,62 44,58 C38,57 37,50 40,46 Z",
        0xFFF6EFE3.toInt() to "M44,64 L68,64 C71,64 72,66 72,68 C72,70 71,72 68,72 L44,72 C41,72 40,70 40,68 C40,66 41,64 44,64 Z"
    )

    val vector: ImageVector by lazy {
        val builder = ImageVector.Builder("logo", 108.dp, 108.dp, 108f, 108f)
        for ((argb, d) in layers) builder.addPath(addPathNodes(d), fill = SolidColor(Color(argb)))
        builder.build()
    }
}
