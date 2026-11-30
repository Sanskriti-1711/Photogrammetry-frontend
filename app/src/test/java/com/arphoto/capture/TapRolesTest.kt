package com.arphoto.capture

import com.arphoto.capture.data.AssetCategory
import com.arphoto.capture.data.TapPoint
import com.arphoto.capture.measurement.TapRoles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class TapRolesTest {

    private fun tap(index: Int, x: Float, y: Float, z: Float) =
        TapPoint(index, x, y, z, "DEPTH_POINT")

    @Test
    fun twoTapsAreALengthAndThreeAreASection() {
        assertEquals("length", TapRoles.tapModeFor(AssetCategory.TRENCH, 2))
        assertEquals("section", TapRoles.tapModeFor(AssetCategory.TRENCH, 3))
        assertEquals("diameter", TapRoles.tapModeFor(AssetCategory.MANHOLE, 3))
        assertEquals("depth", TapRoles.tapModeFor(AssetCategory.MANHOLE, 2))
        assertEquals("length", TapRoles.tapModeFor(AssetCategory.DUCT, 2))
        assertEquals("diameter", TapRoles.tapModeFor(AssetCategory.DUCT, 3))
        assertEquals("opening", TapRoles.tapModeFor(AssetCategory.HANDHOLE, 3))
        assertEquals("height", TapRoles.tapModeFor(AssetCategory.HANDHOLE, 2))
    }

    @Test
    fun unmatchedTapCountsAreNotSent() {
        assertNull(TapRoles.tapModeFor(AssetCategory.TRENCH, 1))
        assertNull(TapRoles.tapModeFor(AssetCategory.TRENCH, 4))
        assertNull(TapRoles.tapModeFor(AssetCategory.MANHOLE, 1))
    }

    @Test
    fun eachCategoryReservesItsOwnNamedSlots() {
        assertEquals(listOf("diameter", "depth"), TapRoles.modesFor(AssetCategory.MANHOLE))

        val diameter = TapRoles.slotsFor(AssetCategory.MANHOLE, "diameter")!!
        assertEquals(listOf("Rim A", "Rim B", "Rim C"), diameter.map { it.name })

        val depth = TapRoles.slotsFor(AssetCategory.MANHOLE, "depth")!!
        assertEquals(listOf("Rim", "Invert"), depth.map { it.name })

        // A mode belongs to its category, so a trench cannot take a diameter.
        assertNull(TapRoles.slotsFor(AssetCategory.TRENCH, "diameter"))
        assertNull(TapRoles.slotsFor(AssetCategory.MANHOLE, null))
    }

    @Test
    fun rimSpreadSeparatesEvenTapsFromBunchedOnes() {
        val radius = 0.035f
        fun rim(degrees: Float): TapPoint {
            val radians = Math.toRadians(degrees.toDouble())
            return tap(
                index = 0,
                x = radius * kotlin.math.cos(radians).toFloat(),
                y = 0f,
                z = radius * kotlin.math.sin(radians).toFloat()
            )
        }

        // 120 degrees apart is an equilateral triangle: every angle is 60.
        assertEquals(60f, TapRoles.rimSpreadDeg(rim(0f), rim(120f), rim(240f)), 0.5f)

        // A 7 cm disc tapped inside one 30 degree arc - the pattern that fitted a
        // 0.24 m diameter - is refused by the 40 degree guard. An inscribed angle
        // is half its arc, so a 15 degree step reads as 7.5.
        val bunched = TapRoles.rimSpreadDeg(rim(0f), rim(15f), rim(30f))
        assertEquals(7.5f, bunched, 0.5f)
        assertTrue(bunched < 40f)

        // Taps a third of the way round are 30 degrees at the sharp corners,
        // still short of the guard, so the operator is told to spread out more.
        assertTrue(TapRoles.rimSpreadDeg(rim(0f), rim(60f), rim(120f)) < 40f)
    }

    @Test
    fun tapsEncodeAsJsonArrays() {
        val json = TapRoles.toJson(listOf(tap(0, 0.1f, 1f, -0.25f), tap(1, 1.5f, 1f, 2f)))
        assertEquals("[[0.1000,1.0000,-0.2500],[1.5000,1.0000,2.0000]]", json)
    }

    @Test
    fun encodingIgnoresTheDeviceLocale() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            val json = TapRoles.toJson(listOf(tap(0, 1.25f, 0.5f, 2f)))
            // A comma decimal separator would corrupt the JSON and the backend
            // would reject the whole measurement.
            assertEquals("[[1.2500,0.5000,2.0000]]", json)
        } finally {
            Locale.setDefault(original)
        }
    }
}
