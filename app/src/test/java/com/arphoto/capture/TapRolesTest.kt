package com.arphoto.capture

import com.arphoto.capture.data.AssetCategory
import com.arphoto.capture.data.TapPoint
import com.arphoto.capture.measurement.TapRoles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
