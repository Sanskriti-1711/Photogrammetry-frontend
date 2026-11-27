package com.arphoto.capture.quality

import com.arphoto.capture.data.TapPoint
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class PathSummary(
    val straightDistanceM: Float,
    val pathLengthM: Float,
    val pathRatio: Float,
    val maxLateralOffsetM: Float,
    val trackingLosses: Int,
    val uncertaintyM: Float,
    val warnings: List<String>
) {
    val isUncertain: Boolean
        get() = warnings.isNotEmpty()
}

/**
 * Line discipline for spans longer than one view
 * (docs/tap-measurement-plan.md 10.4).
 *
 * Live warnings are limited to what is knowable during the walk: walking speed,
 * heading wander and tracking loss. Lateral offset is measured against the
 * A -> B line, which only exists once the far tap has been placed, so it is
 * evaluated in [close] rather than during the walk.
 */
class PathMonitor {

    private val positions = ArrayList<FloatArray>(256)
    private var lastPosition: FloatArray? = null
    private var lastTimestampNs: Long = 0
    private var previousHeading: Float? = null
    private var wasTracking = true

    private var pathLength = 0f
    private var maxSpeed = 0f
    private var headingWander = 0f
    private var trackingLosses = 0

    fun reset() {
        positions.clear()
        lastPosition = null
        lastTimestampNs = 0
        previousHeading = null
        wasTracking = true
        pathLength = 0f
        maxSpeed = 0f
        headingWander = 0f
        trackingLosses = 0
    }

    /** Feed one camera position. Returns a live warning, or null. */
    fun update(x: Float, y: Float, z: Float, timestampNs: Long, tracking: Boolean): String? {
        if (!tracking) {
            if (wasTracking) trackingLosses++
            wasTracking = false
            lastPosition = null
            previousHeading = null
            return "Tracking lost - re-tap the far end"
        }
        wasTracking = true

        if (positions.size < MAX_SAMPLES) positions.add(floatArrayOf(x, y, z))

        val previous = lastPosition
        var warning: String? = null
        if (previous != null) {
            val step = distance(previous[0], previous[1], previous[2], x, y, z)
            pathLength += step

            val deltaSeconds = (timestampNs - lastTimestampNs) / 1_000_000_000f
            if (deltaSeconds > 0.001f) {
                val speed = step / deltaSeconds
                maxSpeed = max(maxSpeed, speed)
                if (speed > MAX_WALK_SPEED) warning = "Slow down - tracking needs to keep up"
            }

            val dx = x - previous[0]
            val dz = z - previous[2]
            if (hypot(dx, dz) > 0.01f) {
                val heading = atan2(dx, dz)
                previousHeading?.let {
                    // Leaky integrator: a single course correction fades in a
                    // couple of seconds, while zig-zagging keeps adding up.
                    val decay = exp(-max(deltaSeconds, 0f) / HEADING_DECAY_S)
                    headingWander = headingWander * decay + abs(shortestAngle(heading - it))
                }
                previousHeading = heading
            }

            if (warning == null && headingWander > MAX_HEADING_WANDER) {
                warning = "You are wandering - walk straight down the line"
            }
        }

        lastPosition = floatArrayOf(x, y, z)
        lastTimestampNs = timestampNs
        return warning
    }

    /** Evaluate the walked path against the completed A -> B measurement. */
    fun close(a: TapPoint, b: TapPoint): PathSummary {
        val straight = a.distanceTo(b)
        var maxLateral = 0f
        if (straight > 0.01f) {
            val axisX = (b.x - a.x) / straight
            val axisY = (b.y - a.y) / straight
            val axisZ = (b.z - a.z) / straight
            for (position in positions) {
                val dx = position[0] - a.x
                val dy = position[1] - a.y
                val dz = position[2] - a.z
                val along = dx * axisX + dy * axisY + dz * axisZ
                val perpX = dx - along * axisX
                val perpY = dy - along * axisY
                val perpZ = dz - along * axisZ
                maxLateral = max(maxLateral, sqrt(perpX * perpX + perpY * perpY + perpZ * perpZ))
            }
        }

        val ratio = if (straight > 0.01f) pathLength / straight else 1f
        val uncertainty = uncertainty(straight, pathLength, trackingLosses)

        val warnings = mutableListOf<String>()
        val lateralLimit = max(MIN_LATERAL_M, 0.2f * straight)
        if (maxLateral > lateralLimit) {
            warnings += "You walked off the line - the length may be short"
        }
        if (ratio > MAX_PATH_RATIO) {
            warnings += "Path wandered - check the far tap"
        }
        if (trackingLosses > 0) {
            warnings += "Tracking was lost - treat this length as unverified"
        }
        if (uncertainty > max(MIN_UNCERTAINTY_M, 0.01f * straight)) {
            warnings += "Uncertain by about ${"%.2f".format(uncertainty)} m"
        }

        return PathSummary(
            straightDistanceM = straight,
            pathLengthM = pathLength,
            pathRatio = ratio,
            maxLateralOffsetM = maxLateral,
            trackingLosses = trackingLosses,
            uncertaintyM = uncertainty,
            warnings = warnings
        )
    }

    /**
     * sigma = sqrt(2*sigmaTap^2 + (0.01*path)^2 + (0.005*losses)^2)
     * Coefficients are placeholders to fit against tape measurements.
     */
    private fun uncertainty(straight: Float, path: Float, losses: Int): Float {
        val tapVariance = 2f * TAP_SIGMA_M * TAP_SIGMA_M
        val drift = 0.01f * path
        val loss = 0.005f * losses
        return sqrt(tapVariance + drift * drift + loss * loss)
    }

    private fun distance(x1: Float, y1: Float, z1: Float, x2: Float, y2: Float, z2: Float): Float {
        val dx = x2 - x1
        val dy = y2 - y1
        val dz = z2 - z1
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    private fun shortestAngle(radians: Float): Float {
        var angle = radians
        while (angle > Math.PI.toFloat()) angle -= (2 * Math.PI).toFloat()
        while (angle < -Math.PI.toFloat()) angle += (2 * Math.PI).toFloat()
        return angle
    }

    companion object {
        const val MAX_WALK_SPEED = 0.5f
        const val MAX_HEADING_WANDER = 1.2f
        const val HEADING_DECAY_S = 2.0f
        const val MAX_PATH_RATIO = 1.30f
        const val MIN_LATERAL_M = 0.5f
        const val MIN_UNCERTAINTY_M = 0.03f
        const val TAP_SIGMA_M = 0.015f
        private const val MAX_SAMPLES = 600
    }
}
