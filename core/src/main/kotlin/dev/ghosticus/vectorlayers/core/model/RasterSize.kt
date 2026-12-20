package dev.ghosticus.vectorlayers.core.model

/** Pixel dimensions of an imported raster, independent of Android APIs. */
data class RasterSize(val width: Int, val height: Int) : java.io.Serializable {
    init {
        require(width > 0 && height > 0) { "Image dimensions must be positive." }
    }

    val pixelCount: Long get() = width.toLong() * height.toLong()
}
