package com.arphoto.capture.data

/**
 * The depth map of one preview frame, copied out while that frame is current.
 *
 * ARCore only hands out the depth image of the newest frame and only once its
 * depth was computed, so reading it when a finger lifts fails on most taps
 * (`NotYetAvailableException`). Keeping a copy tied to the bitmap on screen
 * makes a tap both reliable and consistent with what the operator aimed at.
 */
class DepthSnapshot(
    /** Millimetres per pixel, row-major, 0 where the depth is invalid. */
    val millimetres: ShortArray,
    val width: Int,
    val height: Int,
    /** Column-major camera-to-world matrix of the frame this depth belongs to. */
    val pose: FloatArray,
    /** [fx, fy, cx, cy] in camera image pixels. */
    val intrinsics: FloatArray
)
