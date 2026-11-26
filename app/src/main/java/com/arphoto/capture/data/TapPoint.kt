package com.arphoto.capture.data

import kotlin.math.hypot

/** A tapped point in ARCore world coordinates, metres. */
data class TapPoint(
    val index: Int,
    val x: Float,
    val y: Float,
    val z: Float,
    val hitType: String
) {
    /** A, B, C ... in tap order. */
    val label: String
        get() = if (index in 0..25) ('A' + index).toString() else "#${index + 1}"

    fun distanceTo(other: TapPoint): Float {
        val dx = x - other.x
        val dy = y - other.y
        val dz = z - other.z
        return hypot(hypot(dx, dy), dz)
    }
}

/** Result of a single ARCore hit test against the displayed frame. */
data class TapHit(
    val x: Float,
    val y: Float,
    val z: Float,
    val type: String,
    val distance: Float
)
