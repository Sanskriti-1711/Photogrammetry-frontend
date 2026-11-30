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

    /**
     * One reserved point: a measurement owns a fixed number of these, each with
     * the place it has to be tapped. The operator fills them in order, so the
     * measurement is chosen up front and never guessed from how many taps there
     * happen to be.
     */
    data class TapSlot(val name: String, val instruction: String)

    /** Modes offered for a category, the usual one first. */
    fun modesFor(category: AssetCategory): List<String> = when (category) {
        AssetCategory.MANHOLE -> listOf("diameter", "depth")
        AssetCategory.TRENCH -> listOf("length", "section")
        AssetCategory.DUCT -> listOf("diameter", "length")
        AssetCategory.HANDHOLE -> listOf("opening", "height")
    }

    /** The reserved points of a mode, or null when it does not apply. */
    fun slotsFor(category: AssetCategory, mode: String?): List<TapSlot>? {
        if (mode == null || mode !in modesFor(category)) return null
        return when (mode) {
            "diameter" -> if (category == AssetCategory.DUCT) {
                listOf(
                    TapSlot("Bore A", "Inside wall, one side of the pipe"),
                    TapSlot("Bore B", "Inside wall, roughly opposite"),
                    TapSlot("Bore C", "Inside wall, the last third round")
                )
            } else {
                listOf(
                    TapSlot("Rim A", "Rim, one side of the cover"),
                    TapSlot("Rim B", "Rim, about a third of the way round"),
                    TapSlot("Rim C", "Rim, the last third - keep them spread out")
                )
            }
            "depth" -> listOf(
                TapSlot("Rim", "Cover level, top of the shaft"),
                TapSlot("Invert", "Bottom of the shaft, straight below the rim")
            )
            "height" -> listOf(
                TapSlot("Top", "Top edge of the opening"),
                TapSlot("Bottom", "Bottom edge, straight below the top")
            )
            "length" -> listOf(
                TapSlot("Near end", "Near end of the run"),
                TapSlot("Far end", "Far end of the run, on the same side")
            )
            "section" -> listOf(
                TapSlot("Near lip", "Near lip of the trench"),
                TapSlot("Far lip", "Far lip, level with the first"),
                TapSlot("Floor", "Trench floor between the two lips")
            )
            "opening" -> listOf(
                TapSlot("Corner A", "One corner of the opening"),
                TapSlot("Corner B", "Next corner along one edge"),
                TapSlot("Corner C", "Corner adjacent to B")
            )
            else -> null
        }
    }

    /** Short chip label for a mode. */
    fun modeLabel(mode: String): String = when (mode) {
        "diameter" -> "Diameter"
        "depth" -> "Depth"
        "height" -> "Height"
        "length" -> "Length"
        "section" -> "Width + depth"
        "opening" -> "Opening"
        else -> mode
    }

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
