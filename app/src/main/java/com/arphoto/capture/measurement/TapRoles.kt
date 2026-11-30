package com.arphoto.capture.measurement

import com.arphoto.capture.data.AssetCategory
import com.arphoto.capture.data.TapPoint
import java.util.Locale
import kotlin.math.acos
import kotlin.math.hypot

/**
 * Which measurement the current points describe (docs/tap-measurement-plan.md 6).
 *
 * The tap count decides the mode, so the operator gets the obvious measurement
 * without extra chrome: two taps on a trench are its length, three are a section.
 * A count that matches nothing is not sent at all.
 */
object TapRoles {

    fun tapModeFor(category: AssetCategory, tapCount: Int): String? = when (category) {
        AssetCategory.TRENCH -> when (tapCount) {
            2 -> "length"
            3 -> "section"
            else -> null
        }
        AssetCategory.MANHOLE -> when (tapCount) {
            3 -> "diameter"
            2 -> "depth"
            else -> null
        }
        AssetCategory.DUCT -> when (tapCount) {
            2 -> "length"
            3 -> "diameter"
            else -> null
        }
        AssetCategory.HANDHOLE -> when (tapCount) {
            3 -> "opening"
            2 -> "height"
            else -> null
        }
    }

    /**
     * Smallest angle of the triangle three rim taps form, in the horizontal
     * plane. It is the conditioning of the diameter fit: a circle through three
     * bunched points is unstable, so this must stay well clear of zero.
     * Keep in sync with measurement.taps.MIN_RIM_SPREAD_DEG (backend).
     */
    fun rimSpreadDeg(a: TapPoint, b: TapPoint, c: TapPoint): Float {
        fun side(p: TapPoint, q: TapPoint): Float = hypot(p.x - q.x, p.z - q.z)
        val ab = side(a, b)
        val bc = side(b, c)
        val ca = side(c, a)
        if (minOf(ab, bc, ca) < 1e-4f) return 0f

        fun angle(opposite: Float, one: Float, other: Float): Float {
            val cosine = (one * one + other * other - opposite * opposite) / (2f * one * other)
            return Math.toDegrees(acos(cosine.coerceIn(-1f, 1f)).toDouble()).toFloat()
        }
        return minOf(
            angle(bc, ab, ca),
            angle(ca, ab, bc),
            angle(ab, bc, ca)
        )
    }

    /** `[[x,y,z],...]` in metres, always with a decimal point (JSON, not locale). */
    fun toJson(taps: List<TapPoint>): String {
        val points = taps.joinToString(separator = ",") { tap ->
            String.format(Locale.US, "[%.4f,%.4f,%.4f]", tap.x, tap.y, tap.z)
        }
        return "[$points]"
    }
}
