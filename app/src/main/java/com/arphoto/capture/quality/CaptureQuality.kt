package com.arphoto.capture.quality

import android.graphics.Bitmap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

enum class QualityLevel { OK, WARN, BLOCK }

data class QualityReport(
    val level: QualityLevel = QualityLevel.OK,
    val message: String = "OK to measure",
    val meanLuma: Float = 0f,
    val clippedFraction: Float = 0f,
    val shadowFraction: Float = 0f,
    val contrast: Float = 0f,
    val sharpness: Float = 0f,
    /** Fraction of usable depth pixels, or -1 when depth was not sampled. */
    val depthValidFraction: Float = -1f
) {
    /**
     * Nothing here stops a tap. Poor light and weak depth are surfaced on the
     * chip, but the tap itself goes through and the hit test decides: it is the
     * only check that knows whether there is a surface under the finger. A field
     * session showed the depth gate rejecting taps that then hit fine, because
     * the live depth map lags the frame by a beat.
     */
    val canTap: Boolean
        get() = true
}

/**
 * Lighting and clarity check from docs/tap-measurement-plan.md 10.2.
 *
 * Thresholds are starting values taken from the plan; they still need a field
 * calibration pass. The analysis runs on a downsampled preview bitmap so it
 * costs a few milliseconds at 2 Hz.
 */
object CaptureQuality {

    const val DARK_BLOCK = 25f
    const val DARK_WARN = 45f
    const val BRIGHT_WARN = 200f
    const val BRIGHT_BLOCK = 238f
    const val CLIP_WARN = 0.08f
    const val SHADOW_WARN = 0.40f
    const val CONTRAST_WARN = 20f
    const val SHARPNESS_RELATIVE_WARN = 0.60f
    const val DEPTH_BLOCK = 0.15f
    const val DEPTH_WARN = 0.40f

    private const val CLIP_LUMA = 250f
    private const val SHADOW_LUMA = 12f

    fun fromLuma(
        luma: FloatArray,
        width: Int,
        height: Int,
        depthValidFraction: Float = -1f,
        sharpnessBaseline: Float = 0f
    ): QualityReport {
        require(width > 0 && height > 0 && luma.size >= width * height) {
            "Luma buffer is smaller than the image."
        }
        val count = width * height

        var sum = 0.0
        var sumSquares = 0.0
        var clipped = 0
        var shadow = 0
        for (i in 0 until count) {
            val value = luma[i]
            sum += value
            sumSquares += value.toDouble() * value
            if (value >= CLIP_LUMA) clipped++
            if (value <= SHADOW_LUMA) shadow++
        }
        val mean = (sum / count).toFloat()
        val variance = max(0.0, sumSquares / count - (sum / count) * (sum / count))
        val contrast = sqrt(variance).toFloat()
        val clippedFraction = clipped.toFloat() / count
        val shadowFraction = shadow.toFloat() / count
        val sharpness = laplacianVariance(luma, width, height, mean)

        val blocks = mutableListOf<String>()
        val warns = mutableListOf<String>()

        // Light is advice, not a gate: a tap is decided by the hit test, and a
        // dark scene still taps fine even when the live depth map thins out.
        if (mean < DARK_BLOCK) warns += "Dark scene - taps still work, depth will be weak"
        if (mean > BRIGHT_BLOCK) blocks += "Too much glare - tilt away from the light"
        if (depthValidFraction >= 0f && depthValidFraction < DEPTH_BLOCK) {
            warns += "Depth is unreliable here - move closer or change the angle"
        }

        if (mean >= DARK_BLOCK && mean < DARK_WARN) warns += "Getting dark - move into better light"
        if (mean in (BRIGHT_WARN + 0.001f)..BRIGHT_BLOCK) warns += "Bright highlight - tilt away from the light"
        if (clippedFraction > CLIP_WARN) warns += "Too much glare - tilt away from the light"
        if (shadowFraction > SHADOW_WARN) warns += "Heavy shadow - add light or move in"
        if (contrast < CONTRAST_WARN) warns += "Flat, featureless view - include an edge or corner"
        if (sharpnessBaseline > 0f && sharpness < sharpnessBaseline * SHARPNESS_RELATIVE_WARN) {
            warns += "Image is blurry - hold still for a moment"
        }
        if (depthValidFraction in DEPTH_BLOCK..DEPTH_WARN) {
            warns += "Weak depth - move closer or change the angle"
        }
        // DEPTH_BLOCK is now a warning line, not a gate; keep the constant name.

        val level = when {
            blocks.isNotEmpty() -> QualityLevel.BLOCK
            warns.isNotEmpty() -> QualityLevel.WARN
            else -> QualityLevel.OK
        }
        val message = when (level) {
            QualityLevel.BLOCK -> blocks.first()
            QualityLevel.WARN -> warns.first()
            QualityLevel.OK -> "OK to measure"
        }

        return QualityReport(
            level = level,
            message = message,
            meanLuma = mean,
            clippedFraction = clippedFraction,
            shadowFraction = shadowFraction,
            contrast = contrast,
            sharpness = sharpness,
            depthValidFraction = depthValidFraction
        )
    }

    /** Four-neighbour Laplacian variance, normalised by mean luminance. */
    private fun laplacianVariance(luma: FloatArray, width: Int, height: Int, mean: Float): Float {
        if (width < 3 || height < 3) return 0f
        var sum = 0.0
        var sumSquares = 0.0
        var count = 0
        for (y in 1 until height - 1) {
            val row = y * width
            for (x in 1 until width - 1) {
                val i = row + x
                val laplacian = 4f * luma[i] -
                    luma[i - 1] - luma[i + 1] - luma[i - width] - luma[i + width]
                sum += laplacian
                sumSquares += laplacian.toDouble() * laplacian
                count++
            }
        }
        if (count == 0) return 0f
        val variance = max(0.0, sumSquares / count - (sum / count) * (sum / count))
        return (sqrt(variance).toFloat() / max(mean, 1f))
    }

    /** Fraction of depth samples inside the usable 0.1 m - 10 m band. */
    fun depthValidFraction(depthMm: ShortArray): Float {
        if (depthMm.isEmpty()) return 0f
        var valid = 0
        for (raw in depthMm) {
            val metres = (raw.toInt() and 0xFFFF) / 1000f
            if (metres > 0.1f && metres < 10f) valid++
        }
        return valid.toFloat() / depthMm.size
    }

    /**
     * Luma of a preview bitmap, sampled every [step] pixels.
     *
     * One `getPixels` call copies the frame into a local array; sampling that
     * array is a few hundred thousand array reads instead of the same number
     * of JNI crossings (the old `getPixel` loop ran at 2 Hz on the main thread).
     */
    fun lumaFromBitmap(bitmap: Bitmap, step: Int = 2): Pair<FloatArray, Int> {
        val stride = max(1, min(step, min(bitmap.width, bitmap.height)))
        val sampledWidth = (bitmap.width + stride - 1) / stride
        val sampledHeight = (bitmap.height + stride - 1) / stride
        val rows = bitmap.width * bitmap.height
        val pixels = IntArray(rows)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)

        val luma = FloatArray(sampledWidth * sampledHeight)
        var index = 0
        for (y in 0 until bitmap.height step stride) {
            val row = y * bitmap.width
            for (x in 0 until bitmap.width step stride) {
                val pixel = pixels[row + x]
                val red = (pixel shr 16) and 0xFF
                val green = (pixel shr 8) and 0xFF
                val blue = pixel and 0xFF
                luma[index++] = 0.299f * red + 0.587f * green + 0.114f * blue
            }
        }
        return luma to sampledWidth
    }
}
