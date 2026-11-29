package com.arphoto.capture.data

import android.graphics.Bitmap

/**
 * One preview image together with the pose and intrinsics of the frame that
 * produced it. Taps must be resolved against this frame, not a newer one, or
 * markers land where the phone is now instead of where the operator tapped.
 */
data class PreviewFrame(
    val bitmap: Bitmap,
    /** Column-major camera-to-world matrix, as filled by Pose.toMatrix(). */
    val pose: FloatArray,
    /** [fx, fy, cx, cy] in camera image pixels. */
    val intrinsics: FloatArray,
    val imageWidth: Int,
    val imageHeight: Int,
    /** Depth captured with this frame, or null when ARCore had none ready. */
    val depth: DepthSnapshot?,
    val timestamp: Long
)
