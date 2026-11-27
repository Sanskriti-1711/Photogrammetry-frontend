package com.arphoto.capture.measurement

import kotlin.math.max

/**
 * Screen <-> camera image mapping for the live preview, and world -> image
 * projection for the markers.
 *
 * The preview is an ARCore camera image (landscape) rotated into portrait and
 * drawn with ContentScale.Crop, so a tap has to travel back through the crop,
 * the rotation and the bitmap downscale before Frame.hitTest() can use it.
 * Plain arithmetic on purpose: this is unit-testable without a device.
 */
object TapProjection {

    /**
     * Rotation applied by CaptureViewModel.normalizePreviewOrientation().
     *
     * The activity is locked to portrait in AndroidManifest.xml, so the display
     * never rotates and this is a constant: a landscape camera image turned 90
     * degrees into portrait. It assumes a sensor oriented 90 degrees, which is
     * what every phone ARCore supports reports. Remove the portrait lock and
     * this has to become the measured display rotation instead.
     */
    const val PREVIEW_ROTATION_DEGREES = 90

    /** Screen pixels inside the preview box -> normalised coords of the camera image. */
    fun displayToImageNorm(
        screenX: Float,
        screenY: Float,
        viewWidth: Float,
        viewHeight: Float,
        bitmapWidth: Float,
        bitmapHeight: Float,
        rotationDegrees: Int = PREVIEW_ROTATION_DEGREES
    ): FloatArray {
        require(viewWidth > 0f && viewHeight > 0f && bitmapWidth > 0f && bitmapHeight > 0f) {
            "Preview and image dimensions must be positive."
        }
        val scale = max(viewWidth / bitmapWidth, viewHeight / bitmapHeight)
        val drawWidth = bitmapWidth * scale
        val drawHeight = bitmapHeight * scale
        val offsetX = (viewWidth - drawWidth) / 2f
        val offsetY = (viewHeight - drawHeight) / 2f

        val u = (((screenX - offsetX) / scale) / bitmapWidth).coerceIn(0f, 1f)
        val v = (((screenY - offsetY) / scale) / bitmapHeight).coerceIn(0f, 1f)

        return when (Math.floorMod(rotationDegrees, 360)) {
            0 -> floatArrayOf(u, v)
            90 -> floatArrayOf(v, 1f - u)
            180 -> floatArrayOf(1f - u, 1f - v)
            270 -> floatArrayOf(1f - v, u)
            else -> throw IllegalArgumentException("Rotation must be a multiple of 90 degrees")
        }
    }

    /** Normalised camera image coords -> screen pixels inside the preview box. */
    fun imageNormToDisplay(
        u: Float,
        v: Float,
        viewWidth: Float,
        viewHeight: Float,
        bitmapWidth: Float,
        bitmapHeight: Float,
        rotationDegrees: Int = PREVIEW_ROTATION_DEGREES
    ): FloatArray {
        val rotated = when (Math.floorMod(rotationDegrees, 360)) {
            0 -> floatArrayOf(u, v)
            90 -> floatArrayOf(1f - v, u)
            180 -> floatArrayOf(1f - u, 1f - v)
            270 -> floatArrayOf(v, 1f - u)
            else -> throw IllegalArgumentException("Rotation must be a multiple of 90 degrees")
        }
        val scale = max(viewWidth / bitmapWidth, viewHeight / bitmapHeight)
        val drawWidth = bitmapWidth * scale
        val drawHeight = bitmapHeight * scale
        val offsetX = (viewWidth - drawWidth) / 2f
        val offsetY = (viewHeight - drawHeight) / 2f

        return floatArrayOf(
            rotated[0] * drawWidth + offsetX,
            rotated[1] * drawHeight + offsetY
        )
    }

    /**
     * World point -> normalised camera image coords, or null when the point is
     * behind the camera and cannot be drawn.
     */
    fun projectToImageNorm(
        x: Float,
        y: Float,
        z: Float,
        pose: FloatArray,
        intrinsics: FloatArray,
        imageWidth: Int,
        imageHeight: Int
    ): FloatArray? {
        if (pose.size < 16 || intrinsics.size < 4 || imageWidth <= 0 || imageHeight <= 0) return null

        val dx = x - pose[12]
        val dy = y - pose[13]
        val dz = z - pose[14]

        // Rotate the offset into camera axes. Pose is column-major, so the
        // camera's X/Y/Z axes in world space are columns 0, 1 and 2.
        val camX = pose[0] * dx + pose[1] * dy + pose[2] * dz
        val camY = pose[4] * dx + pose[5] * dy + pose[6] * dz
        val camZ = pose[8] * dx + pose[9] * dy + pose[10] * dz

        // ARCore cameras look down -Z with +Y up; images have y growing down.
        if (camZ >= -1e-4f) return null

        val fx = intrinsics[0]
        val fy = intrinsics[1]
        val cx = intrinsics[2]
        val cy = intrinsics[3]

        val px = fx * (camX / -camZ) + cx
        val py = fy * (-camY / -camZ) + cy

        return floatArrayOf(px / imageWidth, py / imageHeight)
    }
}
