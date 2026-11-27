package com.arphoto.capture.measurement

import com.arphoto.capture.data.AssetCategory
import com.arphoto.capture.data.TapPoint
import java.util.Locale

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

    /** `[[x,y,z],...]` in metres, always with a decimal point (JSON, not locale). */
    fun toJson(taps: List<TapPoint>): String {
        val points = taps.joinToString(separator = ",") { tap ->
            String.format(Locale.US, "[%.4f,%.4f,%.4f]", tap.x, tap.y, tap.z)
        }
        return "[$points]"
    }
}
