package dev.ghosticus.vectorlayers.core.workflow

import dev.ghosticus.vectorlayers.core.Background
import dev.ghosticus.vectorlayers.core.LayerMode
import dev.ghosticus.vectorlayers.core.PixelRect
import dev.ghosticus.vectorlayers.core.Preset
import dev.ghosticus.vectorlayers.core.Settings
import dev.ghosticus.vectorlayers.core.Stage
import kotlin.math.abs

/** The background choices offered to people, mapped onto the engine's [Background] modes. */
enum class BackgroundChoice(val label: String, val description: String, val engine: Background) {
    AUTO("Automatic", "Removes the color surrounding the artwork, plus any transparency.", Background.AUTO),
    TRANSPARENT("Transparent", "Removes only transparent pixels. Every opaque color is kept.", Background.PRESERVE),
    MANUAL("Pick color", "Removes the color you choose. Tap the image to sample it.", Background.MANUAL),
    PRESERVE("Keep all", "Keeps the whole canvas. Transparent areas are filled with the chosen color.", Background.CANVAS)
}

/**
 * User-facing conversion choices shared by every front end. Defaults suit most flat
 * illustrations: Balanced, Stacked, automatic background and conservative cleanup.
 * [toSettings] and [from] translate to and from the engine's [Settings].
 */
data class ConversionOptions(
    val name: String = "",
    val preset: Preset = Preset.BALANCED,
    val layerMode: LayerMode = LayerMode.STACKED,
    val background: BackgroundChoice = BackgroundChoice.AUTO,
    val manualRgb: Int = 0xffffff,
    val backgroundTolerance: Double = 10.0,
    val colorTolerance: Double = 5.6,
    val maxColors: Int = 24,
    val minPixels: Int = 2,
    val curveTolerance: Double = Preset.BALANCED.fitError,
    val diagonalShortcuts: Boolean = true,
    val alphaThreshold: Int = 128,
    val autoBacking: Boolean = true,
    val backingRgb: Int = DEFAULT_BACKING,
    /** Part of the source to convert, or null for the whole image. */
    val region: PixelRect? = null,
    /** Corner rounding in source pixels; 0 keeps corners. */
    val cornerRadius: Double = 0.0
) {
    fun withPreset(preset: Preset): ConversionOptions {
        val defaults = preset.settings()
        return copy(preset = preset, colorTolerance = defaults.colorTolerance, maxColors = defaults.maxColors,
            minPixels = defaults.minPixels, curveTolerance = if (preset == Preset.REFERENCE) curveTolerance else preset.fitError)
    }

    fun restoreAdvanced() = ConversionOptions(name = name, preset = preset, layerMode = layerMode, background = background,
        manualRgb = manualRgb, autoBacking = autoBacking, backingRgb = backingRgb, region = region).withPreset(preset)

    fun toSettings(): Settings = preset.settings().copy(
        background = background.engine,
        manualRgb = manualRgb,
        backgroundTolerance = backgroundTolerance,
        alphaThreshold = alphaThreshold,
        maxColors = maxColors,
        colorTolerance = colorTolerance,
        minPixels = minPixels,
        simplify = if (preset == Preset.REFERENCE && !diagonalShortcuts) 0.0 else 0.45,
        layerMode = layerMode,
        backingRgb = if (autoBacking) null else backingRgb,
        fitError = if (preset == Preset.REFERENCE || abs(curveTolerance - preset.fitError) < 1e-9) null else curveTolerance,
        region = region,
        cornerRadius = cornerRadius.takeIf { it >= Settings.MIN_RADIUS && preset != Preset.REFERENCE }
    )

    companion object {
        const val DEFAULT_BACKING = 0x1c1b19

        /** Options that reproduce [settings], for converting a project's source again. */
        fun from(settings: Settings, name: String) = ConversionOptions(
            name = name,
            preset = settings.preset,
            layerMode = settings.layerMode,
            background = BackgroundChoice.entries.first { it.engine == settings.background },
            manualRgb = settings.manualRgb,
            backgroundTolerance = settings.backgroundTolerance,
            colorTolerance = settings.colorTolerance,
            maxColors = settings.maxColors,
            minPixels = settings.minPixels,
            curveTolerance = settings.fitError ?: settings.preset.fitError.takeIf { it > 0 } ?: Preset.BALANCED.fitError,
            diagonalShortcuts = settings.simplify > 0,
            alphaThreshold = settings.alphaThreshold,
            autoBacking = settings.backingRgb == null,
            backingRgb = settings.backingRgb ?: DEFAULT_BACKING,
            region = settings.region,
            cornerRadius = settings.cornerRadius ?: 0.0
        )
    }
}

/** Progress text and an overall fraction for a conversion stage, for any progress indicator. */
data class ConversionProgress(val stage: String, val fraction: Float, val cancelling: Boolean = false) {
    companion object {
        fun of(stage: Stage, fraction: Double) = ConversionProgress(label(stage), overall(stage, fraction))

        fun label(stage: Stage) = when (stage) {
            Stage.SEGMENTING -> "Separating colors"
            Stage.TRACING -> "Tracing outlines"
            Stage.SILHOUETTE -> "Building base silhouette"
            Stage.FITTING -> "Fitting curves"
        }

        private fun overall(stage: Stage, fraction: Double) = when (stage) {
            Stage.SEGMENTING -> 0.05f
            Stage.TRACING -> 0.35f + 0.3f * fraction.toFloat().coerceIn(0f, 1f)
            Stage.SILHOUETTE -> 0.68f
            Stage.FITTING -> 0.75f
        }
    }
}

object ConversionMessages {
    const val OUT_OF_MEMORY = "Not enough memory for this image with these settings. Try Clean, fewer colors or a smaller image."

    /** A plain-language explanation of an engine failure. */
    fun describe(error: Throwable): String {
        val message = error.message ?: ""
        return when {
            error is OutOfMemoryError -> OUT_OF_MEMORY
            "Too many" in message || "Unable to validate" in message ->
                "This image is too detailed for these settings. Try Clean, fewer colors or a larger minimum feature size."
            "Empty color mask" in message -> "No artwork was found. Try a different background option."
            message.isNotBlank() -> "Conversion failed: $message"
            else -> "Conversion failed."
        }
    }

    /** The name given to a project created by converting another project's source again. */
    fun regeneratedName(name: String, maxLength: Int): String {
        val suffix = " (new settings)"
        return name.take(maxLength - suffix.length).trimEnd() + suffix
    }
}
