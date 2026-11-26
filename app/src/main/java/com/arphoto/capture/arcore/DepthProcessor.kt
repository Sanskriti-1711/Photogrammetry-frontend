package com.arphoto.capture.arcore

import android.media.Image
import com.google.ar.core.Frame
import java.nio.ByteOrder

object DepthProcessor {

    private const val CONFIDENCE_THRESHOLD = 80 // [0..255]
    private const val MIN_VALID_PIXELS_FOR_MASK_CHECK = 500
    private const val MIN_RETAINED_VALID_RATIO = 0.15f

    /**
     * Apply confidence masking to depth image.
     * Sets low-confidence pixels to 0.
     */
    fun applyConfidenceMask(
        depthImage: Image,
        frame: Frame
    ): ShortArray {
        val depthArray = extractDepthArray(depthImage)
        val originalDepth = depthArray.copyOf()

        // Get confidence image
        val confidenceImage = try {
            frame.acquireRawDepthConfidenceImage()
        } catch (e: Exception) {
            // If confidence not available, return original depth
            return depthArray
        }

        val width = depthImage.width
        val height = depthImage.height
        val maskWidth = minOf(width, confidenceImage.width)
        val maskHeight = minOf(height, confidenceImage.height)
        val confidencePlane = confidenceImage.planes[0]
        val confidenceBuffer = confidencePlane.buffer
        val confidenceRowStride = confidencePlane.rowStride
        val confidencePixelStride = confidencePlane.pixelStride

        var originalValidPixels = 0
        var retainedValidPixels = 0
        try {
            // Mask low-confidence pixels.
            for (y in 0 until maskHeight) {
                for (x in 0 until maskWidth) {
                    val idx = y * width + x
                    val depthMm = depthArray[idx].toInt() and 0xFFFF
                    if (depthMm > 0) {
                        originalValidPixels += 1
                    }

                    val confOffset = y * confidenceRowStride + x * confidencePixelStride
                    val confidence = confidenceBuffer.get(confOffset).toInt() and 0xFF
                    if (confidence < CONFIDENCE_THRESHOLD) {
                        depthArray[idx] = 0
                    } else if (depthMm > 0) {
                        retainedValidPixels += 1
                    }
                }
            }
        } finally {
            confidenceImage.close()
        }

        // If masking removes almost all depth, keep original depth to avoid empty reconstruction.
        if (originalValidPixels >= MIN_VALID_PIXELS_FOR_MASK_CHECK) {
            val retainedRatio = retainedValidPixels.toFloat() / originalValidPixels.toFloat()
            if (retainedRatio < MIN_RETAINED_VALID_RATIO) {
                return originalDepth
            }
        }

        return depthArray
    }

    private fun extractDepthArray(depthImage: Image): ShortArray {
        val width = depthImage.width
        val height = depthImage.height
        val out = ShortArray(width * height)
        val plane = depthImage.planes[0]
        val depthBuffer = plane.buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride

        for (y in 0 until height) {
            val rowStart = y * rowStride
            for (x in 0 until width) {
                val depthOffset = rowStart + x * pixelStride
                out[y * width + x] = depthBuffer.getShort(depthOffset)
            }
        }
        return out
    }

    /**
     * Resize depth map using nearest-neighbor so RGB/depth dimensions match for backend fusion.
     */
    fun resizeDepthNearest(
        depthValues: ShortArray,
        srcWidth: Int,
        srcHeight: Int,
        dstWidth: Int,
        dstHeight: Int
    ): ShortArray {
        if (srcWidth == dstWidth && srcHeight == dstHeight) return depthValues

        val out = ShortArray(dstWidth * dstHeight)
        for (y in 0 until dstHeight) {
            val srcY = (y * srcHeight) / dstHeight
            val clampedSrcY = minOf(srcY, srcHeight - 1)
            for (x in 0 until dstWidth) {
                val srcX = (x * srcWidth) / dstWidth
                val clampedSrcX = minOf(srcX, srcWidth - 1)
                out[y * dstWidth + x] = depthValues[clampedSrcY * srcWidth + clampedSrcX]
            }
        }
        return out
    }
}
